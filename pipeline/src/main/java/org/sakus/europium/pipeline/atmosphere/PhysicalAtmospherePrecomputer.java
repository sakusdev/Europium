package org.sakus.europium.pipeline.atmosphere;

import java.util.Objects;

/**
 * Pure Java CPU precomputer for physically based Earth Sky Atmosphere LUTs
 * (Sebastien Hillaire EGSR 2020 / Bruneton &amp; Neyret parameterization).
 *
 * <p>Computes double-precision Transmittance LUT (256x64 RGBA) and Multi-Scattering LUT
 * (32x32 RGBA) for Rayleigh, Mie, and Ozone extinction + isotropic secondary bounce energy
 * once at pipeline initialization, with zero Minecraft or JOML dependencies.
 */
public final class PhysicalAtmospherePrecomputer {
    public static final int TRANSMITTANCE_WIDTH = 256;
    public static final int TRANSMITTANCE_HEIGHT = 64;
    public static final int MULTI_SCATTER_SIZE = 32;

    public static final double R_GROUND_KM = 6360.0;
    public static final double R_TOP_KM = 6460.0;
    public static final double ATMO_THICKNESS_KM = R_TOP_KM - R_GROUND_KM;
    private static final double H_HORIZON_KM = Math.sqrt(R_TOP_KM * R_TOP_KM - R_GROUND_KM * R_GROUND_KM);

    public static final double H_RAYLEIGH_KM = 8.0;
    public static final double H_MIE_KM = 1.2;

    public static final double BETA_R_R = 5.802e-3;
    public static final double BETA_R_G = 13.558e-3;
    public static final double BETA_R_B = 33.100e-3;

    public static final double BETA_M_SCAT = 3.996e-3;
    public static final double BETA_M_EXT = 4.440e-3;

    public static final double BETA_O_R = 0.650e-3;
    public static final double BETA_O_G = 1.881e-3;
    public static final double BETA_O_B = 0.085e-3;

    private static final int TRANSMITTANCE_STEPS = 40;
    private static final int MULTI_SCATTER_DIRS = 64;
    private static final int MULTI_SCATTER_STEPS = 20;
    private static final double GOLDEN_ANGLE = Math.PI * (3.0 - Math.sqrt(5.0));

    private PhysicalAtmospherePrecomputer() {
    }

    /**
     * Computes the 256x64 RGBA32F transmittance LUT from sea level to atmosphere top.
     */
    public static float[] computeTransmittanceLutRgba32f() {
        float[] lut = new float[TRANSMITTANCE_WIDTH * TRANSMITTANCE_HEIGHT * 4];
        for (int y = 0; y < TRANSMITTANCE_HEIGHT; y++) {
            double xR = texelCenterToUnitRange(y, TRANSMITTANCE_HEIGHT);
            double rho = H_HORIZON_KM * xR;
            double r = Math.sqrt(rho * rho + R_GROUND_KM * R_GROUND_KM);
            double dMin = R_TOP_KM - r;
            double dMax = rho + H_HORIZON_KM;

            for (int x = 0; x < TRANSMITTANCE_WIDTH; x++) {
                double xMu = texelCenterToUnitRange(x, TRANSMITTANCE_WIDTH);
                double d = dMin + xMu * (dMax - dMin);
                double mu;
                if (d <= 1e-9) {
                    mu = 1.0;
                } else {
                    mu = clamp((H_HORIZON_KM * H_HORIZON_KM - rho * rho - d * d) / (2.0 * r * d), -1.0, 1.0);
                }

                double odR = 0.0;
                double odM = 0.0;
                double odO = 0.0;
                double dt = d / TRANSMITTANCE_STEPS;
                for (int s = 0; s < TRANSMITTANCE_STEPS; s++) {
                    double t = (s + 0.5) * dt;
                    double rSample = Math.sqrt(Math.max(r * r + t * t + 2.0 * r * mu * t, R_GROUND_KM * R_GROUND_KM));
                    double alt = Math.max(0.0, rSample - R_GROUND_KM);
                    odR += Math.exp(-alt / H_RAYLEIGH_KM) * dt;
                    odM += Math.exp(-alt / H_MIE_KM) * dt;
                    odO += Math.max(0.0, 1.0 - Math.abs(alt - 25.0) / 15.0) * dt;
                }

                double tauR = BETA_R_R * odR + BETA_M_EXT * odM + BETA_O_R * odO;
                double tauG = BETA_R_G * odR + BETA_M_EXT * odM + BETA_O_G * odO;
                double tauB = BETA_R_B * odR + BETA_M_EXT * odM + BETA_O_B * odO;

                int idx = (y * TRANSMITTANCE_WIDTH + x) * 4;
                lut[idx] = (float) Math.exp(-tauR);
                lut[idx + 1] = (float) Math.exp(-tauG);
                lut[idx + 2] = (float) Math.exp(-tauB);
                lut[idx + 3] = 1.0f;
            }
        }
        return lut;
    }

