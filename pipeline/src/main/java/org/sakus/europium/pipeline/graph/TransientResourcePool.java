package org.sakus.europium.pipeline.graph;

import org.sakus.europium.coregl.dsa.GlFramebuffer;
import org.sakus.europium.coregl.dsa.GlTexture2D;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL30C;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pool of transient {@link GlTexture2D} and {@link GlFramebuffer} objects supporting lifetime aliasing
 * across non-overlapping Render Graph passes with identical dimensions and formats (SPEC §6).
 *
 * <p>Once warmed up, steady-state frames perform zero GL object creations and zero heap allocations
 * when using pre-registered {@link PoolSlot} handles.
 */
public final class TransientResourcePool implements AutoCloseable {
    public interface ResourceBackend {
        int createTexture2D(int levels, int internalFormat, int width, int height);

        void destroyTexture2D(int textureHandle);

        default void invalidateTexture2D(int textureHandle, int levels) {
        }

        int createFramebuffer();

        void configureFramebuffer(
            int fboHandle,
            int[] attachmentPoints,
            int[] textureHandles,
            int[] levels,
            int attachmentCount,
            int[] drawBuffers,
            int drawBufferCount
        );

        void destroyFramebuffer(int fboHandle);
    }

    private static final class Gl46ResourceBackend implements ResourceBackend {
        private final Map<Integer, GlTexture2D> texturesById = new HashMap<>();
        private final Map<Integer, GlFramebuffer> framebuffersById = new HashMap<>();

        @Override
        public int createTexture2D(int levels, int internalFormat, int width, int height) {
            GlTexture2D tex = new GlTexture2D();
            tex.allocateImmutable(levels, internalFormat, width, height);
            tex.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
            tex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
            texturesById.put(tex.id(), tex);
            return tex.id();
        }

        @Override
        public void destroyTexture2D(int textureHandle) {
            GlTexture2D tex = texturesById.remove(textureHandle);
            if (tex != null) {
                tex.close();
            }
        }

        @Override
        public void invalidateTexture2D(int textureHandle, int levels) {
            GlTexture2D tex = texturesById.get(textureHandle);
            if (tex != null) {
                for (int level = 0; level < levels; level++) {
                    tex.invalidateImage(level);
                }
            }
        }

        @Override
        public int createFramebuffer() {
            GlFramebuffer fbo = new GlFramebuffer();
            framebuffersById.put(fbo.id(), fbo);
            return fbo.id();
        }

        @Override
        public void configureFramebuffer(
            int fboHandle,
            int[] attachmentPoints,
            int[] textureHandles,
            int[] levels,
            int attachmentCount,
            int[] drawBuffers,
            int drawBufferCount
        ) {
            GlFramebuffer fbo = framebuffersById.get(fboHandle);
            if (fbo == null) {
                throw new IllegalStateException("Unknown GlFramebuffer handle: " + fboHandle);
            }
            for (int i = 0; i < attachmentCount; i++) {
                fbo.attachTexture(attachmentPoints[i], textureHandles[i], levels[i]);
            }
            if (drawBufferCount == 0) {
                fbo.setDrawBuffer(GL11C.GL_NONE);
            } else if (drawBufferCount == 1) {
                fbo.setDrawBuffer(drawBuffers[0]);
            } else {
                int[] exact = new int[drawBufferCount];
                System.arraycopy(drawBuffers, 0, exact, 0, drawBufferCount);
                fbo.setDrawBuffers(exact);
            }
            fbo.assertComplete();
        }

        @Override
        public void destroyFramebuffer(int fboHandle) {
            GlFramebuffer fbo = framebuffersById.remove(fboHandle);
            if (fbo != null) {
                fbo.close();
            }
        }
    }

    private record TextureAliasKey(int width, int height, int internalFormat, int levels) {
    }

    private record FboAliasKey(int width, int height, int attachmentCount) {
    }

    private static final class PooledTextureEntry {
        final int handle;
        boolean inUse;

        PooledTextureEntry(int handle) {
            this.handle = handle;
        }
    }

