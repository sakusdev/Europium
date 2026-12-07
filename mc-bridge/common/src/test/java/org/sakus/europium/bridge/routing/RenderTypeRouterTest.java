package org.sakus.europium.bridge.routing;

import org.sakus.europium.pipeline.translucent.TranslucentPassManager;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RenderTypeRouterTest {
    @Test
    void classifiesTerrainEntitiesTranslucentAdditiveAndHighPolyRoutesCleanly() {
        assertEquals(RenderTypeRouter.RouteBucket.OPAQUE_AXIS_OR_SUBVOXEL,
            RenderTypeRouter.classifyByName("solid", false, false));
        assertEquals(RenderTypeRouter.RouteBucket.CUTOUT_ALPHA_TEST,
            RenderTypeRouter.classifyByName("cutout_mipped", false, false));
        assertEquals(RenderTypeRouter.RouteBucket.TRANSLUCENT_WATER_SSR,
            RenderTypeRouter.classifyByName("translucent", true, false));
        assertEquals(RenderTypeRouter.RouteBucket.TRANSLUCENT_OIT,
            RenderTypeRouter.classifyByName("translucent", false, false));
        assertEquals(RenderTypeRouter.RouteBucket.ADDITIVE_SPECIAL,
            RenderTypeRouter.classifyByName("end_portal", false, false));
        assertEquals(RenderTypeRouter.RouteBucket.LAYER2_BAKED,
            RenderTypeRouter.classifyByName("cutout", false, true));

        assertEquals(TranslucentPassManager.BUCKET_WATER_SSR,
            RenderTypeRouter.toTranslucentPassBucket(RenderTypeRouter.RouteBucket.TRANSLUCENT_WATER_SSR));
        assertEquals(TranslucentPassManager.BUCKET_ADDITIVE_SPECIAL,
            RenderTypeRouter.toTranslucentPassBucket(RenderTypeRouter.RouteBucket.ADDITIVE_SPECIAL));
        assertEquals(TranslucentPassManager.BUCKET_OIT_TRANSLUCENT,
            RenderTypeRouter.toTranslucentPassBucket(RenderTypeRouter.RouteBucket.TRANSLUCENT_OIT));

        assertFalse(HighPolyModelSeparator.shouldPromoteToLayer2(16));
        assertTrue(HighPolyModelSeparator.shouldPromoteToLayer2(32));
    }
}
