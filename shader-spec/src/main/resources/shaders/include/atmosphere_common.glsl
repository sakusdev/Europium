#pragma once

// Shared physical Earth atmosphere (Sebastien Hillaire EGSR 2020) and analytic volumetric cloud
// shadow helpers synced with CPU PhysicalAtmospherePrecomputer.

const float ATMOS_R_GROUND = 6360.0;
const float ATMOS_R_TOP = 6460.0;
const float ATMOS_H_HORIZON = 1132.254388377; // sqrt(6460^2 - 6360^2)
const float ATMOS_H_RAYLEIGH = 8.0;
const float ATMOS_H_MIE = 1.2;

const vec3 ATMOS_BETA_R = vec3(5.802e-3, 13.558e-3, 33.100e-3);
const float ATMOS_BETA_M_SCAT = 3.996e-3;
const float ATMOS_BETA_M_EXT = 4.440e-3;
const vec3 ATMOS_BETA_O = vec3(0.650e-3, 1.881e-3, 0.085e-3);

float atmosUnitRangeToTexelUv(float x, float texSize) {
    float invN = 1.0 / texSize;
    return 0.5 * invN + clamp(x, 0.0, 1.0) * (1.0 - invN);
}

vec2 atmosTransmittanceUv(float r, float mu) {
    float clampedR = clamp(r, ATMOS_R_GROUND, ATMOS_R_TOP);
    float rho = sqrt(max(0.0, clampedR * clampedR - ATMOS_R_GROUND * ATMOS_R_GROUND));
    float xR = rho / ATMOS_H_HORIZON;

    float d = max(0.0, -clampedR * mu + sqrt(max(0.0, clampedR * clampedR * (mu * mu - 1.0) + ATMOS_R_TOP * ATMOS_R_TOP)));
    float dMin = ATMOS_R_TOP - clampedR;
    float dMax = rho + ATMOS_H_HORIZON;
    float xMu = (d - dMin) / max(dMax - dMin, 1e-6);

    return vec2(
        atmosUnitRangeToTexelUv(xMu, 256.0),
        atmosUnitRangeToTexelUv(xR, 64.0)
    );
}

vec3 sampleAtmosTransmittance(sampler2D transmittanceLut, float r, float mu) {
    return textureLod(transmittanceLut, atmosTransmittanceUv(r, mu), 0.0).rgb;
}

vec3 sampleAtmosMultiScatter(sampler2D multiScatterLut, float r, float muSun) {
    float xR = clamp((r - ATMOS_R_GROUND) / (ATMOS_R_TOP - ATMOS_R_GROUND), 0.0, 1.0);
    float xMuS = clamp(0.5 + 0.5 * muSun, 0.0, 1.0);
    vec2 uv = vec2(
        atmosUnitRangeToTexelUv(xMuS, 32.0),
        atmosUnitRangeToTexelUv(xR, 32.0)
    );
    return textureLod(multiScatterLut, uv, 0.0).rgb;
}

float atmosRayleighPhase(float cosTheta) {
    return (3.0 / (16.0 * 3.14159265)) * (1.0 + cosTheta * cosTheta);
}

float atmosHgPhase(float cosTheta, float g) {
    float g2 = g * g;
    float denom = max(1.0 + g2 - 2.0 * g * cosTheta, 1e-4);
    return (1.0 - g2) / (4.0 * 3.14159265 * pow(denom, 1.5));
}

float atmosDualMiePhase(float cosTheta, float gFwd, float gBack, float blend) {
    return mix(atmosHgPhase(cosTheta, gBack), atmosHgPhase(cosTheta, gFwd), blend);
}

float atmosIntersectSphereNearestPositive(vec3 ro, vec3 rd, float radius) {
    float b = dot(ro, rd);
    float c = dot(ro, ro) - radius * radius;
    float disc = b * b - c;
    if (disc < 0.0) {
        return -1.0;
    }
    float s = sqrt(disc);
    float t0 = -b - s;
    float t1 = -b + s;
    if (t0 > 1e-5) {
        return t0;
    }
    return (t1 > 1e-5) ? t1 : -1.0;
}