    /**
     * Computes the 32x32 RGBA32F isotropic multi-scattering transfer function LUT
     * using Fibonacci-sphere quadrature and double-precision energy conservation.
     */
    public static float[] computeMultiScatterLutRgba32f(float[] transmittanceLut) {
        Objects.requireNonNull(transmittanceLut, "transmittanceLut");
        if (transmittanceLut.length < TRANSMITTANCE_WIDTH * TRANSMITTANCE_HEIGHT * 4) {
            throw new IllegalArgumentException("transmittanceLut has insufficient length");
        }

        float[] lut = new float[MULTI_SCATTER_SIZE * MULTI_SCATTER_SIZE * 4];
        double dOmega = (4.0 * Math.PI) / MULTI_SCATTER_DIRS;
        double isotropicPhase = 1.0 / (4.0 * Math.PI);
        float[] transSample = new float[3];

        for (int y = 0; y < MULTI_SCATTER_SIZE; y++) {
            double xR = texelCenterToUnitRange(y, MULTI_SCATTER_SIZE);
            double altKm = clamp(xR, 0.0, 1.0) * (ATMO_THICKNESS_KM - 0.02) + 0.01;
            double r = R_GROUND_KM + altKm;

            for (int x = 0; x < MULTI_SCATTER_SIZE; x++) {
                double xMuS = texelCenterToUnitRange(x, MULTI_SCATTER_SIZE);
                double muSun = clamp(2.0 * xMuS - 1.0, -1.0, 1.0);
                double sinSun = Math.sqrt(Math.max(0.0, 1.0 - muSun * muSun));

                double l2R = 0.0, l2G = 0.0, l2B = 0.0;
                double fR = 0.0, fG = 0.0, fB = 0.0;

                for (int dIdx = 0; dIdx < MULTI_SCATTER_DIRS; dIdx++) {
                    double wy = 1.0 - 2.0 * (dIdx + 0.5) / MULTI_SCATTER_DIRS;
                    double rad = Math.sqrt(Math.max(0.0, 1.0 - wy * wy));
                    double phi = GOLDEN_ANGLE * dIdx;
                    double wx = rad * Math.cos(phi);
                    double wz = rad * Math.sin(phi);

                    double groundDist = rayIntersectSphereNearestPositive(r, wy, R_GROUND_KM);
                    double topDist = rayIntersectSphereNearestPositive(r, wy, R_TOP_KM);
                    boolean hitGround = groundDist > 0.0;
                    double maxDist = hitGround ? Math.min(groundDist, topDist) : topDist;
                    if (maxDist <= 1e-6) {
                        continue;
                    }

                    double dt = maxDist / MULTI_SCATTER_STEPS;
                    double throughputR = 1.0, throughputG = 1.0, throughputB = 1.0;
                    double stepL2R = 0.0, stepL2G = 0.0, stepL2B = 0.0;
                    double stepFR = 0.0, stepFG = 0.0, stepFB = 0.0;

                    for (int s = 0; s < MULTI_SCATTER_STEPS; s++) {
                        double t = (s + 0.5) * dt;
                        double px = wx * t;
                        double py = r + wy * t;
                        double pz = wz * t;
                        double rS = Math.sqrt(px * px + py * py + pz * pz);
                        double altS = Math.max(0.0, rS - R_GROUND_KM);

                        double rhoR = Math.exp(-altS / H_RAYLEIGH_KM);
                        double rhoM = Math.exp(-altS / H_MIE_KM);
                        double rhoO = Math.max(0.0, 1.0 - Math.abs(altS - 25.0) / 15.0);

                        double scatR = BETA_R_R * rhoR + BETA_M_SCAT * rhoM;
                        double scatG = BETA_R_G * rhoR + BETA_M_SCAT * rhoM;
                        double scatB = BETA_R_B * rhoR + BETA_M_SCAT * rhoM;

                        double extR = BETA_R_R * rhoR + BETA_M_EXT * rhoM + BETA_O_R * rhoO;
                        double extG = BETA_R_G * rhoR + BETA_M_EXT * rhoM + BETA_O_G * rhoO;
                        double extB = BETA_R_B * rhoR + BETA_M_EXT * rhoM + BETA_O_B * rhoO;

                        double muSampleSun = clamp((px * sinSun + py * muSun) / rS, -1.0, 1.0);
                        boolean sunBlocked = rayHitsPlanet(rS, muSampleSun);
                        if (!sunBlocked) {
                            sampleTransmittanceCpu(transmittanceLut, rS - R_GROUND_KM, muSampleSun, transSample);
                        } else {
                            transSample[0] = 0.0f;
                            transSample[1] = 0.0f;
                            transSample[2] = 0.0f;
                        }

                        double trStepR = Math.exp(-extR * dt);
                        double trStepG = Math.exp(-extG * dt);
                        double trStepB = Math.exp(-extB * dt);

                        double factorR = extR > 1e-12 ? (1.0 - trStepR) / extR : dt;
                        double factorG = extG > 1e-12 ? (1.0 - trStepG) / extG : dt;
                        double factorB = extB > 1e-12 ? (1.0 - trStepB) / extB : dt;

                        stepFR += throughputR * scatR * factorR;
                        stepFG += throughputG * scatG * factorG;
                        stepFB += throughputB * scatB * factorB;

                        stepL2R += throughputR * scatR * transSample[0] * isotropicPhase * factorR;
                        stepL2G += throughputG * scatG * transSample[1] * isotropicPhase * factorG;
                        stepL2B += throughputB * scatB * transSample[2] * isotropicPhase * factorB;

                        throughputR *= trStepR;
                        throughputG *= trStepG;
                        throughputB *= trStepB;
                    }

                    if (hitGround) {
                        double gx = wx * maxDist;
                        double gy = r + wy * maxDist;
                        double gz = wz * maxDist;
                        double gLen = Math.sqrt(gx * gx + gy * gy + gz * gz);
                        double gMuSun = clamp((gx * sinSun + gy * muSun) / gLen, -1.0, 1.0);
                        if (gMuSun > 0.0) {
                            sampleTransmittanceCpu(transmittanceLut, 0.0, gMuSun, transSample);
                            double groundTerm = 0.30 * gMuSun / Math.PI;
                            stepL2R += throughputR * transSample[0] * groundTerm;
                            stepL2G += throughputG * transSample[1] * groundTerm;
                            stepL2B += throughputB * transSample[2] * groundTerm;
                        }
                    }

                    l2R += stepL2R * dOmega;
                    l2G += stepL2G * dOmega;
                    l2B += stepL2B * dOmega;
                    fR += stepFR * dOmega * isotropicPhase;
                    fG += stepFG * dOmega * isotropicPhase;
                    fB += stepFB * dOmega * isotropicPhase;
                }

                int idx = (y * MULTI_SCATTER_SIZE + x) * 4;
                lut[idx] = (float) (l2R / Math.max(1.0 - fR, 0.05));
                lut[idx + 1] = (float) (l2G / Math.max(1.0 - fG, 0.05));
                lut[idx + 2] = (float) (l2B / Math.max(1.0 - fB, 0.05));
                lut[idx + 3] = 1.0f;
            }
        }
        return lut;
    }

