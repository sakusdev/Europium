package com.irisoptimize.bridge.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IrisOptimizeConfigTest {
    @Test
    void defaultsAndRoundTripPersistCleanly(@TempDir Path tempDir) {
        Path cfgPath = tempDir.resolve("config/irisoptimize/config.properties");
        IrisOptimizeConfig initial = IrisOptimizeConfig.load(cfgPath);
        assertEquals("default", initial.shaderPack());
        assertTrue(initial.isFusedResolve());
        assertTrue(initial.isHiZCulling());
        assertEquals(16.0f, initial.leafSolidifyDistance(), 1e-4f);
        assertFalse(initial.isStochasticAlpha());
        assertFalse(initial.isProfileLog());
        assertFalse(initial.isSpikeLog());
        assertFalse(initial.isHybridShadows());
        assertFalse(initial.isClusteredLights());
        assertFalse(initial.isTranslucentPass());
        assertFalse(initial.isLayer2Entities());
        assertFalse(initial.isGpuParticles());
        assertFalse(initial.isAtmosphereClouds());
        assertFalse(initial.isTaauDrs());
        assertFalse(initial.isVoxelClipmaps());

        initial.setShaderPack("makeup-ultra-fast");
        initial.setFusedResolve(false);
        initial.setHiZCulling(false);
        initial.setLeafSolidifyDistance(32.0f);
        initial.setStochasticAlpha(true);
        initial.setProfileLog(true);
        initial.setSpikeLog(true);
        initial.setHybridShadows(true);
        initial.setClusteredLights(true);
        initial.setTranslucentPass(true);
        initial.setLayer2Entities(true);
        initial.setGpuParticles(true);
        initial.setAtmosphereClouds(true);
        initial.setTaauDrs(true);
        initial.setVoxelClipmaps(true);
        initial.save();

        assertTrue(Files.isRegularFile(cfgPath));
        IrisOptimizeConfig reloaded = IrisOptimizeConfig.load(cfgPath);
        assertEquals("makeup-ultra-fast", reloaded.shaderPack());
        assertFalse(reloaded.isFusedResolve());
        assertFalse(reloaded.isHiZCulling());
        assertEquals(32.0f, reloaded.leafSolidifyDistance(), 1e-4f);
        assertTrue(reloaded.isStochasticAlpha());
        assertTrue(reloaded.isProfileLog());
        assertTrue(reloaded.isSpikeLog());
        assertTrue(reloaded.isHybridShadows());
        assertTrue(reloaded.isClusteredLights());
        assertTrue(reloaded.isTranslucentPass());
        assertTrue(reloaded.isLayer2Entities());
        assertTrue(reloaded.isGpuParticles());
        assertTrue(reloaded.isAtmosphereClouds());
        assertTrue(reloaded.isTaauDrs());
        assertTrue(reloaded.isVoxelClipmaps());
    }

    @Test
    void explicitOverridesApplyWithoutClobberingNonOverriddenFields(@TempDir Path tempDir) {
        Path cfgPath = tempDir.resolve("config.properties");
        IrisOptimizeConfig cfg = IrisOptimizeConfig.load(cfgPath);
        cfg.setShaderPack("mellow");
        cfg.setLeafSolidifyDistance(24.0f);
        cfg.save();

        IrisOptimizeConfig withOverride = IrisOptimizeConfig.load(cfgPath);
        withOverride.applyExplicitOverrides(
            "vanillaa", null,
            "0", null,
            null, "false",
            null, null,
            "true", null,
            null, null,
            null, null
        );
        assertEquals("vanillaa", withOverride.shaderPack());
        assertFalse(withOverride.isFusedResolve());
        assertFalse(withOverride.isHiZCulling());
        assertEquals(24.0f, withOverride.leafSolidifyDistance(), 1e-4f);
        assertTrue(withOverride.isStochasticAlpha());
        assertEquals("default", IrisOptimizeConfig.normalizePackId("None"));
        assertEquals("default", IrisOptimizeConfig.normalizePackId("  "));
    }
}