    private static final class PooledFboEntry {
        final int handle;
        final int[] lastPoints;
        final int[] lastTextures;
        final int[] lastLevels;
        int lastAttachmentCount = -1;
        boolean inUse;

        PooledFboEntry(int handle, int maxAttachments) {
            this.handle = handle;
            this.lastPoints = new int[maxAttachments];
            this.lastTextures = new int[maxAttachments];
            this.lastLevels = new int[maxAttachments];
        }

        boolean matchesConfiguration(int[] points, int[] textures, int[] levels, int count) {
            if (lastAttachmentCount != count) {
                return false;
            }
            for (int i = 0; i < count; i++) {
                if (lastPoints[i] != points[i] || lastTextures[i] != textures[i] || lastLevels[i] != levels[i]) {
                    return false;
                }
            }
            return true;
        }

        void rememberConfiguration(int[] points, int[] textures, int[] levels, int count) {
            this.lastAttachmentCount = count;
            for (int i = 0; i < count; i++) {
                this.lastPoints[i] = points[i];
                this.lastTextures[i] = textures[i];
                this.lastLevels[i] = levels[i];
            }
        }
    }

    private static final class TextureBucket {
        final int width;
        final int height;
        final int internalFormat;
        final int levels;
        final List<PooledTextureEntry> entries = new ArrayList<>();

        TextureBucket(int width, int height, int internalFormat, int levels) {
            this.width = width;
            this.height = height;
            this.internalFormat = internalFormat;
            this.levels = levels;
        }
    }

    private static final class FboBucket {
        final int attachmentCount;
        final List<PooledFboEntry> entries = new ArrayList<>();

        FboBucket(int attachmentCount) {
            this.attachmentCount = attachmentCount;
        }
    }

    /**
     * Pre-resolved zero-allocation slot used by {@link RenderGraphExecutor} during frame execution.
     */
    public static final class PoolSlot {
        final TransientResourceSpec spec;
        final TextureBucket textureBucket;
        final FboBucket fboBucket;
        final int[] attachmentPoints;
        final int[] attachmentLevels;
        final int[] drawBuffers;
        final int drawBufferCount;
        final int[] scratchTextureHandles;

        PooledTextureEntry activeTexture;
        PooledFboEntry activeFbo;

        private PoolSlot(
            TransientResourceSpec spec,
            TextureBucket textureBucket,
            FboBucket fboBucket
        ) {
            this.spec = spec;
            this.textureBucket = textureBucket;
            this.fboBucket = fboBucket;
            int n = spec.attachments().size();
            this.attachmentPoints = new int[n];
            this.attachmentLevels = new int[n];
            this.drawBuffers = new int[n];
            this.scratchTextureHandles = new int[n];
            int dbCount = 0;
            for (int i = 0; i < n; i++) {
                TransientResourceSpec.AttachmentSpec att = spec.attachments().get(i);
                this.attachmentPoints[i] = att.attachmentPoint();
                this.attachmentLevels[i] = att.level();
                if (att.attachmentPoint() >= GL30C.GL_COLOR_ATTACHMENT0
                    && att.attachmentPoint() <= GL30C.GL_COLOR_ATTACHMENT15) {
                    this.drawBuffers[dbCount++] = att.attachmentPoint();
                }
            }
            this.drawBufferCount = dbCount;
        }

        public int handle() {
            if (spec.kind() == TransientResourceSpec.ResourceKind.TEXTURE_2D) {
                if (activeTexture == null) {
                    throw new IllegalStateException("Texture slot '" + spec.name() + "' is not currently acquired");
                }
                return activeTexture.handle;
            }
            if (activeFbo == null) {
                throw new IllegalStateException("FBO slot '" + spec.name() + "' is not currently acquired");
            }
            return activeFbo.handle;
        }
    }

    private final ResourceBackend backend;
    private final Map<TextureAliasKey, TextureBucket> textureBuckets = new HashMap<>();
    private final Map<FboAliasKey, FboBucket> fboBuckets = new HashMap<>();
    private final Map<String, PoolSlot> slotsByName = new HashMap<>();

