package org.sakus.europium.bridge.compat;

import org.sakus.europium.bridge.EuropiumBootstrap;
import org.sakus.europium.coregl.RendererFallbackState;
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
        EuropiumBootstrap.init("distanthorizons"::equals);
        assertTrue(EuropiumBootstrap.isInitialized());
        assertFalse(EuropiumBootstrap.getDistantHorizonsCompat().shouldEnableVoxelClipmaps());

        EuropiumBootstrap.forceFallbackSodium("unit-test");
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, EuropiumBootstrap.getFallbackState());
        assertFalse(EuropiumBootstrap.isActiveGl46());
    }
}