    /**
     * Bilinearly samples the precomputed transmittance LUT on CPU for secondary LUT generation and tests.
     */
    public static void sampleTransmittanceCpu(
        float[] transmittanceLut,
        double altitudeKm,
        double cosZenith,
        float[] outRgb
    ) {
        double r = clamp(R_GROUND_KM + altitudeKm, R_GROUND_KM, R_TOP_KM);
        double mu = clamp(cosZenith, -1.0, 1.0);
        double rho = Math.sqrt(Math.max(0.0, r * r - R_GROUND_KM * R_GROUND_KM));
        double xR = clamp(rho / H_HORIZON_KM, 0.0, 1.0);

        double d = Math.max(0.0, -r * mu + Math.sqrt(Math.max(0.0, r * r * (mu * mu - 1.0) + R_TOP_KM * R_TOP_KM)));
        double dMin = R_TOP_KM - r;
        double dMax = rho + H_HORIZON_KM;
        double xMu = clamp((d - dMin) / Math.max(dMax - dMin, 1e-6), 0.0, 1.0);

        double u = unitRangeToTexelCoord(xMu, TRANSMITTANCE_WIDTH);
        double v = unitRangeToTexelCoord(xR, TRANSMITTANCE_HEIGHT);

        int x0 = clampInt((int) Math.floor(u), 0, TRANSMITTANCE_WIDTH - 1);
        int x1 = clampInt(x0 + 1, 0, TRANSMITTANCE_WIDTH - 1);
        int y0 = clampInt((int) Math.floor(v), 0, TRANSMITTANCE_HEIGHT - 1);
        int y1 = clampInt(y0 + 1, 0, TRANSMITTANCE_HEIGHT - 1);
        double fx = u - Math.floor(u);
        double fy = v - Math.floor(v);

        int i00 = (y0 * TRANSMITTANCE_WIDTH + x0) * 4;
        int i10 = (y0 * TRANSMITTANCE_WIDTH + x1) * 4;
        int i01 = (y1 * TRANSMITTANCE_WIDTH + x0) * 4;
        int i11 = (y1 * TRANSMITTANCE_WIDTH + x1) * 4;

        for (int c = 0; c < 3; c++) {
            double top = transmittanceLut[i00 + c] * (1.0 - fx) + transmittanceLut[i10 + c] * fx;
            double bot = transmittanceLut[i01 + c] * (1.0 - fx) + transmittanceLut[i11 + c] * fx;
            outRgb[c] = (float) (top * (1.0 - fy) + bot * fy);
        }
    }

    private static double texelCenterToUnitRange(int index, int size) {
        return clamp((double) index / Math.max(size - 1, 1), 0.0, 1.0);
    }

    private static double unitRangeToTexelCoord(double unit, int size) {
        return clamp(unit, 0.0, 1.0) * (size - 1);
    }

    private static boolean rayHitsPlanet(double r, double mu) {
        if (mu >= 0.0) {
            return false;
        }
        return r * r * (mu * mu - 1.0) + R_GROUND_KM * R_GROUND_KM >= 0.0;
    }

    private static double rayIntersectSphereNearestPositive(double r, double mu, double radius) {
        double disc = r * r * (mu * mu - 1.0) + radius * radius;
        if (disc < 0.0) {
            return -1.0;
        }
        double sqrtDisc = Math.sqrt(disc);
        double t0 = -r * mu - sqrtDisc;
        double t1 = -r * mu + sqrtDisc;
        if (t0 > 1e-6) {
            return t0;
        }
        return t1 > 1e-6 ? t1 : -1.0;
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
