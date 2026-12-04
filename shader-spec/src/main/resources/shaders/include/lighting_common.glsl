#pragma once
#include "include/fp16_types.glsl"

// Single-source lighting helpers shared between Pass 6 (Resolve) and Pass 8 (OIT / Water) (SPEC M2).

fp16vec2 unpackUniformSectionLight(uint lightEntry) {
    float sky = float((lightEntry >> 4u) & 0xFu) / 15.0;
    float block = float(lightEntry & 0xFu) / 15.0;
    return fp16vec2(sky, block);
}

// M5 Phase 1 MVP directional shading
fp16 computeMvpDirectionalShade(fp16vec3 normal, fp16vec3 sunDir, fp16 sunIntensity) {
    fp16 ndotl = max(dot(normal, sunDir), fp16(0.0));
    return (ndotl * fp16(0.6) + fp16(0.4)) * sunIntensity;
}

// Vanilla 6-direction cube face lighting (+Y:1.0, +-Z:0.8, +-X:0.6, -Y:0.5)
fp16 computeVanillaDirectionalShadeUnit(fp16vec3 unitNormal) {
    fp16vec3 n2 = unitNormal * unitNormal;
    fp16 yShade = (unitNormal.y >= fp16(0.0)) ? fp16(1.0) : fp16(0.5);
    return n2.x * fp16(0.6) + n2.z * fp16(0.8) + n2.y * yShade;
}

fp16 computeVanillaDirectionalShade(fp16vec3 normal) {
    vec3 n = normalize(vec3(normal));
    vec3 n2 = n * n;
    float yShade = (n.y >= 0.0) ? 1.0 : 0.5;
    return fp16(n2.x * 0.6 + n2.z * 0.8 + n2.y * yShade);
}

// sRGB-matched Vanilla lightmap curve (sky=15, block=0, skyBrightness=1.0 -> vec3(1.0); never > 1.0 blowout)
fp16vec3 computeVanillaLightmapColor(fp16 skyLight01, fp16 blockLight01, fp16 skyBrightness) {
    float s = clamp(float(skyLight01), 0.0, 1.0);
    float b = clamp(float(blockLight01), 0.0, 1.0);
    float sb = clamp(float(skyBrightness), 0.05, 1.0);

    float sLin = (s / (4.0 - 3.0 * s)) * sb;
    float bLin = b / (4.0 - 3.0 * b);

    vec3 skyTint = mix(vec3(0.75, 0.85, 1.0), vec3(1.0), smoothstep(0.2, 0.9, sb));
    vec3 skyCol = vec3(sLin) * skyTint;
    vec3 blockCol = vec3(bLin) * vec3(1.0, 0.86, 0.64);
    vec3 combinedLin = clamp(max(max(skyCol, blockCol), vec3(0.002)), vec3(0.0), vec3(1.0));
    vec3 srgbLight = pow(combinedLin, vec3(1.0 / 2.2));
    return fp16vec3(clamp(srgbLight, vec3(0.0), vec3(1.0)));
}

fp16vec3 shadeDiffuseSurface(
    fp16vec3 albedo,
    fp16vec3 normal,
    fp16vec3 sunDir,
    fp16 sunIntensity,
    fp16 skyLight,
    fp16 blockLight
) {
    fp16 direct = computeMvpDirectionalShade(normal, sunDir, sunIntensity);
    fp16 ambient = max(skyLight * fp16(0.85), blockLight) * fp16(0.35) + fp16(0.10);
    return albedo * (direct + ambient);
}

fp16vec3 applySimpleFog(fp16vec3 color, float viewDist, fp16vec3 fogColor, float fogDensity) {
    float factor = clamp(1.0 - exp(-viewDist * fogDensity), 0.0, 1.0);
    return mix(color, fogColor, fp16(factor));
}

// 16-bit Octahedral Normal encode/decode (SPEC §4.1)
vec2 encodeOctNormal(vec3 n) {
    float sum = abs(n.x) + abs(n.y) + abs(n.z);
    vec2 p = (sum > 1e-6) ? (n.xy / sum) : vec2(0.0);
    if (n.z < 0.0) {
        vec2 signNotZero = vec2(p.x >= 0.0 ? 1.0 : -1.0, p.y >= 0.0 ? 1.0 : -1.0);
        p = (1.0 - abs(p.yx)) * signNotZero;
    }
    return p;
}

vec3 decodeOctNormal(vec2 e) {
    vec3 v = vec3(e.xy, 1.0 - abs(e.x) - abs(e.y));
    if (v.z < 0.0) {
        vec2 signNotZero = vec2(v.x >= 0.0 ? 1.0 : -1.0, v.y >= 0.0 ? 1.0 : -1.0);
        v.xy = (1.0 - abs(v.yx)) * signNotZero;
    }
    return normalize(v);
}

#ifdef IRIS_ENABLE_SPARSE_LIGHT_SAMPLING