vec3 evaluatePhysicalSky(
    sampler2D transmittanceLut,
    sampler2D multiScatterLut,
    vec3 rayDir,
    vec3 sunDir,
    float altitudeKm,
    float mieTurbidity
) {
    float r0 = ATMOS_R_GROUND + max(altitudeKm, 0.02);
    vec3 ro = vec3(0.0, r0, 0.0);

    float groundHit = atmosIntersectSphereNearestPositive(ro, rayDir, ATMOS_R_GROUND);
    float topHit = atmosIntersectSphereNearestPositive(ro, rayDir, ATMOS_R_TOP);
    float maxDist = (groundHit > 0.0) ? min(groundHit, topHit) : topHit;
    if (maxDist <= 1e-4) {
        return vec3(0.0);
    }
    if (groundHit > 0.0) {
        maxDist = min(maxDist, 180.0);
    }

    float cosTheta = dot(rayDir, sunDir);
    float phaseR = atmosRayleighPhase(cosTheta);
    float phaseM = atmosDualMiePhase(cosTheta, 0.78, -0.25, 0.85) * mieTurbidity;
    const vec3 solarIrradiance = vec3(1.08, 1.01, 0.94) * 14.5;

    const int STEPS = 20;
    vec3 lum = vec3(0.0);
    vec3 throughput = vec3(1.0);
    float prevT = 0.0;

    for (int i = 0; i < STEPS; i++) {
        float tNorm0 = float(i) / float(STEPS);
        float tNorm1 = float(i + 1) / float(STEPS);
        // Quadratic distribution places dense samples near horizon/ground
        float t0 = maxDist * tNorm0 * tNorm0;
        float t1 = maxDist * tNorm1 * tNorm1;
        float dt = max(t1 - t0, 1e-4);
        float tMid = 0.5 * (t0 + t1);
        prevT = t1;

        vec3 p = ro + rayDir * tMid;
        float rS = length(p);
        float altS = max(0.0, rS - ATMOS_R_GROUND);
        vec3 upS = p / rS;
        float muSun = dot(upS, sunDir);

        float rhoR = exp(-altS / ATMOS_H_RAYLEIGH);
        float rhoM = exp(-altS / ATMOS_H_MIE) * mieTurbidity;
        float rhoO = max(0.0, 1.0 - abs(altS - 25.0) / 15.0);

        vec3 scatR = ATMOS_BETA_R * rhoR;
        vec3 scatM = vec3(ATMOS_BETA_M_SCAT * rhoM);
        vec3 totalScat = scatR + scatM;
        vec3 extinction = max(ATMOS_BETA_R * rhoR + vec3(ATMOS_BETA_M_EXT * rhoM) + ATMOS_BETA_O * rhoO, vec3(1e-7));

        bool sunBlocked = (muSun < 0.0) && (rS * rS * (muSun * muSun - 1.0) + ATMOS_R_GROUND * ATMOS_R_GROUND >= 0.0);
        vec3 transSun = sunBlocked ? vec3(0.0) : sampleAtmosTransmittance(transmittanceLut, rS, muSun);
        vec3 multiScatter = sampleAtmosMultiScatter(multiScatterLut, rS, muSun);

        vec3 sInt = transSun * (scatR * phaseR + scatM * phaseM) + multiScatter * totalScat;
        vec3 stepTrans = exp(-extinction * dt);
        vec3 integ = sInt * ((vec3(1.0) - stepTrans) / extinction);

        lum += throughput * integ * solarIrradiance;
        throughput *= stepTrans;
    }

    if (groundHit > 0.0 && groundHit <= 180.0) {
        vec3 gp = ro + rayDir * maxDist;
        float gr = length(gp);
        float gMu = dot(gp / gr, sunDir);
        if (gMu > 0.0) {
            vec3 gTrans = sampleAtmosTransmittance(transmittanceLut, ATMOS_R_GROUND + 0.01, gMu);
            lum += throughput * (vec3(0.11, 0.12, 0.13) * gMu * gTrans * solarIrradiance / 3.14159265);
        }
    }

    return max(lum, vec3(0.0));
}

float atmosCloudHash21(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

float atmosCloudNoise2d(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    float a = atmosCloudHash21(i);
    float b = atmosCloudHash21(i + vec2(1.0, 0.0));
    float c = atmosCloudHash21(i + vec2(0.0, 1.0));
    float d = atmosCloudHash21(i + vec2(1.0, 1.0));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

// Synchronized with europium-lumen sky_shade.glsl clouds so terrain & froxel shafts share cloud cover.
float sampleAnalyticCloudDensity2D(vec2 xzWorld, float timeSec, float rain) {
    vec2 wind = vec2(timeSec * 1.45, timeSec * 0.42);
    vec2 p = xzWorld * 0.0028 + wind * 0.0028;
    float base = 0.0;
    float amp = 0.55;
    vec2 q = p;
    for (int i = 0; i < 4; i++) {
        base += amp * atmosCloudNoise2d(q);
        q = q * 2.07 + vec2(11.3, 5.7);
        amp *= 0.48;
    }
    float cov = mix(0.54, 0.34, clamp(rain, 0.0, 1.0));
    return smoothstep(cov, cov + 0.24, base);
}

float sampleAnalyticCloudShadow(vec3 worldPos, vec3 sunDir, float timeSec, float rain) {
    const float CLOUD_BASE_ALT = 228.0;
    if (sunDir.y <= 0.06 || worldPos.y > CLOUD_BASE_ALT + 30.0) {
        return 1.0;
    }
    float t = (CLOUD_BASE_ALT - worldPos.y) / max(sunDir.y, 0.06);
    if (t < 0.0 || t > 2400.0) {
        return 1.0;
    }
    vec3 hitPos = worldPos + sunDir * t;
    float d = sampleAnalyticCloudDensity2D(hitPos.xz, timeSec, rain);
    float fade = smoothstep(0.06, 0.22, sunDir.y);
    return mix(1.0, 1.0 - d * 0.72, fade);
}
