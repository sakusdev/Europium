package org.sakus.europium.bridge.render;

import org.sakus.europium.bridge.meshing.MeshingCaptureContext;
import org.sakus.europium.bridge.meshing.SpriteMaterialMapper;
import org.sakus.europium.bridge.mixin.SpriteContentsAccessor;
import org.sakus.europium.coregl.layout.MaterialEntryLayout;
import org.sakus.europium.coregl.layout.SectionInfoLayout;
import org.sakus.europium.pipeline.light.ClusteredLightManager;
import org.sakus.europium.pipeline.mvp.MvpRenderPipeline;
import org.sakus.europium.pipeline.section.SectionTableManager;
import org.sakus.europium.pipeline.section.WorldEnvironmentState;
import org.sakus.europium.pipeline.texture.BiomeColorMapManager;
import org.sakus.europium.pipeline.texture.TextureArrayBucketManager;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.GlowSquid;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.entity.monster.MagmaCube;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.AbstractHurtingProjectile;
import net.minecraft.world.entity.projectile.SpectralArrow;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Isolated render-thread helper touching Minecraft {@link SpriteContents}
 * and {@link BiomeColors} classes so {@link EuropiumWorldRenderer} can load in pure JUnit tests
 * without Minecraft classes on {@code testRuntimeClasspath}.
 */
final class MinecraftTextureAndBiomeBridge {
    private static final int MAX_EXPANDED_ANIM_FRAMES = 256;

    record AllocatedSprite(int bucketId, int baseLayer, int frameCount, float frameTime, int pbrFlags) {
        static final AllocatedSprite LEGACY_FALLBACK =
            new AllocatedSprite(MaterialEntryLayout.BUCKET_LEGACY_ATLAS, 0, 1, 0.0f, 0);
    }

    private final BlockPos.MutableBlockPos biomeMutablePos = new BlockPos.MutableBlockPos();
    private final BlockPos.MutableBlockPos eyeLightPos = new BlockPos.MutableBlockPos();
    private final int[] biomeGridGrass = new int[25];
    private final int[] biomeGridFoliage = new int[25];
    private final float[] itemLightScratch = new float[5];
    private float wetness;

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
        org.sakus.europium.bridge.meshing.BlockAtlasSpriteLookup.updateFromAtlas(blockAtlas);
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

    private static final class SpriteAnimReflect {
        private static final Field ANIMATED_TEXTURE = resolveField(SpriteContents.class, "animatedTexture", "f_244575_");
        private static volatile Field FRAMES;
        private static volatile Field INTERPOLATE_FRAMES;
        private static volatile Field FRAME_INDEX;
        private static volatile Field FRAME_TIME;

        private static Field resolveField(Class<?> cls, String mojmapName, String srgName) {
            for (String candidate : new String[] { mojmapName, srgName }) {
                try {
                    Field f = cls.getDeclaredField(candidate);
                    f.setAccessible(true);
                    return f;
                } catch (NoSuchFieldException ignored) {
                }
            }
            return null;
        }

        static Object getAnimatedTexture(SpriteContents contents) {
            if (ANIMATED_TEXTURE == null) {
                return null;
            }
            try {
                return ANIMATED_TEXTURE.get(contents);
            } catch (IllegalAccessException e) {
                return null;
            }
        }

        static List<?> getFrames(Object animatedObj) {
            Field f = FRAMES;
            if (f == null) {
                f = resolveField(animatedObj.getClass(), "frames", "f_243714_");
                FRAMES = f;
            }
            if (f == null) {
                return null;
            }
            try {
                return (List<?>) f.get(animatedObj);
            } catch (IllegalAccessException e) {
                return null;
            }
        }

        static boolean isInterpolated(Object animatedObj) {
            Field f = INTERPOLATE_FRAMES;
            if (f == null) {
                f = resolveField(animatedObj.getClass(), "interpolateFrames", "f_244317_");
                INTERPOLATE_FRAMES = f;
            }
            if (f == null) {
                return false;
            }
            try {
                return f.getBoolean(animatedObj);
            } catch (IllegalAccessException e) {
                return false;
            }
        }