vec2 fetchPageLightVoxel(uint pageBase, ivec3 lv) {
    uint voxelIdx = uint((lv.y << 8) | (lv.z << 4) | lv.x);
    uint packedWord = b_LightPages[pageBase + (voxelIdx >> 2u)];
    uint lightByte = (packedWord >> ((voxelIdx & 3u) * 8u)) & 0xFFu;
    return vec2(
        float((lightByte >> 4u) & 0xFu) / 15.0,
        float(lightByte & 0xFu) / 15.0
    );
}

vec2 fetchSparseVoxelLightTap(
    ivec3 worldVoxel,
    SectionInfo curSec,
    ivec3 curSecCoord,
    uint curSecId,
    vec2 fallbackLight01
) {
    ivec3 nSecCoord = worldVoxel >> 4;
    uint nSecId;
    SectionInfo nSec;
    if (all(equal(nSecCoord, curSecCoord))) {
        nSecId = curSecId;
        nSec = curSec;
    } else {
        ivec3 gridCoord = nSecCoord & u_SectionGridMask.xyz;
        nSecId = texelFetch(u_SectionGrid, gridCoord, 0).r;
        if (nSecId == 0u) {
            return fallbackLight01;
        }
        nSec = b_Sections[nSecId];
        if (!all(equal(nSec.origin, nSecCoord << 4))) {
            return fallbackLight01;
        }
    }

    uint lightEntry = nSec.lightEntry;
    if ((lightEntry & 0x80000000u) == 0u) {
        return vec2(unpackUniformSectionLight(lightEntry));
    }

    uint pageIdx = lightEntry & 0x7FFFFFFFu;
    return fetchPageLightVoxel(pageIdx * 1024u, worldVoxel & 15);
}

