package com.irisoptimize.bridge.compat;

import com.irisoptimize.bridge.IrisOptimizeBootstrap;
import com.irisoptimize.coregl.RendererFallbackState;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DistantHorizonsCompatTest {

    @Test
    void disablesVoxelClipmapsWhenDistantHorizonsIsLoaded() {
        DistantHorizonsCompat withDh = new DistantHorizonsCompat(id -> "distanthorizons".equals(id));
        assertTrue(withDh.isDistantHorizonsLoaded());
        assertFalse(withDh.shouldEnableVoxelClipmaps());

        DistantHorizonsCompat withoutDh = new DistantHorizonsCompat(id -> false);
        assertFalse(withoutDh.isDistantHorizonsLoaded());
        assertTrue(withoutDh.shouldEnableVoxelClipmaps());
    }

    @Test
    void bootstrapTracksStateAndCompat() {
        IrisOptimizeBootstrap.init("distanthorizons"::equals);
        assertTrue(IrisOptimizeBootstrap.isInitialized());
        assertFalse(IrisOptimizeBootstrap.getDistantHorizonsCompat().shouldEnableVoxelClipmaps());

        IrisOptimizeBootstrap.forceFallbackSodium("unit-test");
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, IrisOptimizeBootstrap.getFallbackState());
        assertFalse(IrisOptimizeBootstrap.isActiveGl46());
    }
}
