package org.sakus.europium.coregl.debug;

import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GL45C;

import java.util.Arrays;

/**
 * Non-blocking triple-buffered {@code glQueryCounter(GL_TIMESTAMP)} pass profiler (SPEC §6 Pass 1 & §9.5).
 *
 * <p>Uses {@code GL_QUERY_RESULT_AVAILABLE} to read completed frames from {@code N - 2} / {@code N - 3}
 * without ever calling {@code glFinish()} or stalling the pipeline, and performs zero heap allocations per frame.
 */
public final class GlTimestampProfiler implements AutoCloseable {
    public static final int DEFAULT_FRAMES_IN_FLIGHT = 3;
    public static final int DEFAULT_MAX_PASSES = 48;

    private final int framesInFlight;
    private final int maxPasses;
    private final int[] queryPools; // [slot * maxPasses * 2 + passIdx * 2 + (0=start, 1=end)]

    private final String[] passNames;
    private final double[] lastPassMs;
    private final long[] lastPassNs;
    private final boolean[] hasPassSample;
    private int registeredPassCount;

    private final int[][] slotPassIds;
    private final int[] slotPassCounts;
    private final boolean[] slotPendingRead;

    private final int[] availableScratch = new int[1];
    private final long[] timestampScratch = new long[1];

    private long frameCounter;
    private int currentSlot;
    private boolean enabled = true;
    private boolean frameActive;
    private boolean closed;

    public GlTimestampProfiler() {
        this(DEFAULT_FRAMES_IN_FLIGHT, DEFAULT_MAX_PASSES);
    }

