package org.sakus.europium.bridge.meshing;

import org.sakus.europium.bridge.mixin.SpriteContentsAccessor;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;

/**
 * Analyzes baked {@link TextureAtlasSprite} alpha channels into a 2D prefix-sum table so
 * meshing workers can promote opaque-subrect {@code CUTOUT} quads (e.g., Mekanism machines
 * and conduits) to Pass 3a Opaque in O(1) per quad with zero false positives.
 */
final class SpriteOpacityHelper {
    private static final int ALPHA_OPAQUE_THRESHOLD = 250;
    private static final int MAX_TRACKED_DIM = 512;

    static final OpacityInfo UNKNOWN = new OpacityInfo(false, 0, 0, null);
    static final OpacityInfo FULLY_OPAQUE = new OpacityInfo(true, 0, 0, null);

    private SpriteOpacityHelper() {
    }

    static OpacityInfo analyze(TextureAtlasSprite sprite) {
        if (sprite == null) {
            return UNKNOWN;
        }
        SpriteContents contents = sprite.contents();
        if (contents == null) {
            return UNKNOWN;
        }
        int w = contents.width();
        int h = contents.height();
        if (w <= 0 || h <= 0 || w > MAX_TRACKED_DIM || h > MAX_TRACKED_DIM) {
            return UNKNOWN;
        }
        NativeImage orig = ((SpriteContentsAccessor) (Object) contents).europium$getOriginalImage();
        if (orig == null || orig.getWidth() < w || orig.getHeight() < h) {
            return UNKNOWN;
        }
        int frames = Math.max(1, orig.getHeight() / h);
        int stride = w + 1;
        int[] prefix = new int[(h + 1) * stride];
        for (int y = 0; y < h; y++) {
            int rowSum = 0;
            int dstRow = (y + 1) * stride;
            int prevRow = y * stride;
            for (int x = 0; x < w; x++) {
                boolean hasTransparent = false;
                for (int f = 0; f < frames; f++) {
                    int rgba = orig.getPixelRGBA(x, f * h + y);
                    if (((rgba >>> 24) & 0xFF) < ALPHA_OPAQUE_THRESHOLD) {
                        hasTransparent = true;
                        break;
                    }
                }
                if (hasTransparent) {
                    rowSum++;
                }
                prefix[dstRow + x + 1] = prefix[prevRow + x + 1] + rowSum;
            }
        }
        if (prefix[h * stride + w] == 0) {
            return FULLY_OPAQUE;
        }
        return new OpacityInfo(false, w, h, prefix);
    }

    record OpacityInfo(boolean fullyOpaque, int width, int height, int[] transparentPrefixSum) {
    }
}
