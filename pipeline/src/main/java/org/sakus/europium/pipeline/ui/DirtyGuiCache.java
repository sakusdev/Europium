package org.sakus.europium.pipeline.ui;

/**
 * Pure-Java Dirty-GUI texture cache state tracker (SPEC §4.6).
 *
 * <p>Avoids re-rendering unchanged HUD/GUI geometry every frame by hashing HUD state
 * (hotbar slot, health/hunger/air, open screen class hash, dimensions, UI scale) and invalidating
 * only on delta or explicit dirty events (damage/chat/cursor move when screen open).
 */
public final class DirtyGuiCache {
    private boolean dirty = true;
    private long lastStateHash;
    private int cachedWidth = -1;
    private int cachedHeight = -1;
    private long hitCount;
    private long redrawCount;

    public boolean needsRedraw(int width, int height, long uiStateHash) {
        if (dirty || width != cachedWidth || height != cachedHeight || uiStateHash != lastStateHash) {
            dirty = false;
            cachedWidth = width;
            cachedHeight = height;
            lastStateHash = uiStateHash;
            redrawCount++;
            return true;
        }
        hitCount++;
        return false;
    }

    public void invalidate() {
        this.dirty = true;
    }

    public long hitCount() {
        return hitCount;
    }

    public long redrawCount() {
        return redrawCount;
    }

    public static long mixStateHash(long a, long b, long c, long d) {
        long h = 0x9E3779B97F4A7C15L;
        h ^= a * 0xBF58476D1CE4E5B9L;
        h = Long.rotateLeft(h, 23);
        h ^= b * 0x94D049BB133111EBL;
        h = Long.rotateLeft(h, 29);
        h ^= c * 0xBF58476D1CE4E5B9L;
        h = Long.rotateLeft(h, 31);
        h ^= d;
        return h ^ (h >>> 32);
    }
}