        static int getFrameIndex(Object frameObj) {
            Field f = FRAME_INDEX;
            if (f == null) {
                f = resolveField(frameObj.getClass(), "index", "f_243751_");
                FRAME_INDEX = f;
            }
            if (f == null) {
                return 0;
            }
            try {
                return f.getInt(frameObj);
            } catch (IllegalAccessException e) {
                return 0;
            }
        }

        static int getFrameTime(Object frameObj) {
            Field f = FRAME_TIME;
            if (f == null) {
                f = resolveField(frameObj.getClass(), "time", "f_244553_");
                FRAME_TIME = f;
            }
            if (f == null) {
                return 1;
            }
            try {
                return f.getInt(frameObj);
            } catch (IllegalAccessException e) {
                return 1;
            }
        }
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
        NativeImage orig = ((SpriteContentsAccessor) (Object) contents).europium$getOriginalImage();
        if (orig == null || orig.getWidth() < w || orig.getHeight() < h) {
            return new UploadOutcome(AllocatedSprite.LEGACY_FALLBACK, scratchPtr, scratchBytes);
        }

        int stripFrames = Math.max(1, orig.getHeight() / h);
        List<Integer> frameIndices = new ArrayList<>(stripFrames);
        float frameTime = 1.0f;
        boolean interpolated = false;