    public GlTimestampProfiler(int framesInFlight, int maxPasses) {
        if (framesInFlight < 2) {
            throw new IllegalArgumentException("framesInFlight must be >= 2, got " + framesInFlight);
        }
        if (maxPasses <= 0) {
            throw new IllegalArgumentException("maxPasses must be > 0, got " + maxPasses);
        }
        this.framesInFlight = framesInFlight;
        this.maxPasses = maxPasses;
        this.queryPools = new int[framesInFlight * maxPasses * 2];
        GL45C.glCreateQueries(GL33C.GL_TIMESTAMP, this.queryPools);

        this.passNames = new String[maxPasses];
        this.lastPassMs = new double[maxPasses];
        this.lastPassNs = new long[maxPasses];
        this.hasPassSample = new boolean[maxPasses];

        this.slotPassIds = new int[framesInFlight][maxPasses];
        this.slotPassCounts = new int[framesInFlight];
        this.slotPendingRead = new boolean[framesInFlight];
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Begins a profiling frame, non-blockingly polling any ready timestamp queries from prior frames.
     */
    public void beginFrame() {
        ensureOpen();
        if (!enabled) {
            return;
        }
        if (frameActive) {
            throw new IllegalStateException("beginFrame called while previous frame is still active");
        }
        pollAvailableResults();

        currentSlot = (int) (frameCounter % framesInFlight);
        slotPassCounts[currentSlot] = 0;
        slotPendingRead[currentSlot] = false;
        frameActive = true;
    }

    /**
     * Records the start timestamp for {@code passName} and returns its integer handle for {@link #endPass(int)}.
     */
    public int beginPass(String passName) {
        ensureOpen();
        if (!enabled) {
            return -1;
        }
        if (!frameActive) {
            throw new IllegalStateException("beginPass called outside beginFrame/endFrame");
        }
        if (passName == null || passName.isEmpty()) {
            throw new IllegalArgumentException("passName must be non-empty");
        }
        int passId = resolveOrRegisterPassId(passName);
        int localIdx = slotPassCounts[currentSlot];
        if (localIdx >= maxPasses) {
            throw new IllegalStateException("Exceeded maxPasses (" + maxPasses + ") in frame");
        }
        slotPassIds[currentSlot][localIdx] = passId;
        slotPassCounts[currentSlot] = localIdx + 1;

        int startQuery = queryId(currentSlot, localIdx, 0);
        GL33C.glQueryCounter(startQuery, GL33C.GL_TIMESTAMP);
        return localIdx;
    }

    /**
     * Records the end timestamp for the pass handle returned by {@link #beginPass(String)}.
     */
    public void endPass(int localPassHandle) {
        ensureOpen();
        if (localPassHandle < 0 || !enabled) {
            return;
        }
        if (!frameActive) {
            throw new IllegalStateException("endPass called outside beginFrame/endFrame");
        }
        if (localPassHandle >= slotPassCounts[currentSlot]) {
            throw new IllegalArgumentException("Invalid localPassHandle: " + localPassHandle);
        }
        int endQuery = queryId(currentSlot, localPassHandle, 1);
        GL33C.glQueryCounter(endQuery, GL33C.GL_TIMESTAMP);
    }

    public void endFrame() {
        ensureOpen();
        if (!enabled) {
            frameActive = false;
            return;
        }
        if (!frameActive) {
            throw new IllegalStateException("endFrame called without active frame");
        }
        frameActive = false;
        slotPendingRead[currentSlot] = slotPassCounts[currentSlot] > 0;
        frameCounter++;
    }

    /**
     * Non-blockingly polls all pending slots whose {@code GL_QUERY_RESULT_AVAILABLE} is {@code GL_TRUE}.
     *
     * @return number of slots whose completed pass timestamps were harvested.
     */
    public int pollAvailableResults() {
        ensureOpen();
        if (!enabled) {
            return 0;
        }
        int harvestedSlots = 0;
        for (int offset = 1; offset <= framesInFlight; offset++) {
            int slot = (int) ((frameCounter + offset) % framesInFlight);
            if (frameActive && slot == currentSlot) {
                continue;
            }
            if (!slotPendingRead[slot]) {
                continue;
            }
            if (tryHarvestSlot(slot)) {
                slotPendingRead[slot] = false;
                harvestedSlots++;
            }
        }
        return harvestedSlots;
    }

    public double getLastPassTimeMs(String passName) {
        int passId = findPassId(passName);
        return passId >= 0 && hasPassSample[passId] ? lastPassMs[passId] : -1.0;
    }

    public long getLastPassTimeNs(String passName) {
        int passId = findPassId(passName);
        return passId >= 0 && hasPassSample[passId] ? lastPassNs[passId] : -1L;
    }

    public boolean hasPassSample(String passName) {
        int passId = findPassId(passName);
        return passId >= 0 && hasPassSample[passId];
    }

    public int framesInFlight() {
        return framesInFlight;
    }

    public int registeredPassCount() {
        return registeredPassCount;
    }

    private boolean tryHarvestSlot(int slot) {
        int count = slotPassCounts[slot];
        if (count == 0) {
            return true;
        }
        // Checking the final end query guarantees all earlier queries in the slot are also available.
        int lastEndQuery = queryId(slot, count - 1, 1);
        GL15C.glGetQueryObjectiv(lastEndQuery, GL15C.GL_QUERY_RESULT_AVAILABLE, availableScratch);
        if (availableScratch[0] != GL11C.GL_TRUE) {
            return false;
        }

        for (int i = 0; i < count; i++) {
            int startQuery = queryId(slot, i, 0);
            int endQuery = queryId(slot, i, 1);
            GL33C.glGetQueryObjectui64v(startQuery, GL15C.GL_QUERY_RESULT, timestampScratch);
            long startNs = timestampScratch[0];
            GL33C.glGetQueryObjectui64v(endQuery, GL15C.GL_QUERY_RESULT, timestampScratch);
            long endNs = timestampScratch[0];
            long deltaNs = Math.max(0L, endNs - startNs);
            int passId = slotPassIds[slot][i];
            lastPassNs[passId] = deltaNs;
            lastPassMs[passId] = deltaNs / 1_000_000.0;
            hasPassSample[passId] = true;
        }
        return true;
    }

    private int resolveOrRegisterPassId(String passName) {
        int existing = findPassId(passName);
        if (existing >= 0) {
            return existing;
        }
        if (registeredPassCount >= maxPasses) {
            throw new IllegalStateException("Maximum unique profiled passes (" + maxPasses + ") exceeded");
        }
        int id = registeredPassCount++;
        passNames[id] = passName;
        return id;
    }

    private int findPassId(String passName) {
        for (int i = 0; i < registeredPassCount; i++) {
            if (passNames[i].equals(passName)) {
                return i;
            }
        }
        return -1;
    }

    private int queryId(int slot, int localPassIdx, int endFlag) {
        return queryPools[(slot * maxPasses + localPassIdx) * 2 + endFlag];
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("GlTimestampProfiler is already closed");
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            GL15C.glDeleteQueries(queryPools);
            Arrays.fill(queryPools, 0);
        }
    }
}
