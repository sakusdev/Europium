package org.sakus.europium.pipeline.texture;

import org.sakus.europium.coregl.dsa.GlBuffer;
import org.sakus.europium.coregl.dsa.GlTexture2D;
import org.sakus.europium.coregl.dsa.GlTexture2DArray;
import org.sakus.europium.coregl.shader.GlShaderCompiler;
import org.sakus.europium.coregl.shader.GlslPreprocessor;
import org.sakus.europium.coregl.shader.ProgramBinaryCache;
import org.sakus.europium.coregl.state.GlPixelUnpackState;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL21C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL41C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

/**
 * Pure Java 21 + LWJGL manager for resolution-bucketed {@code GL_TEXTURE_2D_ARRAY} storage,
 * pixel-art protection ({@code 16x16}/{@code 32x32} uncompressed {@code GL_RGBA8}), and
 * load-time GPU BC7/BC5/BC4 compute compression (SPEC §4.2 + Phase 2D).
 */
public final class TextureArrayBucketManager implements AutoCloseable {
    public static final int BUCKET_COUNT = 5;
    public static final int[] BUCKET_SIZES = {16, 32, 64, 128, 256};
    public static final int MAX_LAYERS_PER_BUCKET = 2048;
    public static final int DEFAULT_INITIAL_LAYERS = 64;

    public static final int BC_MODE_BC7 = 0;
    public static final int BC_MODE_BC5 = 1;
    public static final int BC_MODE_BC4 = 2;

    private static final String BC_COMPRESS_SHADER = "shaders/compress/bc_compress.comp";

    private final int maxLayersPerBucket;
    private final int initialLayersPerBucket;
    private final boolean bptcSupported;
    private final boolean rgtcSupported;

    private boolean bcCompressionEnabled = true;
    private boolean bc7AllRes;

    private final GlTexture2DArray[] bucketTextures = new GlTexture2DArray[BUCKET_COUNT];
    private final GlTexture2D[] stagingTextures = new GlTexture2D[BUCKET_COUNT];
    private final int[] usedLayers = new int[BUCKET_COUNT];
    private final GlTexture2DArray dummyArrayTexture;

    private final int bcCompressProgram;
    private final GlBuffer bcScratchSsbo;
    private final GlPixelUnpackState.Snapshot unpackSnapshot = new GlPixelUnpackState.Snapshot();
    private boolean closed;

    public TextureArrayBucketManager() throws IOException {
        this(MAX_LAYERS_PER_BUCKET, DEFAULT_INITIAL_LAYERS, null);
    }

    public TextureArrayBucketManager(int requestedMaxLayers, int initialLayers) throws IOException {
        this(requestedMaxLayers, initialLayers, null);
    }

    public TextureArrayBucketManager(
        int requestedMaxLayers,
        int initialLayers,
        ProgramBinaryCache cacheOrNull
    ) throws IOException {
        int glMaxLayers = GL11C.glGetInteger(GL30C.GL_MAX_ARRAY_TEXTURE_LAYERS);
        int effectiveMax = Math.max(1, Math.min(requestedMaxLayers, glMaxLayers));
        this.maxLayersPerBucket = effectiveMax;
        this.initialLayersPerBucket = Math.max(1, Math.min(initialLayers, effectiveMax));

        GLCapabilities caps = GL.getCapabilities();
        this.bptcSupported = caps.GL_ARB_texture_compression_bptc || caps.OpenGL42;
        this.rgtcSupported = caps.GL_EXT_texture_compression_rgtc
            || caps.GL_ARB_texture_compression_rgtc
            || caps.OpenGL30;

        this.dummyArrayTexture = new GlTexture2DArray();
        this.dummyArrayTexture.allocateImmutable(1, GL11C.GL_RGBA8, 1, 1, 1);
        this.dummyArrayTexture.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
        this.dummyArrayTexture.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
        this.dummyArrayTexture.setLabel("dummy_array_texture");
        ByteBuffer whitePixel = MemoryUtil.memAlloc(4);
        try {
            whitePixel.put((byte) 0xFF).put((byte) 0xFF).put((byte) 0xFF).put((byte) 0xFF).flip();
            this.dummyArrayTexture.uploadLayerSubImage(
                0, 0, 0, 0, 1, 1, 1, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, whitePixel
            );
        } finally {
            MemoryUtil.memFree(whitePixel);
        }

        GlShaderCompiler compiler = new GlShaderCompiler(createPreprocessor());
        String src = readShaderResource(BC_COMPRESS_SHADER);
        if (cacheOrNull != null) {
            this.bcCompressProgram = compiler.compileComputeCached(
                cacheOrNull,
                BC_COMPRESS_SHADER,
                src,
                Collections.emptyMap(),
                false
            );
        } else {
            this.bcCompressProgram = compiler.compileCompute(BC_COMPRESS_SHADER, src);
        }

        // Max 256x256 mip 0 = 64x64 = 4096 blocks * 16 bytes = 65536 bytes
        long maxBlockBytes = (long) (BUCKET_SIZES[BUCKET_COUNT - 1] / 4)
            * (BUCKET_SIZES[BUCKET_COUNT - 1] / 4) * 16L;
        this.bcScratchSsbo = new GlBuffer();
        this.bcScratchSsbo.allocateImmutable(maxBlockBytes, 0);
        this.bcScratchSsbo.setLabel("bc_compress_scratch_ssbo");
    }

