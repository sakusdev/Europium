package org.sakus.europium.pipeline.atmosphere;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PhysicalAtmospherePrecomputerTest {
    @Test
    void transmittanceLutCapturesRayleighRedShiftAndStaysFinite() {
        float[] trans = PhysicalAtmospherePrecomputer.computeTransmittanceLutRgba32f();
        assertEquals(
            PhysicalAtmospherePrecomputer.TRANSMITTANCE_WIDTH
                * PhysicalAtmospherePrecomputer.TRANSMITTANCE_HEIGHT * 4,
            trans.length
        );
        for (float v : trans) {
            assertTrue(Float.isFinite(v), "Non-finite transmittance value");
            assertTrue(v >= 0.0f && v <= 1.0001f, "Out-of-range transmittance value: " + v);
        }

        float[] zenith = new float[3];
        PhysicalAtmospherePrecomputer.sampleTransmittanceCpu(trans, 0.06, 1.0, zenith);
        assertTrue(zenith[0] > zenith[1] && zenith[1] > zenith[2], "Rayleigh scatters shorter wavelengths more");
        assertTrue(zenith[2] > 0.65f, "Zenith blue transmittance should remain high: " + zenith[2]);

        float[] sunset = new float[3];
        PhysicalAtmospherePrecomputer.sampleTransmittanceCpu(trans, 0.06, 0.03, sunset);
        assertTrue(sunset[0] > sunset[2] * 3.0f, "Horizon sunset must strongly transmit red over blue");
        assertTrue(sunset[0] < zenith[0], "Long slant path attenuates more than zenith");
    }

    @Test
    void multiScatterLutProducesBoundedPositiveSecondaryContribution() {
        float[] trans = PhysicalAtmospherePrecomputer.computeTransmittanceLutRgba32f();
        float[] ms = PhysicalAtmospherePrecomputer.computeMultiScatterLutRgba32f(trans);
        assertEquals(
            PhysicalAtmospherePrecomputer.MULTI_SCATTER_SIZE
                * PhysicalAtmospherePrecomputer.MULTI_SCATTER_SIZE * 4,
            ms.length
        );
        float maxVal = 0.0f;
        for (float v : ms) {
            assertTrue(Float.isFinite(v), "Non-finite multi-scatter value");
            assertTrue(v >= 0.0f, "Negative multi-scatter value: " + v);
            maxVal = Math.max(maxVal, v);
        }
        assertTrue(maxVal > 0.01f && maxVal < 2.0f, "Unexpected multi-scatter peak: " + maxVal);
    }
}