        Object animatedObj = SpriteAnimReflect.getAnimatedTexture(contents);
        if (animatedObj != null) {
            interpolated = SpriteAnimReflect.isInterpolated(animatedObj);
            List<?> rawFrames = SpriteAnimReflect.getFrames(animatedObj);
            if (rawFrames != null && !rawFrames.isEmpty()) {
                List<Integer> rawIndices = new ArrayList<>(rawFrames.size());
                List<Integer> rawTimes = new ArrayList<>(rawFrames.size());
                for (Object frameObj : rawFrames) {
                    if (frameObj != null) {
                        rawIndices.add(Math.max(0, Math.min(stripFrames - 1, SpriteAnimReflect.getFrameIndex(frameObj))));
                        rawTimes.add(Math.max(1, SpriteAnimReflect.getFrameTime(frameObj)));
                    }
                }
                if (rawIndices.isEmpty()) {
                    for (int f = 0; f < stripFrames; f++) {
                        frameIndices.add(f);
                    }
                    frameTime = 1.0f;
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
            int secX = EuropiumWorldRenderer.unpackSectionX(key);
            int secY = EuropiumWorldRenderer.unpackSectionY(key);
            int secZ = EuropiumWorldRenderer.unpackSectionZ(key);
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

    void updateWorldEnvironmentAndDynamicLights(
        MvpRenderPipeline active,
        Camera camera,
        ClientLevel level,
        float partialTick
    ) {
        if (active == null || level == null || camera == null) {
            return;
        }
        WorldEnvironmentState env = active.environmentState();

        Vec3 camPos = camera.getPosition();
        double camX = camPos.x;
        double camY = camPos.y;
        double camZ = camPos.z;

        float rainStrength = level.getRainLevel(partialTick);
        float thunderStrength = level.getThunderLevel(partialTick);
        if (rainStrength > wetness) {
            wetness = Math.min(1.0f, wetness + 0.01f);
        } else {
            wetness = Math.max(0.0f, wetness - 0.002f);
        }

        Vec3 skyVec = level.getSkyColor(camPos, partialTick);
        float[] fogRgba = RenderSystem.getShaderFogColor();
        float fogR = fogRgba != null && fogRgba.length >= 3 ? fogRgba[0] : (float) skyVec.x;
        float fogG = fogRgba != null && fogRgba.length >= 3 ? fogRgba[1] : (float) skyVec.y;
        float fogB = fogRgba != null && fogRgba.length >= 3 ? fogRgba[2] : (float) skyVec.z;
        env.setSkyAndWeather(
            (float) skyVec.x,
            (float) skyVec.y,
            (float) skyVec.z,
            rainStrength,
            fogR,
            fogG,
            fogB,
            thunderStrength,
            wetness
        );

        float sunAngle = level.getSunAngle(partialTick);
        float rawSx = (float) -Math.sin(sunAngle);
        float rawSy = (float) Math.cos(sunAngle);
        float rawSz = 0.25f;
        float invLen = 1.0f / (float) Math.sqrt(rawSx * rawSx + rawSy * rawSy + rawSz * rawSz);
        float sunDirX = rawSx * invLen;
        float sunDirY = rawSy * invLen;
        float sunDirZ = rawSz * invLen;

        float dayFactor = Math.max(0.0f, Math.min(1.0f, (sunDirY + 0.1f) * 2.5f));
        float sunR = 1.0f;
        float sunG = 0.58f + 0.38f * dayFactor;
        float sunB = 0.34f + 0.54f * dayFactor;
        float dayTimeNorm = (level.getDayTime() % 24000L) / 24000.0f;
        float dimId = 0.0f;
        if (level.dimension() == Level.NETHER) {
            dimId = -1.0f;
        } else if (level.dimension() == Level.END) {
            dimId = 1.0f;
        }
        env.setCelestialAndDimension(
            sunR,
            sunG,
            sunB,
            dayTimeNorm,
            -sunDirX,
            -sunDirY,
            -sunDirZ,
            level.getMoonPhase(),
            dimId
        );

        FogType fluid = camera.getFluidInCamera();
        float fluidId = switch (fluid) {
            case WATER -> 1.0f;
            case LAVA -> 2.0f;
            case POWDER_SNOW -> 3.0f;
            default -> 0.0f;
        };
        eyeLightPos.set((int) Math.floor(camX), (int) Math.floor(camY), (int) Math.floor(camZ));
        float eyeSky = level.getBrightness(LightLayer.SKY, eyeLightPos) / 15.0f;
        float eyeBlock = level.getBrightness(LightLayer.BLOCK, eyeLightPos) / 15.0f;

        Minecraft mc = Minecraft.getInstance();
        Player localPlayer = mc != null ? mc.player : null;
        float nightVision = (localPlayer != null && localPlayer.hasEffect(MobEffects.NIGHT_VISION)) ? 1.0f : 0.0f;
        float darkness = (localPlayer != null && localPlayer.hasEffect(MobEffects.DARKNESS)) ? 1.0f : 0.0f;
        Vector3f look = camera.getLookVector();
        env.setEyeAndVision(
            eyeSky,
            eyeBlock,
            fluidId,
            look.x,
            look.y,
            look.z,
            RenderSystem.getShaderFogStart(),
            RenderSystem.getShaderFogEnd(),
            nightVision,
            darkness
        );

        if (!active.isClusteredLightsEnabled()) {
            env.clearHeldLights();
            return;
        }

        // Handheld dynamic lights (1st/3rd person)
        env.clearHeldLights();
        boolean firstPerson = !camera.isDetached();
        if (localPlayer != null) {
            Vector3f left = camera.getLeftVector();
            Vector3f up = camera.getUpVector();
            if (classifyItemLight(localPlayer.getMainHandItem(), itemLightScratch)) {
                float lx;
                float ly;
                float lz;
                if (firstPerson) {
                    lx = look.x * 0.45f - left.x * 0.30f - up.x * 0.16f;
                    ly = look.y * 0.45f - left.y * 0.30f - up.y * 0.16f;
                    lz = look.z * 0.45f - left.z * 0.30f - up.z * 0.16f;
                } else {
                    lx = (float) (localPlayer.getX() - camX);
                    ly = (float) (localPlayer.getEyeY() - 0.35 - camY);
                    lz = (float) (localPlayer.getZ() - camZ);
                }
                env.setHeldLightMain(
                    lx,
                    ly,
                    lz,
                    itemLightScratch[3],
                    itemLightScratch[0],
                    itemLightScratch[1],
                    itemLightScratch[2],
                    itemLightScratch[4]
                );
            }
            if (classifyItemLight(localPlayer.getOffhandItem(), itemLightScratch)) {
                float lx;
                float ly;
                float lz;
                if (firstPerson) {
                    lx = look.x * 0.45f + left.x * 0.30f - up.x * 0.16f;
                    ly = look.y * 0.45f + left.y * 0.30f - up.y * 0.16f;
                    lz = look.z * 0.45f + left.z * 0.30f - up.z * 0.16f;
                } else {
                    lx = (float) (localPlayer.getX() - camX);
                    ly = (float) (localPlayer.getEyeY() - 0.35 - camY);
                    lz = (float) (localPlayer.getZ() - camZ);
                }
                env.setHeldLightOff(
                    lx,
                    ly,
                    lz,
                    itemLightScratch[3],
                    itemLightScratch[0],
                    itemLightScratch[1],
                    itemLightScratch[2],
                    itemLightScratch[4]
                );
            }
        }

        // World entity & dropped-item dynamic lights via ClusteredLightManager (binding 0..24x16x9)
        ClusteredLightManager lightMgr = active.clusteredLightManager();
        lightMgr.beginFrameLights();
        for (Entity entity : level.entitiesForRendering()) {
            if (lightMgr.lightCount() >= ClusteredLightManager.MAX_LIGHTS) {
                break;
            }
            float rx = (float) (entity.getX() - camX);
            float ry = (float) (entity.getY() + entity.getBbHeight() * 0.5 - camY);
            float rz = (float) (entity.getZ() - camZ);
            float distSq = rx * rx + ry * ry + rz * rz;
            if (distSq > 2304.0f) { // 48m cutoff
                continue;
            }
            if (entity.isOnFire()) {
                lightMgr.addPointLight(rx, ry, rz, 13.0f, 1.0f, 0.58f, 0.22f, 1.15f);
                continue;
            }
            if (entity instanceof ItemEntity itemEntity) {
                if (classifyItemLight(itemEntity.getItem(), itemLightScratch)) {
                    lightMgr.addPointLight(
                        rx,
                        ry + 0.15f,
                        rz,
                        itemLightScratch[3],
                        itemLightScratch[0],
                        itemLightScratch[1],
                        itemLightScratch[2],
                        itemLightScratch[4]
                    );
                }
                continue;
            }
            if (entity instanceof Blaze || entity instanceof MagmaCube || entity instanceof AbstractHurtingProjectile) {
                lightMgr.addPointLight(rx, ry, rz, 12.0f, 1.0f, 0.55f, 0.18f, 1.0f);
                continue;
            }
            if (entity instanceof GlowSquid) {
                lightMgr.addPointLight(rx, ry, rz, 10.0f, 0.28f, 0.88f, 0.84f, 0.85f);
                continue;
            }
            if (entity instanceof EndCrystal) {
                lightMgr.addPointLight(rx, ry, rz, 13.0f, 0.92f, 0.42f, 1.0f, 1.05f);
                continue;
            }
            if (entity instanceof PrimedTnt || entity instanceof SpectralArrow) {
                lightMgr.addPointLight(rx, ry, rz, 10.0f, 1.0f, 0.88f, 0.42f, 0.95f);
                continue;
            }
            if (entity instanceof Allay) {
                lightMgr.addPointLight(rx, ry, rz, 8.0f, 0.42f, 0.82f, 1.0f, 0.72f);
                continue;
            }
            if (entity instanceof ExperienceOrb) {
                lightMgr.addPointLight(rx, ry, rz, 5.5f, 0.65f, 1.0f, 0.35f, 0.45f);
                continue;
            }
            if (entity instanceof LivingEntity living && (entity != localPlayer || !firstPerson)) {
                if (classifyItemLight(living.getMainHandItem(), itemLightScratch)
                    || classifyItemLight(living.getOffhandItem(), itemLightScratch)) {
                    lightMgr.addPointLight(
                        rx,
                        (float) (living.getEyeY() - 0.35 - camY),
                        rz,
                        itemLightScratch[3],
                        itemLightScratch[0],
                        itemLightScratch[1],
                        itemLightScratch[2],
                        itemLightScratch[4]
                    );
                }
            }
        }
    }

    private static boolean classifyItemLight(ItemStack stack, float[] outRgbiRadius) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        Item item = stack.getItem();
        if (item == Items.TORCH || item == Items.CAMPFIRE || item == Items.JACK_O_LANTERN) {
            return setLight(outRgbiRadius, 1.0f, 0.68f, 0.32f, 14.0f, 1.25f);
        }
        if (item == Items.LANTERN || item == Items.SHROOMLIGHT) {
            return setLight(outRgbiRadius, 1.0f, 0.76f, 0.40f, 15.0f, 1.35f);
        }
        if (item == Items.GLOWSTONE || item == Items.GLOWSTONE_DUST || item == Items.TORCHFLOWER) {
            return setLight(outRgbiRadius, 1.0f, 0.82f, 0.46f, 15.0f, 1.30f);
        }
        if (item == Items.LAVA_BUCKET || item == Items.BLAZE_ROD || item == Items.BLAZE_POWDER
            || item == Items.MAGMA_CREAM || item == Items.MAGMA_BLOCK || item == Items.FIRE_CHARGE) {
            return setLight(outRgbiRadius, 1.0f, 0.46f, 0.14f, 15.0f, 1.35f);
        }
        if (item == Items.SOUL_TORCH || item == Items.SOUL_LANTERN || item == Items.SOUL_CAMPFIRE) {
            return setLight(outRgbiRadius, 0.32f, 0.85f, 0.96f, 11.5f, 1.15f);
        }
        if (item == Items.SEA_LANTERN || item == Items.BEACON || item == Items.CONDUIT) {
            return setLight(outRgbiRadius, 0.72f, 0.94f, 1.0f, 15.0f, 1.35f);
        }
        if (item == Items.REDSTONE_TORCH) {
            return setLight(outRgbiRadius, 1.0f, 0.24f, 0.18f, 9.0f, 0.95f);
        }
        if (item == Items.END_ROD || item == Items.SPECTRAL_ARROW || item == Items.NETHER_STAR) {
            return setLight(outRgbiRadius, 1.0f, 0.94f, 0.82f, 14.0f, 1.25f);
        }
        if (item == Items.OCHRE_FROGLIGHT) {
            return setLight(outRgbiRadius, 1.0f, 0.84f, 0.52f, 15.0f, 1.30f);
        }
        if (item == Items.VERDANT_FROGLIGHT) {
            return setLight(outRgbiRadius, 0.52f, 1.0f, 0.72f, 15.0f, 1.30f);
        }
        if (item == Items.PEARLESCENT_FROGLIGHT || item == Items.CRYING_OBSIDIAN || item == Items.RESPAWN_ANCHOR || item == Items.DRAGON_BREATH) {
            return setLight(outRgbiRadius, 0.86f, 0.56f, 1.0f, 13.0f, 1.15f);
        }
        if (item == Items.GLOW_BERRIES) {
            return setLight(outRgbiRadius, 1.0f, 0.78f, 0.38f, 10.0f, 0.95f);
        }
        if (item == Items.GLOW_INK_SAC || item == Items.GLOW_LICHEN) {
            return setLight(outRgbiRadius, 0.28f, 0.92f, 0.86f, 9.0f, 0.90f);
        }
        if (item == Items.AMETHYST_CLUSTER) {
            return setLight(outRgbiRadius, 0.78f, 0.52f, 1.0f, 7.5f, 0.85f);
        }
        if (item instanceof BlockItem blockItem) {
            int emission = blockItem.getBlock().defaultBlockState().getLightEmission();
            if (emission > 0) {
                float rad = Math.max(4.5f, emission);
                float intensity = (emission / 15.0f) * 1.25f;
                return setLight(outRgbiRadius, 1.0f, 0.76f, 0.44f, rad, intensity);
            }
        }
        return false;
    }

    private static boolean setLight(float[] out, float r, float g, float b, float radius, float intensity) {
        out[0] = r;
        out[1] = g;
        out[2] = b;
        out[3] = radius;
        out[4] = intensity;
        return true;
    }
}