    /**
     * Routes square power-of-two dimensions in {@code [16, 256]} to bucket {@code 0..4}.
     * Returns {@code -1} for non-square, {@code < 16}, {@code > 256}, or non-power-of-two sizes
     * so callers fall back cleanly to {@code BUCKET_LEGACY_ATLAS = 0xFFFF}.
     */
    public static int selectBucket(int width, int height) {
        if (width != height || width < 16 || width > 256 || (width & (width - 1)) != 0) {
            return -1;
        }
        return switch (width) {
            case 16 -> 0;
            case 32 -> 1;
            case 64 -> 2;
            case 128 -> 3;
            case 256 -> 4;
            default -> -1;
        };
    }

    public static int bucketSize(int bucket) {
        validateBucket(bucket);
        return BUCKET_SIZES[bucket];
    }

    public static int mipLevelsForSize(int size) {
        return 1 + (31 - Integer.numberOfLeadingZeros(Math.max(1, size)));
    }

    public void setBcCompressionEnabled(boolean enabled) {
        this.bcCompressionEnabled = enabled;
    }

    public boolean isBcCompressionEnabled() {
        return bcCompressionEnabled;
    }

    public void setBc7AllRes(boolean bc7AllRes) {
        this.bc7AllRes = bc7AllRes;
    }

    public boolean isBc7AllRes() {
        return bc7AllRes;
    }

    public boolean isBptcSupported() {
        return bptcSupported;
    }

    public boolean isRgtcSupported() {
        return rgtcSupported;
    }

    public int maxLayersPerBucket() {
        return maxLayersPerBucket;
    }

    public boolean shouldCompressBucket(int bucket) {
        validateBucket(bucket);
        return bcCompressionEnabled && bptcSupported && (bc7AllRes || BUCKET_SIZES[bucket] >= 64);
    }

    public boolean isBucketCompressed(int bucket) {
        validateBucket(bucket);
        GlTexture2DArray tex = bucketTextures[bucket];
        return tex != null && tex.internalFormat() == GL42C.GL_COMPRESSED_RGBA_BPTC_UNORM;
    }

    public boolean isBucketActive(int bucket) {
        validateBucket(bucket);
        return usedLayers[bucket] > 0 && bucketTextures[bucket] != null;
    }

