package org.sakus.europium.pipeline.post;

/**
 * Dynamic Resolution Scaling (DRS) + 16-sample Halton (2, 3) sub-pixel TAAU jitter controller
 * (SPEC §4.6 / Phase 5 M5: clamps scale within [0.70, 1.00] using GPU timestamp hysteresis).
 */
public final class DrsController {
    public static final float MIN_SCALE = 0.70f;
    public static final float MAX_SCALE = 1.00f;
    public static final float STEP_SCALE = 0.05f;
    public static final int HALTON_SEQUENCE_LENGTH = 16;

    private float targetFrameMs = 12.0f;
    private float currentScale = MAX_SCALE;
    private boolean enabled = true;
    private int overBudgetStreak;
    private int underBudgetStreak;

    public DrsController() {
    }

    public DrsController(float targetFrameMs) {
        setTargetFrameMs(targetFrameMs);
    }

    public void setTargetFrameMs(float targetFrameMs) {
        if (Float.isFinite(targetFrameMs) && targetFrameMs >= 2.0f) {
            this.targetFrameMs = targetFrameMs;
        }
    }

    public float targetFrameMs() {
        return targetFrameMs;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        if (!enabled) {
            currentScale = MAX_SCALE;
            overBudgetStreak = 0;
            underBudgetStreak = 0;
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public float currentScale() {
        return currentScale;
    }

    public void recordGpuFrameTimeMs(float gpuFrameMs) {
        if (!enabled || !Float.isFinite(gpuFrameMs) || gpuFrameMs <= 0.0f) {
            return;
        }
        if (gpuFrameMs > targetFrameMs * 1.08f) {
            overBudgetStreak++;
            underBudgetStreak = 0;
            if (overBudgetStreak >= 3) {
                currentScale = Math.max(MIN_SCALE, Math.round((currentScale - STEP_SCALE) * 20.0f) / 20.0f);
                overBudgetStreak = 0;
            }
        } else if (gpuFrameMs < targetFrameMs * 0.78f) {
            underBudgetStreak++;
            overBudgetStreak = 0;
            if (underBudgetStreak >= 8) {
                currentScale = Math.min(MAX_SCALE, Math.round((currentScale + STEP_SCALE) * 20.0f) / 20.0f);
                underBudgetStreak = 0;
            }
        } else {
            overBudgetStreak = 0;
            underBudgetStreak = 0;
        }
    }

    public int scaledWidth(int fullWidth) {
        return Math.max(1, Math.round(fullWidth * currentScale));
    }

    public int scaledHeight(int fullHeight) {
        return Math.max(1, Math.round(fullHeight * currentScale));
    }

    public static float haltonJitterX(int frameIndex) {
        return halton((frameIndex & 15) + 1, 2) - 0.5f;
    }

    public static float haltonJitterY(int frameIndex) {
        return halton((frameIndex & 15) + 1, 3) - 0.5f;
    }

    private static float halton(int index, int base) {
        float f = 1.0f;
        float r = 0.0f;
        int i = index;
        while (i > 0) {
            f /= base;
            r += f * (i % base);
            i /= base;
        }
        return r;
    }
}
