package org.sakus.europium.bridge.meshing;

import org.sakus.europium.bridge.mixin.TextureAtlasAccessor;
import java.util.Map;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;

/**
 * Thread-safe snapshot of baked {@link TextureAtlas} sprites so Sodium meshing workers
 * can resolve the true {@link TextureAtlasSprite} for mod CTM quads that pass {@code null}
 * or mismatching sprites into {@link MeshingCaptureContext}.
 */
public final class BlockAtlasSpriteLookup {
    private static volatile TextureAtlasSprite[] sprites = new TextureAtlasSprite[0];
    private static volatile TextureAtlas lastAtlas;
    private static volatile int lastTexId = -1;
    private static volatile int lastCount = -1;
    private static volatile TextureAtlasSprite lastFirst;

    private BlockAtlasSpriteLookup() {
    }

    /**
     * Snapshots baked sprites on the render thread whenever the block atlas reloads or changes.
     */
    public static void updateFromAtlas(TextureAtlas atlas) {
        if (atlas == null) {
            return;
        }
        Map<ResourceLocation, TextureAtlasSprite> map = ((TextureAtlasAccessor) (Object) atlas).europium$getTexturesByName();
        if (map == null || map.isEmpty()) {
            return;
        }
        int texId = atlas.getId();
        int count = map.size();
        TextureAtlasSprite first = map.values().iterator().next();
        if (atlas == lastAtlas && texId == lastTexId && count == lastCount && first == lastFirst && sprites.length == count) {
            return;
        }
        TextureAtlasSprite[] arr = map.values().toArray(new TextureAtlasSprite[0]);
        sprites = arr;
        lastAtlas = atlas;
        lastTexId = texId;
        lastCount = count;
        lastFirst = first;
    }

    /**
     * Finds the tightest-fitting sprite in the current block atlas whose UV rect contains {@code (u, v)}.
     */
    public static TextureAtlasSprite findContaining(float u, float v) {
        TextureAtlasSprite[] list = sprites;
        TextureAtlasSprite best = null;
        float bestArea = Float.MAX_VALUE;
        for (int i = 0; i < list.length; i++) {
            TextureAtlasSprite sp = list[i];
            if (sp == null) {
                continue;
            }
            float u0 = sp.getU0();
            float u1 = sp.getU1();
            float v0 = sp.getV0();
            float v1 = sp.getV1();
            if (u >= u0 - 1e-5f && u <= u1 + 1e-5f && v >= v0 - 1e-5f && v <= v1 + 1e-5f) {
                float area = Math.abs(u1 - u0) * Math.abs(v1 - v0);
                if (area > 0.0f && area < bestArea) {
                    bestArea = area;
                    best = sp;
                }
            }
        }
        return best;
    }
}