    public boolean hasAllocatedLayers() {
        for (int b = 0; b < BUCKET_COUNT; b++) {
            if (usedLayers[b] > 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the sole active bucket index ({@code 0..4}) if strictly one bucket holds allocated
     * layers, or {@code -1} if none or multiple buckets are active.
     */
    public int soleActiveBucketId() {
        int sole = -1;
        for (int b = 0; b < BUCKET_COUNT; b++) {
            if (isBucketActive(b)) {
                if (sole >= 0) {
                    return -1;
                }
                sole = b;
            }
        }
        return sole;
    }

    public int usedLayerCount(int bucket) {
        validateBucket(bucket);
        return usedLayers[bucket];
    }

    public int allocatedLayerCapacity(int bucket) {
        validateBucket(bucket);
        GlTexture2DArray tex = bucketTextures[bucket];
        return tex != null ? tex.layers() : 0;
    }

    public int bucketTextureId(int bucket) {
        ensureOpen();
        validateBucket(bucket);
        GlTexture2DArray tex = bucketTextures[bucket];
        return tex != null ? tex.id() : dummyArrayTexture.id();
    }

    public int bcCompressProgramId() {
        return bcCompressProgram;
    }

    /**
     * Allocates a contiguous run of {@code frameCount} layers in {@code bucket}, growing the
     * underlying {@link GlTexture2DArray} via GPU-to-GPU {@code glCopyImageSubData} if required.
     *
     * @return starting {@code baseLayer} index, or {@code -1} if capacity {@link #maxLayersPerBucket()}
     * is exhausted.
     */
    public int allocateLayers(int bucket, int frameCount) {
        ensureOpen();
        validateBucket(bucket);
        if (frameCount <= 0) {
            throw new IllegalArgumentException("frameCount must be > 0, got " + frameCount);
        }
        int baseLayer = usedLayers[bucket];
        if ((long) baseLayer + frameCount > maxLayersPerBucket) {
            return -1;
        }
        ensureBucketCapacity(bucket, baseLayer + frameCount);
        usedLayers[bucket] = baseLayer + frameCount;
        return baseLayer;
    }

    /**
     * Uploads one RGBA8 frame into {@code bucket} at {@code layer}, compressing via
     * {@code bc_compress.comp} when {@link #shouldCompressBucket(int)} is active, and optionally
     * regenerating mipmaps for uncompressed buckets.
     */
    public void uploadLayerRgba8(int bucket, int layer, ByteBuffer rgbaPixels, boolean generateMips) {
        ensureOpen();
        validateBucket(bucket);
        if (rgbaPixels == null) {
            throw new IllegalArgumentException("rgbaPixels must not be null");
        }
        int size = BUCKET_SIZES[bucket];
        int expectedBytes = size * size * 4;
        if (rgbaPixels.remaining() < expectedBytes) {
            throw new IllegalArgumentException(
                "Expected at least " + expectedBytes + " bytes for " + size + "x" + size + ", got " + rgbaPixels.remaining()
            );
        }
        if (shouldCompressBucket(bucket) && isBucketCompressed(bucket)) {
            GlTexture2D staging = ensureStagingTexture(bucket);
            staging.uploadSubImage(0, 0, 0, size, size, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, rgbaPixels);
            compressStagingToLayer(bucket, staging, layer);
        } else {
            GlTexture2DArray tex = bucketTextures[bucket];
            if (tex == null || layer < 0 || layer >= tex.layers()) {
                throw new IllegalArgumentException("Layer " + layer + " not allocated in bucket " + bucket);
            }
            tex.uploadLayerSubImage(0, 0, 0, layer, size, size, 1, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, rgbaPixels);
            if (generateMips) {
                tex.generateMipmap();
            }
        }
    }

    public void uploadLayerRgba8(int bucket, int layer, long rgbaPtr, boolean generateMips) {
        ensureOpen();
        validateBucket(bucket);
        if (rgbaPtr == 0L) {
            throw new IllegalArgumentException("rgbaPtr must be non-null");
        }
        int size = BUCKET_SIZES[bucket];
        if (shouldCompressBucket(bucket) && isBucketCompressed(bucket)) {
            GlTexture2D staging = ensureStagingTexture(bucket);
            staging.uploadSubImage(0, 0, 0, size, size, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, rgbaPtr);
            compressStagingToLayer(bucket, staging, layer);
        } else {
            GlTexture2DArray tex = bucketTextures[bucket];
            if (tex == null || layer < 0 || layer >= tex.layers()) {
                throw new IllegalArgumentException("Layer " + layer + " not allocated in bucket " + bucket);
            }
            tex.uploadLayerSubImage(0, 0, 0, layer, size, size, 1, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, rgbaPtr);
            if (generateMips) {
                tex.generateMipmap();
            }
        }
    }

    public void generateBucketMipmaps(int bucket) {
        ensureOpen();
        validateBucket(bucket);
        GlTexture2DArray tex = bucketTextures[bucket];
        if (tex != null && !isBucketCompressed(bucket)) {
            tex.generateMipmap();
        }
    }

    /**
     * Runs {@code bc_compress.comp} directly on a source {@link GlTexture2D} into a caller-supplied
     * output {@link GlBuffer} for BC7 ({@code 0}), BC5 ({@code 1}), or BC4 ({@code 2}) testing/tooling.
     */
    public void compressTextureToBuffer(GlTexture2D srcTex, int mipLevel, int mode, GlBuffer dstBuffer) {
        ensureOpen();
        if (srcTex == null || dstBuffer == null) {
            throw new IllegalArgumentException("srcTex and dstBuffer must not be null");
        }
        int mipW = Math.max(1, srcTex.width() >> mipLevel);
        int mipH = Math.max(1, srcTex.height() >> mipLevel);
        int blocksX = (mipW + 3) >>> 2;
        int blocksY = (mipH + 3) >>> 2;

        int prevProgram = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        int prevTex2D = GL30C.glGetIntegeri(GL11C.GL_TEXTURE_BINDING_2D, 0);
        int prevSsbo0 = GL30C.glGetIntegeri(GL43C.GL_SHADER_STORAGE_BUFFER_BINDING, 0);
        try {
            GL20C.glUseProgram(bcCompressProgram);
            GL45C.glBindTextureUnit(0, srcTex.id());
            GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 0, dstBuffer.id());
            GL41C.glProgramUniform1ui(bcCompressProgram, 0, mode);
            GL41C.glProgramUniform1ui(bcCompressProgram, 1, blocksX);
            GL41C.glProgramUniform1ui(bcCompressProgram, 2, blocksY);
            GL41C.glProgramUniform1ui(bcCompressProgram, 3, mipLevel);

            GL43C.glDispatchCompute((blocksX + 7) >>> 3, (blocksY + 7) >>> 3, 1);
            GL42C.glMemoryBarrier(
                GL43C.GL_SHADER_STORAGE_BARRIER_BIT
                    | GL42C.GL_BUFFER_UPDATE_BARRIER_BIT
                    | GL42C.GL_PIXEL_BUFFER_BARRIER_BIT
            );
        } finally {
            GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 0, prevSsbo0);
            GL45C.glBindTextureUnit(0, prevTex2D);
            GL20C.glUseProgram(prevProgram);
        }
    }

    /**
     * Frees all bucket {@code GL_TEXTURE_2D_ARRAY} allocations cleanly for resource reload ({@code F3+T}).
     */
    public void resetForReload() {
        ensureOpen();
        for (int b = 0; b < BUCKET_COUNT; b++) {
            if (bucketTextures[b] != null) {
                bucketTextures[b].close();
                bucketTextures[b] = null;
            }
            if (stagingTextures[b] != null) {
                stagingTextures[b].close();
                stagingTextures[b] = null;
            }
            usedLayers[b] = 0;
        }
    }

    private void ensureBucketCapacity(int bucket, int requiredLayers) {
        int size = BUCKET_SIZES[bucket];
        int levels = mipLevelsForSize(size);
        int desiredFormat = shouldCompressBucket(bucket)
            ? GL42C.GL_COMPRESSED_RGBA_BPTC_UNORM
            : GL11C.GL_RGBA8;

        GlTexture2DArray existing = bucketTextures[bucket];
        if (existing == null) {
            int initCap = Math.min(maxLayersPerBucket, Math.max(initialLayersPerBucket, nextPowerOfTwo(requiredLayers)));
            bucketTextures[bucket] = createBucketTexture(size, levels, desiredFormat, initCap);
            return;
        }
        if (requiredLayers <= existing.layers()) {
            return;
        }
        int newCap = Math.min(maxLayersPerBucket, Math.max(existing.layers() * 2, nextPowerOfTwo(requiredLayers)));
        GlTexture2DArray grown = createBucketTexture(size, levels, existing.internalFormat(), newCap);
        int copyLayers = usedLayers[bucket];
        if (copyLayers > 0) {
            for (int mip = 0; mip < levels; mip++) {
                int mipW = Math.max(1, size >> mip);
                int mipH = Math.max(1, size >> mip);
                GL43C.glCopyImageSubData(
                    existing.id(), GL30C.GL_TEXTURE_2D_ARRAY, mip, 0, 0, 0,
                    grown.id(), GL30C.GL_TEXTURE_2D_ARRAY, mip, 0, 0, 0,
                    mipW, mipH, copyLayers
                );
            }
            GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT | GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
        }
        existing.close();
        bucketTextures[bucket] = grown;
    }

    private static GlTexture2DArray createBucketTexture(int size, int levels, int internalFormat, int layers) {
        GlTexture2DArray tex = new GlTexture2DArray();
        tex.allocateImmutable(levels, internalFormat, size, size, layers);
        tex.setFilter(GL11C.GL_NEAREST_MIPMAP_LINEAR, GL11C.GL_NEAREST);
        tex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
        tex.setLabel("texture_array_bucket_" + size);
        return tex;
    }

    private GlTexture2D ensureStagingTexture(int bucket) {
        GlTexture2D staging = stagingTextures[bucket];
        if (staging == null) {
            int size = BUCKET_SIZES[bucket];
            int levels = mipLevelsForSize(size);
            staging = new GlTexture2D();
            staging.allocateImmutable(levels, GL11C.GL_RGBA8, size, size);
            staging.setFilter(GL11C.GL_LINEAR_MIPMAP_LINEAR, GL11C.GL_NEAREST);
            staging.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
            staging.setLabel("bc_staging_" + size);
            stagingTextures[bucket] = staging;
        }
        return staging;
    }

    private void compressStagingToLayer(int bucket, GlTexture2D staging, int layer) {
        int size = BUCKET_SIZES[bucket];
        int levels = mipLevelsForSize(size);
        GlTexture2DArray dstTex = bucketTextures[bucket];
        if (dstTex == null || layer < 0 || layer >= dstTex.layers()) {
            throw new IllegalArgumentException("Layer " + layer + " not allocated in bucket " + bucket);
        }

        GL45C.glGenerateTextureMipmap(staging.id());

        int prevProgram = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        int prevTex2D = GL30C.glGetIntegeri(GL11C.GL_TEXTURE_BINDING_2D, 0);
        int prevSsbo0 = GL30C.glGetIntegeri(GL43C.GL_SHADER_STORAGE_BUFFER_BINDING, 0);
        unpackSnapshot.capture();
        try {
            GL20C.glUseProgram(bcCompressProgram);
            GL45C.glBindTextureUnit(0, staging.id());
            GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 0, bcScratchSsbo.id());
            GL41C.glProgramUniform1ui(bcCompressProgram, 0, BC_MODE_BC7);

            for (int mip = 0; mip < levels; mip++) {
                int mipW = Math.max(1, size >> mip);
                int mipH = Math.max(1, size >> mip);
                int blocksX = (mipW + 3) >>> 2;
                int blocksY = (mipH + 3) >>> 2;
                int imageSize = blocksX * blocksY * 16;
                if (imageSize > bcScratchSsbo.sizeBytes()) {
                    throw new IllegalStateException(
                        "BC7 compressed imageSize " + imageSize
                            + " exceeds bcScratchSsbo capacity " + bcScratchSsbo.sizeBytes()
                    );
                }

                GL41C.glProgramUniform1ui(bcCompressProgram, 1, blocksX);
                GL41C.glProgramUniform1ui(bcCompressProgram, 2, blocksY);
                GL41C.glProgramUniform1ui(bcCompressProgram, 3, mip);

                GL43C.glDispatchCompute((blocksX + 7) >>> 3, (blocksY + 7) >>> 3, 1);
                GL42C.glMemoryBarrier(GL42C.GL_PIXEL_BUFFER_BARRIER_BIT | GL43C.GL_SHADER_STORAGE_BARRIER_BIT);

                GlPixelUnpackState.prepareTightPboUnpack(bcScratchSsbo.id());
                dstTex.uploadCompressedLayer(
                    mip,
                    0,
                    0,
                    layer,
                    mipW,
                    mipH,
                    1,
                    GL42C.GL_COMPRESSED_RGBA_BPTC_UNORM,
                    imageSize,
                    0L
                );
                GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, 0);
            }
        } finally {
            unpackSnapshot.restore();
            GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 0, prevSsbo0);
            GL45C.glBindTextureUnit(0, prevTex2D);
            GL20C.glUseProgram(prevProgram);
        }
    }

    private static int nextPowerOfTwo(int v) {
        int n = Integer.highestOneBit(Math.max(1, v - 1)) << 1;
        return Math.max(1, n);
    }

    private static void validateBucket(int bucket) {
        if (bucket < 0 || bucket >= BUCKET_COUNT) {
            throw new IllegalArgumentException("bucket must be in [0, " + (BUCKET_COUNT - 1) + "], got " + bucket);
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("TextureArrayBucketManager is already closed");
        }
    }

    private static GlslPreprocessor createPreprocessor() {
        ClassLoader cl = TextureArrayBucketManager.class.getClassLoader();
        return new GlslPreprocessor((currentFile, includePath) -> {
            String normalized = includePath.replace('\\', '/');
            String resourcePath = normalized.startsWith("shaders/") ? normalized : "shaders/" + normalized;
            String content = readShaderResourceOrNull(cl, resourcePath);
            return content != null ? new GlslPreprocessor.ResolvedInclude(resourcePath, content) : null;
        });
    }

    private static String readShaderResource(String path) throws IOException {
        String content = readShaderResourceOrNull(TextureArrayBucketManager.class.getClassLoader(), path);
        if (content == null) {
            throw new IOException("Missing shader resource: " + path);
        }
        return content;
    }

    private static String readShaderResourceOrNull(ClassLoader cl, String path) throws IOException {
        try (InputStream in = cl.getResourceAsStream(path)) {
            if (in == null) {
                return null;
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            for (int b = 0; b < BUCKET_COUNT; b++) {
                if (bucketTextures[b] != null) {
                    bucketTextures[b].close();
                    bucketTextures[b] = null;
                }
                if (stagingTextures[b] != null) {
                    stagingTextures[b].close();
                    stagingTextures[b] = null;
                }
            }
            dummyArrayTexture.close();
            bcScratchSsbo.close();
            GL20C.glDeleteProgram(bcCompressProgram);
        }
    }
}