    private int createdTextures;
    private int createdFramebuffers;
    private int activeTextures;
    private int activeFramebuffers;
    private int reuseHits;
    private boolean invalidateOnRelease = true;
    private long invalidatedTextureCount;
    private boolean closed;

    public TransientResourcePool() {
        this(new Gl46ResourceBackend());
    }

    public TransientResourcePool(ResourceBackend backend) {
        this.backend = Objects.requireNonNull(backend, "backend");
    }

    /**
     * Registers a transient resource specification and resolves its aliasing bucket ahead of frame execution.
     */
    public PoolSlot register(TransientResourceSpec spec) {
        ensureOpen();
        Objects.requireNonNull(spec, "spec");
        PoolSlot existing = slotsByName.get(spec.name());
        if (existing != null && existing.spec.equals(spec)) {
            return existing;
        }
        PoolSlot slot;
        if (spec.kind() == TransientResourceSpec.ResourceKind.TEXTURE_2D) {
            TextureAliasKey key = new TextureAliasKey(spec.width(), spec.height(), spec.internalFormat(), spec.levels());
            TextureBucket bucket = textureBuckets.computeIfAbsent(
                key,
                k -> new TextureBucket(k.width(), k.height(), k.internalFormat(), k.levels())
            );
            slot = new PoolSlot(spec, bucket, null);
        } else {
            FboAliasKey key = new FboAliasKey(spec.width(), spec.height(), spec.attachments().size());
            FboBucket bucket = fboBuckets.computeIfAbsent(key, k -> new FboBucket(k.attachmentCount()));
            slot = new PoolSlot(spec, null, bucket);
        }
        slotsByName.put(spec.name(), slot);
        return slot;
    }

    /**
     * Acquires a pooled {@code TEXTURE_2D} for {@code slot} (zero allocation after warmup).
     */
    public int acquireTexture(PoolSlot slot) {
        ensureOpen();
        if (slot.spec.kind() != TransientResourceSpec.ResourceKind.TEXTURE_2D) {
            throw new IllegalArgumentException("Slot '" + slot.spec.name() + "' is not a TEXTURE_2D");
        }
        if (slot.activeTexture != null) {
            throw new IllegalStateException("Slot '" + slot.spec.name() + "' already acquired");
        }

        TextureBucket bucket = slot.textureBucket;
        List<PooledTextureEntry> entries = bucket.entries;
        for (int i = 0; i < entries.size(); i++) {
            PooledTextureEntry entry = entries.get(i);
            if (!entry.inUse) {
                entry.inUse = true;
                slot.activeTexture = entry;
                activeTextures++;
                reuseHits++;
                return entry.handle;
            }
        }

        int handle = backend.createTexture2D(bucket.levels, bucket.internalFormat, bucket.width, bucket.height);
        PooledTextureEntry entry = new PooledTextureEntry(handle);
        entry.inUse = true;
        entries.add(entry);
        slot.activeTexture = entry;
        createdTextures++;
        activeTextures++;
        return handle;
    }

    public int acquireTexture(TransientResourceSpec spec) {
        return acquireTexture(register(spec));
    }

    /**
     * Releases a previously acquired {@code TEXTURE_2D} back into the alias pool.
     */
    public void releaseTexture(PoolSlot slot) {
        ensureOpen();
        PooledTextureEntry entry = slot.activeTexture;
        if (entry == null) {
            throw new IllegalStateException("Texture slot '" + slot.spec.name() + "' is not active");
        }
        if (invalidateOnRelease) {
            backend.invalidateTexture2D(entry.handle, slot.textureBucket.levels);
            invalidatedTextureCount++;
        }
        slot.activeTexture = null;
        entry.inUse = false;
        activeTextures--;
    }

    public void releaseTexture(TransientResourceSpec spec) {
        PoolSlot slot = slotsByName.get(spec.name());
        if (slot == null) {
            throw new IllegalStateException("Unknown resource slot: " + spec.name());
        }
        releaseTexture(slot);
    }

