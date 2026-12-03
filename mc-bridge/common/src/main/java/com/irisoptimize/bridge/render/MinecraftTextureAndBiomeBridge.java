package com.irisoptimize.bridge.render;

import com.irisoptimize.bridge.meshing.MeshingCaptureContext;
import com.irisoptimize.bridge.meshing.SpriteMaterialMapper;
import com.irisoptimize.bridge.mixin.SpriteContentsAccessor;
import com.irisoptimize.coregl.layout.MaterialEntryLayout;
import com.irisoptimize.coregl.layout.SectionInfoLayout;
import com.irisoptimize.pipeline.mvp.MvpRenderPipeline;
import com.irisoptimize.pipeline.section.SectionTableManager;
import com.irisoptimize.pipeline.texture.BiomeColorMapManager;
import com.irisoptimize.pipeline.texture.TextureArrayBucketManager;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.metadata.animation.AnimationMetadataSection;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.lwjgl.system.MemoryUtil;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Isolated render-thread helper touching Minecraft {@link SpriteContents}, {@link AnimationMetadataSection},
 * and {@link BiomeColors} classes so {@link IrisOptimizeWorldRenderer} can load in pure JUnit tests
 * without Minecraft classes on {@code testRuntimeClasspath}.
 */
final class MinecraftTextureAndBiomeBridge {
    private static final int MAX_EXPANDED_ANIM_FRAMES = 256;

    record AllocatedSprite(int bucketId, int baseLayer, int frameCount, float frameTime, int pbrFlags) {
        static final AllocatedSprite LEGACY_FALLBACK =
            new AllocatedSprite(MaterialEntryLayout.BUCKET_LEGACY_ATLAS, 0, 1, 0.0f, 0);
    }

    private final BlockPos.MutableBlockPos biomeMutablePos = new BlockPos.MutableBlockPos();
    private final int[] biomeGridGrass = new int[25];
    private final int[] biomeGridFoliage = new int[25];

