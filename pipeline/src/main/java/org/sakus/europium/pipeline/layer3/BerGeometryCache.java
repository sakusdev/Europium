package org.sakus.europium.pipeline.layer3;

import org.lwjgl.system.MemoryUtil;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * BlockEntityRenderer (BER) cached static promotion manager (SPEC §4.4 / Layer 2-3 Hybrid).
 *
 * <p>Computes 64-bit SWAR stream hashes strictly in regular non-WC host memory (never reading
 * Write-Combining GPU staging buffers), supports immediate event-driven dirtying, 60-frame
 * round-robin periodic re-validation, and configurable whitelist/blacklist sets.
 */
public final class BerGeometryCache {
    public static final int REVALIDATION_PERIOD_FRAMES = 60;

    private final Map<Long, CachedBerEntry> entries = new HashMap<>();
    private final Set<String> whitelist = new HashSet<>();
    private final Set<String> blacklist = new HashSet<>();
    private long[] orderedKeys = new long[64];
    private int orderedCount;
    private int roundRobinCursor;

    public BerGeometryCache() {
        // Safe defaults
        whitelist.add("minecraft:chest");
        whitelist.add("minecraft:trapped_chest");
        whitelist.add("minecraft:ender_chest");
        whitelist.add("minecraft:sign");
        whitelist.add("minecraft:hanging_sign");
        whitelist.add("minecraft:bed");
        whitelist.add("minecraft:bell");
        blacklist.add("minecraft:beacon");
        blacklist.add("minecraft:end_portal");
        blacklist.add("minecraft:end_gateway");
    }

    public boolean isEligibleForPromotion(String blockEntityTypeId) {
        if (blockEntityTypeId == null || blockEntityTypeId.isEmpty() || blacklist.contains(blockEntityTypeId)) {
            return false;
        }
        return whitelist.contains(blockEntityTypeId);
    }

    public void setWhitelisted(String typeId, boolean allow) {
        if (allow) {
            blacklist.remove(typeId);
            whitelist.add(typeId);
        } else {
            whitelist.remove(typeId);
        }
    }

    public void setBlacklisted(String typeId, boolean deny) {
        if (deny) {
            whitelist.remove(typeId);
            blacklist.add(typeId);
        } else {
            blacklist.remove(typeId);
        }
    }

    /**
     * Fast 64-bit SWAR MixHash over regular non-WC CPU scratch memory.
     */
    public static long computeNonWcSwarHash64(long nonWcScratchPtr, int byteLength) {
        if (nonWcScratchPtr == 0L || byteLength <= 0) {
            return 0L;
        }
        long h = 0x9E3779B97F4A7C15L ^ byteLength;
        int fullWords = byteLength >>> 3;
        long ptr = nonWcScratchPtr;
        for (int i = 0; i < fullWords; i++) {
            long word = MemoryUtil.memGetLong(ptr);
            ptr += 8L;
            word ^= word >>> 30;
            word *= 0xBF58476D1CE4E5B9L;
            h = Long.rotateLeft(h ^ word, 27) * 0x94D049BB133111EBL;
        }
        int tail = byteLength & 7;
        long tailWord = 0L;
        for (int i = 0; i < tail; i++) {
            tailWord |= ((long) (MemoryUtil.memGetByte(ptr + i) & 0xFF)) << (i * 8);
        }
        if (tail > 0) {
            h ^= tailWord * 0x9E3779B97F4A7C15L;
        }
        h ^= h >>> 33;
        h *= 0xFF51AFD7ED558CCDL;
        h ^= h >>> 33;
        return h;
    }

    /**
     * Evaluates whether a BER submission can reuse cached Layer 2 geometry or needs Layer 2 rebuild.
     *
     * @return {@code true} if cache hit (skip CPU re-upload), {@code false} if rebuild is required.
     */
    public boolean recordOrCheckCache(long entityKey, long nonWcScratchPtr, int byteLength, long currentFrame) {
        long hash = computeNonWcSwarHash64(nonWcScratchPtr, byteLength);
        CachedBerEntry existing = entries.get(entityKey);
        if (existing == null) {
            CachedBerEntry created = new CachedBerEntry(entityKey, hash, byteLength, currentFrame);
            entries.put(entityKey, created);
            if (orderedCount >= orderedKeys.length) {
                orderedKeys = java.util.Arrays.copyOf(orderedKeys, orderedKeys.length * 2);
            }
            orderedKeys[orderedCount++] = entityKey;
            return false;
        }
        if (existing.dirty || existing.hash != hash || existing.byteLength != byteLength) {
            existing.hash = hash;
            existing.byteLength = byteLength;
            existing.dirty = false;
            existing.lastValidatedFrame = currentFrame;
            return false;
        }
        existing.lastSeenFrame = currentFrame;
        return true;
    }

    /**
     * Immediate event-driven dirtying (BlockEntity chunk update / state change / block event).
     */
    public void invalidateImmediate(long entityKey) {
        CachedBerEntry e = entries.get(entityKey);
        if (e != null) {
            e.dirty = true;
        }
    }

    /**
     * Schedules ceil(N / 60) cached entries per frame for background/next-draw re-validation
     * over the 60-frame round-robin cycle so stale BER animations never stick permanently.
     */
    public int stepRoundRobinRevalidation(long currentFrame) {
        if (orderedCount == 0) {
            return 0;
        }
        int budget = Math.max(1, (orderedCount + REVALIDATION_PERIOD_FRAMES - 1) / REVALIDATION_PERIOD_FRAMES);
        int marked = 0;
        for (int i = 0; i < budget; i++) {
            if (roundRobinCursor >= orderedCount) {
                roundRobinCursor = 0;
            }
            long key = orderedKeys[roundRobinCursor++];
            CachedBerEntry entry = entries.get(key);
            if (entry != null && !entry.dirty && (currentFrame - entry.lastValidatedFrame) >= REVALIDATION_PERIOD_FRAMES) {
                entry.dirty = true;
                marked++;
            }
        }
        return marked;
    }

    public int size() {
        return entries.size();
    }

    public void clear() {
        entries.clear();
        orderedCount = 0;
        roundRobinCursor = 0;
    }

    private static final class CachedBerEntry {
        final long key;
        long hash;
        int byteLength;
        long lastValidatedFrame;
        long lastSeenFrame;
        boolean dirty;

        CachedBerEntry(long key, long hash, int byteLength, long frame) {
            this.key = key;
            this.hash = hash;
            this.byteLength = byteLength;
            this.lastValidatedFrame = frame;
            this.lastSeenFrame = frame;
            this.dirty = false;
        }
    }
}