    /**
     * Acquires a pooled {@code FBO} for {@code slot} with {@code attachmentTextureHandles} attached.
     */
    public int acquireFramebuffer(PoolSlot slot, int[] attachmentTextureHandles) {
        ensureOpen();
        if (slot.spec.kind() != TransientResourceSpec.ResourceKind.FBO) {
            throw new IllegalArgumentException("Slot '" + slot.spec.name() + "' is not an FBO");
        }
        if (slot.activeFbo != null) {
            throw new IllegalStateException("FBO slot '" + slot.spec.name() + "' already acquired");
        }
        int attCount = slot.attachmentPoints.length;
        if (attachmentTextureHandles.length < attCount) {
            throw new IllegalArgumentException("Insufficient attachment handles for FBO '" + slot.spec.name() + "'");
        }

        FboBucket bucket = slot.fboBucket;
        List<PooledFboEntry> entries = bucket.entries;
        PooledFboEntry chosen = null;
        // Prefer an entry already bound to the exact same attachment handles to avoid redundant FBO rebinding.
        for (int i = 0; i < entries.size(); i++) {
            PooledFboEntry candidate = entries.get(i);
            if (!candidate.inUse && candidate.matchesConfiguration(
                slot.attachmentPoints,
                attachmentTextureHandles,
                slot.attachmentLevels,
                attCount
            )) {
                chosen = candidate;
                reuseHits++;
                break;
            }
        }
        if (chosen == null) {
            for (int i = 0; i < entries.size(); i++) {
                PooledFboEntry candidate = entries.get(i);
                if (!candidate.inUse) {
                    chosen = candidate;
                    reuseHits++;
                    break;
                }
            }
        }
        if (chosen == null) {
            int fboHandle = backend.createFramebuffer();
            chosen = new PooledFboEntry(fboHandle, attCount);
            entries.add(chosen);
            createdFramebuffers++;
        }

        chosen.inUse = true;
        if (!chosen.matchesConfiguration(
            slot.attachmentPoints,
            attachmentTextureHandles,
            slot.attachmentLevels,
            attCount
        )) {
            backend.configureFramebuffer(
                chosen.handle,
                slot.attachmentPoints,
                attachmentTextureHandles,
                slot.attachmentLevels,
                attCount,
                slot.drawBuffers,
                slot.drawBufferCount
            );
            chosen.rememberConfiguration(
                slot.attachmentPoints,
                attachmentTextureHandles,
                slot.attachmentLevels,
                attCount
            );
        }

        slot.activeFbo = chosen;
        activeFramebuffers++;
        return chosen.handle;
    }

    public void releaseFramebuffer(PoolSlot slot) {
        ensureOpen();
        PooledFboEntry entry = slot.activeFbo;
        if (entry == null) {
            throw new IllegalStateException("FBO slot '" + slot.spec.name() + "' is not active");
        }
        slot.activeFbo = null;
        entry.inUse = false;
        activeFramebuffers--;
    }

    public int createdTextureCount() {
        return createdTextures;
    }

    public int createdFramebufferCount() {
        return createdFramebuffers;
    }

    public int activeTextureCount() {
        return activeTextures;
    }

    public int activeFramebufferCount() {
        return activeFramebuffers;
    }

    public int reuseHitCount() {
        return reuseHits;
    }

    public void setInvalidateOnRelease(boolean invalidateOnRelease) {
        this.invalidateOnRelease = invalidateOnRelease;
    }

    public boolean isInvalidateOnRelease() {
        return invalidateOnRelease;
    }

    public long invalidatedTextureCount() {
        return invalidatedTextureCount;
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("TransientResourcePool is already closed");
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            for (FboBucket bucket : fboBuckets.values()) {
                for (PooledFboEntry entry : bucket.entries) {
                    backend.destroyFramebuffer(entry.handle);
                }
                bucket.entries.clear();
            }
            for (TextureBucket bucket : textureBuckets.values()) {
                for (PooledTextureEntry entry : bucket.entries) {
                    backend.destroyTexture2D(entry.handle);
                }
                bucket.entries.clear();
            }
            slotsByName.clear();
            textureBuckets.clear();
            fboBuckets.clear();
            activeTextures = 0;
            activeFramebuffers = 0;
        }
    }
}