    boolean extractChunkBiomeColorsIfNeeded(
        MvpRenderPipeline active,
        int secX,
        int secY,
        int secZ,
        int[] biomeGrassScratch,
        int[] biomeFoliageScratch,
        boolean[] biomeRingValid,
        long[] biomeRingKeys
    ) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return false;
        }
        ClientLevel level = mc.level;
        BiomeColorMapManager biomeMap = active.biomeColorMap();
        int slot = biomeMap.slotIndex(secX, secZ);
        long chunkKey = (((long) secX) << 32) | (secZ & 0xFFFFFFFFL);
        if (biomeRingValid[slot] && biomeRingKeys[slot] == chunkKey) {
            return false;
        }

        int baseX = secX << 4;
        int baseZ = secZ << 4;
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight() - 1;
        int fallbackY = Math.max(minY, Math.min(maxY, secY << 4));

        // 5-tap probe (4 corners + center) first; single-biome chunks exit without 251 extra calls.
        sampleBiomeColumnPoint(level, baseX, baseZ, minY, maxY, fallbackY, 0);
        sampleBiomeColumnPoint(level, baseX + 15, baseZ, minY, maxY, fallbackY, 4);
        sampleBiomeColumnPoint(level, baseX + 8, baseZ + 8, minY, maxY, fallbackY, 12);
        sampleBiomeColumnPoint(level, baseX, baseZ + 15, minY, maxY, fallbackY, 20);
        sampleBiomeColumnPoint(level, baseX + 15, baseZ + 15, minY, maxY, fallbackY, 24);

        if (BiomeColorMapManager.areFiveTapProbesUniform(biomeGridGrass, biomeGridFoliage)) {
            Arrays.fill(biomeGrassScratch, 0, 256, biomeGridGrass[0]);
            Arrays.fill(biomeFoliageScratch, 0, 256, biomeGridFoliage[0]);
        } else {
            int[] coords = BiomeColorMapManager.BIOME_GRID_5X5_COORDS;
            for (int gz = 0; gz < 5; gz++) {
                int wz = baseZ + coords[gz];
                int row = gz * 5;
                for (int gx = 0; gx < 5; gx++) {
                    int idx = row + gx;
                    if (idx == 0 || idx == 4 || idx == 12 || idx == 20 || idx == 24) {
                        continue;
                    }
                    sampleBiomeColumnPoint(level, baseX + coords[gx], wz, minY, maxY, fallbackY, idx);
                }
            }
            BiomeColorMapManager.interpolateBiomeGrid5x5(biomeGridGrass, biomeGrassScratch);
            BiomeColorMapManager.interpolateBiomeGrid5x5(biomeGridFoliage, biomeFoliageScratch);
        }

        biomeMap.queueChunkColorsArgb(secX, secZ, biomeGrassScratch, biomeFoliageScratch);
        biomeRingValid[slot] = true;
        biomeRingKeys[slot] = chunkKey;
        return true;
    }

    private void sampleBiomeColumnPoint(
        ClientLevel level,
        int wx,
        int wz,
        int minY,
        int maxY,
        int fallbackY,
        int dstIdx
    ) {
        int surfY = level.getHeight(Heightmap.Types.WORLD_SURFACE, wx, wz) - 1;
        int sampleY = (surfY >= minY && surfY <= maxY) ? surfY : fallbackY;
        biomeMutablePos.set(wx, sampleY, wz);
        biomeGridGrass[dstIdx] = BiomeColors.getAverageGrassColor(level, biomeMutablePos);
        biomeGridFoliage[dstIdx] = BiomeColors.getAverageFoliageColor(level, biomeMutablePos);
    }

    long syncSpritesToTextureArrays(
        MvpRenderPipeline active,
        SpriteMaterialMapper materialMapper,
        Map<String, AllocatedSprite> uploadedSprites,
        long spriteUploadScratchPtr,
        int[] scratchStatsBox,
        int startId,
        int endId
    ) {
        scratchStatsBox[1] = 0;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getTextureManager() == null) {
            return spriteUploadScratchPtr;
        }
        AbstractTexture rawAtlas = mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
        if (!(rawAtlas instanceof TextureAtlas blockAtlas)) {
            return spriteUploadScratchPtr;
        }
        TextureArrayBucketManager buckets = active.textureArrayManager();
        var registry = active.materialRegistry();
        boolean[] dirtyMipBuckets = null;
        int uploadedCount = 0;

        for (int id = startId; id < endId; id++) {
            String spriteName = materialMapper.spriteName(id);
            if (spriteName == null || spriteName.isBlank()) {
                continue;
            }
            AllocatedSprite alloc = uploadedSprites.get(spriteName);
            if (alloc == null) {
                UploadOutcome outcome = uploadSpriteToBuckets(
                    blockAtlas, buckets, spriteName, spriteUploadScratchPtr, scratchStatsBox[0]
                );
                alloc = outcome.alloc;
                spriteUploadScratchPtr = outcome.scratchPtr;
                scratchStatsBox[0] = outcome.scratchBytes;
                uploadedSprites.put(spriteName, alloc);
                uploadedCount++;
                if (alloc.bucketId() >= 0 && alloc.bucketId() < TextureArrayBucketManager.BUCKET_COUNT
                    && !buckets.isBucketCompressed(alloc.bucketId())) {
                    if (dirtyMipBuckets == null) {
                        dirtyMipBuckets = new boolean[TextureArrayBucketManager.BUCKET_COUNT];
                    }
                    dirtyMipBuckets[alloc.bucketId()] = true;
                }
            }
            SpriteMaterialMapper.Entry e = materialMapper.getEntry(id);
            registry.setMaterial(
                id,
                alloc.bucketId(),
                alloc.baseLayer(),
                alloc.frameCount(),
                alloc.frameTime(),
                alloc.pbrFlags(),
                e.alphaCutoff(),
                e.tintPacked(),
                e.uMin(),
                e.vMin(),
                e.uSpan(),
                e.vSpan()
            );
        }

        if (dirtyMipBuckets != null) {
            for (int b = 0; b < TextureArrayBucketManager.BUCKET_COUNT; b++) {
                if (dirtyMipBuckets[b]) {
                    buckets.generateBucketMipmaps(b);
                }
            }
        }
        scratchStatsBox[1] = uploadedCount;
        return spriteUploadScratchPtr;
    }

    private record UploadOutcome(AllocatedSprite alloc, long scratchPtr, int scratchBytes) {
    }

    private static UploadOutcome uploadSpriteToBuckets(
        TextureAtlas blockAtlas,
        TextureArrayBucketManager buckets,
        String spriteName,
        long scratchPtr,
        int scratchBytes
    ) {
        ResourceLocation loc = ResourceLocation.tryParse(spriteName);
        if (loc == null) {
            return new UploadOutcome(AllocatedSprite.LEGACY_FALLBACK, scratchPtr, scratchBytes);
        }
        TextureAtlasSprite sprite = blockAtlas.getSprite(loc);
        if (sprite == null || sprite.contents() == null) {
            return new UploadOutcome(AllocatedSprite.LEGACY_FALLBACK, scratchPtr, scratchBytes);
        }
        SpriteContents contents = sprite.contents();
        int w = contents.width();
        int h = contents.height();
        int bucket = TextureArrayBucketManager.selectBucket(w, h);
        if (bucket < 0) {
            return new UploadOutcome(AllocatedSprite.LEGACY_FALLBACK, scratchPtr, scratchBytes);
        }
        NativeImage orig = ((SpriteContentsAccessor) (Object) contents).irisOpt$getOriginalImage();
        if (orig == null || orig.getWidth() < w || orig.getHeight() < h) {
            return new UploadOutcome(AllocatedSprite.LEGACY_FALLBACK, scratchPtr, scratchBytes);
        }

        int stripFrames = Math.max(1, orig.getHeight() / h);
        List<Integer> frameIndices = new ArrayList<>(stripFrames);
        float frameTime = 1.0f;
        boolean interpolated = false;

        Optional<AnimationMetadataSection> metaOpt = contents.metadata().getSection(AnimationMetadataSection.SERIALIZER);
        if (metaOpt.isPresent()) {
            AnimationMetadataSection meta = metaOpt.get();
            interpolated = meta.isInterpolatedFrames();
            int defaultTime = Math.max(1, meta.getDefaultFrameTime());
            List<Integer> rawIndices = new ArrayList<>();
            List<Integer> rawTimes = new ArrayList<>();
            meta.forEachFrame((idx, time) -> {
                rawIndices.add(Math.max(0, Math.min(stripFrames - 1, idx)));
                rawTimes.add(time > 0 ? time : defaultTime);
            });
            if (rawIndices.isEmpty()) {
                for (int f = 0; f < stripFrames; f++) {
                    frameIndices.add(f);
                }
                frameTime = defaultTime;
            } else {
                boolean uniform = true;
                int firstTime = rawTimes.get(0);
                for (int i = 1; i < rawTimes.size(); i++) {
                    if (rawTimes.get(i) != firstTime) {
                        uniform = false;
                        break;
                    }
                }
                if (uniform) {
                    frameIndices.addAll(rawIndices);
                    frameTime = firstTime;
                } else {
                    for (int i = 0; i < rawIndices.size() && frameIndices.size() < MAX_EXPANDED_ANIM_FRAMES; i++) {
                        int idx = rawIndices.get(i);
                        int repeat = rawTimes.get(i);
                        for (int r = 0; r < repeat && frameIndices.size() < MAX_EXPANDED_ANIM_FRAMES; r++) {
                            frameIndices.add(idx);
                        }
                    }
                    frameTime = 1.0f;
                }
            }
        } else {
            for (int f = 0; f < stripFrames; f++) {
                frameIndices.add(f);
            }
        }

        int frameCount = Math.max(1, frameIndices.size());
        int baseLayer = buckets.allocateLayers(bucket, frameCount);
        if (baseLayer < 0) {
            return new UploadOutcome(AllocatedSprite.LEGACY_FALLBACK, scratchPtr, scratchBytes);
        }

        int frameBytes = w * h * 4;
        if (frameBytes > scratchBytes || scratchPtr == 0L) {
            long newPtr = scratchPtr == 0L
                ? MemoryUtil.nmemAlloc(frameBytes)
                : MemoryUtil.nmemRealloc(scratchPtr, frameBytes);
            if (newPtr == 0L) {
                throw new OutOfMemoryError("Failed to allocate sprite upload scratch buffer: " + frameBytes + " bytes");
            }
            scratchPtr = newPtr;
            scratchBytes = frameBytes;
        }
        for (int f = 0; f < frameCount; f++) {
            int srcFrame = frameIndices.get(f);
            int yBase = srcFrame * h;
            for (int y = 0; y < h; y++) {
                long rowPtr = scratchPtr + (long) (y * w) * 4L;
                for (int x = 0; x < w; x++) {
                    MemoryUtil.memPutInt(rowPtr + (long) x * 4L, orig.getPixelRGBA(x, yBase + y));
                }
            }
            buckets.uploadLayerRgba8(bucket, baseLayer + f, scratchPtr, false);
        }

        int pbrFlags = MaterialEntryLayout.PBR_FLAG_ARRAY_BACKED
            | (buckets.isBucketCompressed(bucket) ? MaterialEntryLayout.PBR_FLAG_BC7 : 0)
            | (interpolated ? MaterialEntryLayout.PBR_FLAG_INTERPOLATED_ANIM : 0);
        return new UploadOutcome(new AllocatedSprite(bucket, baseLayer, frameCount, frameTime, pbrFlags), scratchPtr, scratchBytes);
    }

    int drainLightDirtySections(
        MvpRenderPipeline active,
        long[] keys,
        int count,
        byte[] lightVoxelScratch,
        int camSecX,
        int camSecY,
        int camSecZ
    ) {
        if (count <= 0) {
            return 0;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return 0;
        }
        LevelLightEngine lightEngine = mc.level.getLightEngine();
        if (lightEngine == null) {
            return 0;
        }
        LayerLightEventListener skyListener = lightEngine.getLayerListener(LightLayer.SKY);
        LayerLightEventListener blockListener = lightEngine.getLayerListener(LightLayer.BLOCK);
        if (skyListener == null && blockListener == null) {
            return 0;
        }
        int updated = 0;
        long lastKey = Long.MIN_VALUE;
        boolean hasLastKey = false;
        for (int i = 0; i < count; i++) {
            long key = keys[i];
            if (hasLastKey && key == lastKey) {
                continue;
            }
            lastKey = key;
            hasLastKey = true;
            int secX = IrisOptimizeWorldRenderer.unpackSectionX(key);
            int secY = IrisOptimizeWorldRenderer.unpackSectionY(key);
            int secZ = IrisOptimizeWorldRenderer.unpackSectionZ(key);
            int sectionId = active.sectionTable().getSectionId(secX, secY, secZ);
            if (sectionId == SectionTableManager.UNLOADED_SECTION_ID) {
                continue;
            }
            SectionPos secPos = SectionPos.of(secX, secY, secZ);
            DataLayer skyLayer = skyListener != null ? skyListener.getDataLayerData(secPos) : null;
            DataLayer blockLayer = blockListener != null ? blockListener.getDataLayerData(secPos) : null;
            int uniformEntry = MeshingCaptureContext.extractVoxelLight4096(skyLayer, blockLayer, lightVoxelScratch);
            if (uniformEntry >= 0) {
                active.updateUniformSectionLight(
                    sectionId,
                    SectionInfoLayout.decodeSkyLight(uniformEntry),
                    SectionInfoLayout.decodeBlockLight(uniformEntry)
                );
            } else {
                active.updateSectionLight(sectionId, lightVoxelScratch, camSecX, camSecY, camSecZ);
            }
            updated++;
        }
        return updated;
    }
}