// SPEC §4.3: Layer 1a 4-tap planar bilinear + single-section fast paths + Layer 1b 8-tap trilinear
vec2 sampleSparseVoxelLight(
    uint curSecId,
    SectionInfo curSec,
    vec3 localHit,
    vec3 normal,
    vec2 fallbackLight01,
    bool isAxisQuad
) {
    if (u_SectionGridMask.w == 0) {
        return fallbackLight01;
    }
    vec3 safeNormal;
    if (isAxisQuad) {
        safeNormal = normal;
    } else {
        float nLenSq = dot(normal, normal);
        safeNormal = (nLenSq > 1e-10) ? (normal * inversesqrt(nLenSq)) : vec3(0.0, 1.0, 0.0);
    }
    vec3 samplePos = localHit + safeNormal * 0.5;
    vec3 p = samplePos - 0.5;
    ivec3 baseLocal = ivec3(floor(p));
    vec3 f = p - vec3(baseLocal);
    ivec3 curSecCoord = curSec.origin >> 4;

    if (isAxisQuad) {
        vec3 ax = abs(safeNormal);
        ivec3 minLocal = baseLocal;
        ivec3 stepU;
        ivec3 stepV;
        float fu;
        float fv;
        if (ax.x >= ax.y && ax.x >= ax.z) {
            minLocal.x = int(floor(samplePos.x));
            stepU = ivec3(0, 1, 0);
            stepV = ivec3(0, 0, 1);
            fu = f.y;
            fv = f.z;
        } else if (ax.y >= ax.x && ax.y >= ax.z) {
            minLocal.y = int(floor(samplePos.y));
            stepU = ivec3(1, 0, 0);
            stepV = ivec3(0, 0, 1);
            fu = f.x;
            fv = f.z;
        } else {
            minLocal.z = int(floor(samplePos.z));
            stepU = ivec3(1, 0, 0);
            stepV = ivec3(0, 1, 0);
            fu = f.x;
            fv = f.y;
        }
        ivec3 maxLocal = minLocal + stepU + stepV;
        ivec3 minSecCoord = (curSec.origin + minLocal) >> 4;
        ivec3 maxSecCoord = (curSec.origin + maxLocal) >> 4;

        if (all(equal(minSecCoord, maxSecCoord))) {
            SectionInfo targetSec;
            if (all(equal(minSecCoord, curSecCoord))) {
                targetSec = curSec;
            } else {
                ivec3 gridCoord = minSecCoord & u_SectionGridMask.xyz;
                uint targetSecId = texelFetch(u_SectionGrid, gridCoord, 0).r;
                if (targetSecId == 0u) {
                    return fallbackLight01;
                }
                targetSec = b_Sections[targetSecId];
                if (!all(equal(targetSec.origin, minSecCoord << 4))) {
                    return fallbackLight01;
                }
            }
            if ((targetSec.lightEntry & 0x80000000u) == 0u) {
                return vec2(unpackUniformSectionLight(targetSec.lightEntry));
            }
            uint pageBase = (targetSec.lightEntry & 0x7FFFFFFFu) * 1024u;
            ivec3 lv00 = (curSec.origin + minLocal) & 15;
            vec2 c00 = fetchPageLightVoxel(pageBase, lv00);
            vec2 c10 = fetchPageLightVoxel(pageBase, lv00 + stepU);
            vec2 c01 = fetchPageLightVoxel(pageBase, lv00 + stepV);
            vec2 c11 = fetchPageLightVoxel(pageBase, lv00 + stepU + stepV);
            return mix(mix(c00, c10, fu), mix(c01, c11, fu), fv);
        }

        ivec3 baseWorld = curSec.origin + minLocal;
        vec2 c00 = fetchSparseVoxelLightTap(baseWorld, curSec, curSecCoord, curSecId, fallbackLight01);
        vec2 c10 = fetchSparseVoxelLightTap(baseWorld + stepU, curSec, curSecCoord, curSecId, fallbackLight01);
        vec2 c01 = fetchSparseVoxelLightTap(baseWorld + stepV, curSec, curSecCoord, curSecId, fallbackLight01);
        vec2 c11 = fetchSparseVoxelLightTap(baseWorld + stepU + stepV, curSec, curSecCoord, curSecId, fallbackLight01);
        return mix(mix(c00, c10, fu), mix(c01, c11, fu), fv);
    }

    ivec3 minSubSecCoord = (curSec.origin + baseLocal) >> 4;
    ivec3 maxSubSecCoord = (curSec.origin + baseLocal + ivec3(1)) >> 4;
    if (all(equal(minSubSecCoord, maxSubSecCoord))) {
        SectionInfo targetSec;
        if (all(equal(minSubSecCoord, curSecCoord))) {
            targetSec = curSec;
        } else {
            ivec3 gridCoord = minSubSecCoord & u_SectionGridMask.xyz;
            uint targetSecId = texelFetch(u_SectionGrid, gridCoord, 0).r;
            if (targetSecId == 0u) {
                return fallbackLight01;
            }
            targetSec = b_Sections[targetSecId];
            if (!all(equal(targetSec.origin, minSubSecCoord << 4))) {
                return fallbackLight01;
            }
        }
        if ((targetSec.lightEntry & 0x80000000u) == 0u) {
            return vec2(unpackUniformSectionLight(targetSec.lightEntry));
        }
        uint pageBase = (targetSec.lightEntry & 0x7FFFFFFFu) * 1024u;
        ivec3 localBase = (curSec.origin + baseLocal) & 15;
        vec2 c000 = fetchPageLightVoxel(pageBase, localBase + ivec3(0, 0, 0));
        vec2 c100 = fetchPageLightVoxel(pageBase, localBase + ivec3(1, 0, 0));
        vec2 c010 = fetchPageLightVoxel(pageBase, localBase + ivec3(0, 1, 0));
        vec2 c110 = fetchPageLightVoxel(pageBase, localBase + ivec3(1, 1, 0));
        vec2 c001 = fetchPageLightVoxel(pageBase, localBase + ivec3(0, 0, 1));
        vec2 c101 = fetchPageLightVoxel(pageBase, localBase + ivec3(1, 0, 1));
        vec2 c011 = fetchPageLightVoxel(pageBase, localBase + ivec3(0, 1, 1));
        vec2 c111 = fetchPageLightVoxel(pageBase, localBase + ivec3(1, 1, 1));

        vec2 c00 = mix(c000, c100, f.x);
        vec2 c10 = mix(c010, c110, f.x);
        vec2 c01 = mix(c001, c101, f.x);
        vec2 c11 = mix(c011, c111, f.x);
        vec2 c0 = mix(c00, c10, f.y);
        vec2 c1 = mix(c01, c11, f.y);
        return mix(c0, c1, f.z);
    }

    ivec3 baseWorld = curSec.origin + baseLocal;
    vec2 c000 = fetchSparseVoxelLightTap(baseWorld + ivec3(0, 0, 0), curSec, curSecCoord, curSecId, fallbackLight01);
    vec2 c100 = fetchSparseVoxelLightTap(baseWorld + ivec3(1, 0, 0), curSec, curSecCoord, curSecId, fallbackLight01);
    vec2 c010 = fetchSparseVoxelLightTap(baseWorld + ivec3(0, 1, 0), curSec, curSecCoord, curSecId, fallbackLight01);
    vec2 c110 = fetchSparseVoxelLightTap(baseWorld + ivec3(1, 1, 0), curSec, curSecCoord, curSecId, fallbackLight01);
    vec2 c001 = fetchSparseVoxelLightTap(baseWorld + ivec3(0, 0, 1), curSec, curSecCoord, curSecId, fallbackLight01);
    vec2 c101 = fetchSparseVoxelLightTap(baseWorld + ivec3(1, 0, 1), curSec, curSecCoord, curSecId, fallbackLight01);
    vec2 c011 = fetchSparseVoxelLightTap(baseWorld + ivec3(0, 1, 1), curSec, curSecCoord, curSecId, fallbackLight01);
    vec2 c111 = fetchSparseVoxelLightTap(baseWorld + ivec3(1, 1, 1), curSec, curSecCoord, curSecId, fallbackLight01);

    vec2 c00 = mix(c000, c100, f.x);
    vec2 c10 = mix(c010, c110, f.x);
    vec2 c01 = mix(c001, c101, f.x);
    vec2 c11 = mix(c011, c111, f.x);
    vec2 c0 = mix(c00, c10, f.y);
    vec2 c1 = mix(c01, c11, f.y);
    return mix(c0, c1, f.z);
}
#endif
