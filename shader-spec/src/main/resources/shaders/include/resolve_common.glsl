#pragma once

// Single-source Visibility Resolve logic shared between Compute Pass 6a/6b (`resolve_mvp.comp`)
// and Fused Direct Fragment Resolve+Composite (`resolve_direct.frag`) (SPEC §4.2, §4.3, C4, C5).
// Strict C4 compliance: NO sampler arrays declared anywhere; separate named samplers + switch(bucketID) literals.

layout(binding = 0) uniform sampler2D u_BlockAtlas;
layout(binding = 1) uniform usampler2D u_VBuffer;
layout(binding = 2) uniform sampler2D u_DepthBuffer;
layout(binding = 4) uniform sampler2DArray u_BiomeMap;

#ifdef SINGLE_BUCKET_ID
layout(binding = 5) uniform sampler2DArray u_SingleBucket;
#else
layout(binding = 5) uniform sampler2DArray u_Bucket0;
layout(binding = 6) uniform sampler2DArray u_Bucket1;
layout(binding = 7) uniform sampler2DArray u_Bucket2;
layout(binding = 8) uniform sampler2DArray u_Bucket3;
layout(binding = 9) uniform sampler2DArray u_Bucket4;
#endif
layout(binding = 10) uniform usampler3D u_SectionGrid;
layout(binding = 11) uniform sampler2D u_ShadowAoTex;
#ifdef EUROPIUM_LUMEN
layout(binding = 12) uniform sampler2D u_LumenGiTex;
layout(binding = 13) uniform sampler2D u_SkyLutTex;
layout(binding = 14) uniform sampler2D u_AtmosTransmittanceLut;
#include "include/atmosphere_common.glsl"
#endif

layout(std430, binding = 0) readonly buffer SectionTableBuffer {
    SectionInfo b_Sections[];
};

layout(std430, binding = 1) readonly buffer VisibleClusterBuffer {
    uint b_VisibleClusterMeta[];
};

layout(std430, binding = 2) readonly buffer ClusterMetaBuffer {
    ClusterMeta b_Clusters[];
};

layout(std430, binding = 3) readonly buffer AxisQuadBuffer {
    PackedAxisQuad b_AxisQuads[];
};

layout(std430, binding = 4) readonly buffer SubVoxelQuadBuffer {
    SubVoxelQuad b_SubVoxelQuads[];
};

layout(std430, binding = 5) readonly buffer MaterialTableBuffer {
    MaterialEntry b_Materials[];
};

#ifdef USE_TILE_LIST
layout(std430, binding = 6) readonly buffer TileListBuffer {
    uint b_TileIds[];
};
#endif

layout(std430, binding = 7) readonly buffer SparseLightPoolBuffer {
    uint b_LightPages[];
};

// .xy = ring origin XZ, .z = gridBlocksXZ (<= 0 disables Biome2D lookup), .w = > 0.5 enables u_ShadowAoTex modulation
layout(location = 0) uniform vec4 u_BiomeRingParams;
#ifdef USE_TILE_LIST
layout(location = 1) uniform uint u_TileListOffset;
#endif
// .xyz = SectionGrid wrap mask (size - 1), .w != 0 enables SparseLightPool sampling
layout(location = 2) uniform ivec4 u_SectionGridMask;

#define IRIS_ENABLE_SPARSE_LIGHT_SAMPLING 1
#include "include/lighting_common.glsl"

#ifdef IRIS_SHADERPACK_SURFACE_SHADE
#include "shaderpack/surface_shade.glsl"

float resolveWetHash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

float resolveWetPuddle(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float a = resolveWetHash12(i);
    float b = resolveWetHash12(i + vec2(1.0, 0.0));
    float c = resolveWetHash12(i + vec2(0.0, 1.0));
    float d = resolveWetHash12(i + vec2(1.0, 1.0));
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}
#endif

void getBucketDimensions(uint bucketID, out vec2 texSize, out int levels) {
#ifdef SINGLE_BUCKET_ID
    uint id = uint(SINGLE_BUCKET_ID);
#else
    uint id = min(bucketID, 4u);
#endif
    texSize = vec2(float(16u << id));
    levels = int(5u + id);
}

vec4 sampleBucketConstant(uint bucketID, vec2 uv, float layer, float lod) {
#ifdef SINGLE_BUCKET_ID
    return textureLod(u_SingleBucket, vec3(uv, layer), lod);
#else
    switch (bucketID) {
        case 0u:
            return textureLod(u_Bucket0, vec3(uv, layer), lod);
        case 1u:
            return textureLod(u_Bucket1, vec3(uv, layer), lod);
        case 2u:
            return textureLod(u_Bucket2, vec3(uv, layer), lod);
        case 3u:
            return textureLod(u_Bucket3, vec3(uv, layer), lod);
        default:
            return textureLod(u_Bucket4, vec3(uv, layer), lod);
    }
#endif
}

vec4 sampleMaterialTexel(
    bool arrayBacked,
    uint bucketID,
    vec2 uv,
    float layer,
    float lod
) {
    if (arrayBacked) {
        return sampleBucketConstant(bucketID, uv, layer, lod);
    }
    return textureLod(u_BlockAtlas, uv, lod);
}

vec4 sampleMaterialWithGuard(
    MaterialEntry mat,
    vec2 tileUv,
    vec3 camRelHit,
    vec3 normal,
    float uvPerWorld,
    bool isCutout,
    bool isPromotedLeaf,
    float effectiveCutoff,
    float layer
) {
    bool arrayBacked = ((mat.pbrFlags & 1u) != 0u) && (mat.bucketID < 5u);
    vec2 texSize;
    int texLevels;
    vec4 uvRect;
    float maxMip;
    float spriteTexels;
    if (arrayBacked) {
        getBucketDimensions(mat.bucketID, texSize, texLevels);
        uvRect = vec4(0.0, 0.0, 1.0, 1.0);
        maxMip = float(texLevels - 1);
        spriteTexels = texSize.x;
    } else {
        texSize = vec2(textureSize(u_BlockAtlas, 0));
        texLevels = textureQueryLevels(u_BlockAtlas);
        uvRect = mat.atlasUvRect;
        maxMip = computeSpriteMaxMip(uvRect, texSize, texLevels);
        spriteTexels = max(abs(uvRect.z) * texSize.x, abs(uvRect.w) * texSize.y);
    }

    float texelsPerMeter = uvPerWorld * spriteTexels;
    bool effectiveIsCutout = isCutout && !isPromotedLeaf;
    float lod = effectiveIsCutout
        ? computeCutoutLod(camRelHit, normal, texelsPerMeter, uvRect, texSize, texLevels)
        : computeAnalyticAtlasLod(camRelHit, normal, texelsPerMeter, maxMip);

    if (isPromotedLeaf) {
        float leafLod = clamp(max(lod, 2.0), 0.0, maxMip);
        vec2 sampleUv = arrayBacked ? clamp(tileUv, 0.0, 1.0) : mapAtlasUvClamped(tileUv, uvRect, texSize, leafLod);
        vec4 texel = sampleMaterialTexel(arrayBacked, mat.bucketID, sampleUv, layer, leafLod);
        if (texel.a < effectiveCutoff) {
            float fallbackMip = min(maxMip, 3.0);
            vec2 centerUv = arrayBacked ? vec2(0.5, 0.5) : mapAtlasUvClamped(vec2(0.5, 0.5), uvRect, texSize, fallbackMip);
            vec4 fallbackTexel = sampleMaterialTexel(arrayBacked, mat.bucketID, centerUv, layer, fallbackMip);
            if (fallbackTexel.a > texel.a) {
                texel = fallbackTexel;
            }
        }
        return texel;
    }

    vec2 sampleUv = arrayBacked ? clamp(tileUv, 0.0, 1.0) : mapAtlasUvClamped(tileUv, uvRect, texSize, lod);
    vec4 texel = sampleMaterialTexel(arrayBacked, mat.bucketID, sampleUv, layer, lod);

    // Cutout white-dot guard (max 5 extra taps at lod 0.0: center first, 4-tap cross only if needed)
    if (effectiveIsCutout && texel.a < effectiveCutoff) {
        vec4 bestTexel = texel;
        vec2 uv0 = arrayBacked ? sampleUv : mapAtlasUvClamped(tileUv, uvRect, texSize, 0.0);
        vec4 center0 = sampleMaterialTexel(arrayBacked, mat.bucketID, uv0, layer, 0.0);
        if (center0.a > bestTexel.a) {
            bestTexel = center0;
        }
        if (bestTexel.a < effectiveCutoff) {
            vec2 safeTex = max(texSize, vec2(1.0));
            vec2 step0 = 1.0 / safeTex;
            vec2 lo0;
            vec2 hi0;
            if (arrayBacked) {
                lo0 = vec2(0.0);
                hi0 = vec2(1.0);
            } else {
                vec2 rectMin = min(uvRect.xy, uvRect.xy + uvRect.zw);
                vec2 rectMax = max(uvRect.xy, uvRect.xy + uvRect.zw);
                vec2 half0 = min(0.5 / safeTex, 0.49 * abs(uvRect.zw));
                lo0 = rectMin + half0;
                hi0 = max(rectMax - half0, lo0);
            }
            vec2 offsets0[4] = vec2[4](
                vec2(step0.x, 0.0),
                vec2(-step0.x, 0.0),
                vec2(0.0, step0.y),
                vec2(0.0, -step0.y)
            );
            for (int k = 0; k < 4; k++) {
                vec4 cand0 = sampleMaterialTexel(arrayBacked, mat.bucketID, clamp(uv0 + offsets0[k], lo0, hi0), layer, 0.0);
                if (cand0.a > bestTexel.a) {
                    bestTexel = cand0;
                }
            }
        }
        texel = bestTexel;
    }
    return texel;
}

vec3 resolveVisiblePixel(ivec2 pixel, ivec2 dims, float depth) {
    uint visWord = texelFetch(u_VBuffer, pixel, 0).r;
    uint visClusterIdx = decodeVBufferClusterIdx(visWord);
    uint localPrimID = decodeVBufferLocalPrimID(visWord);
    uint clusterIdx = b_VisibleClusterMeta[visClusterIdx];
    ClusterMeta meta = b_Clusters[clusterIdx];
    uint layerID = meta.layerAndFlags & 0x7u;
    uint primIdx = meta.primitiveOffset + localPrimID;

    // Reconstruct camera-relative hit position from Reversed-Z depth and invCurrViewProj
    vec2 ndcXY = ((vec2(pixel) + 0.5) / vec2(dims)) * 2.0 - 1.0;
    vec4 relH = u_Frame.invCurrViewProj * vec4(ndcXY, depth, 1.0);
    vec3 camRelHit = relH.xyz / relH.w;

    vec3 normal;
    vec2 tileUv;
    float uvPerWorld;
    uint materialID;
    bool isCutout;
    bool noShade;
    bool emissive;
    uint sectionID;
    SectionInfo sec;
    vec3 localHit;
    vec2 fallbackLight01;
    uint tintType;
    vec2 worldXZ;

    if (layerID == 0u) {
        PackedAxisQuad q = b_AxisQuads[primIdx];
        materialID = q.materialAndUV & 0xFFFFu;
        sectionID = q.sectionAndMeta & 0xFFFFFu;
        sec = b_Sections[sectionID];
        vec3 secOriginRel = vec3(sec.origin - u_Frame.camBlock) - u_Frame.camFrac;
        localHit = camRelHit - secOriginRel;
        worldXZ = vec2(sec.origin.xz) + localHit.xz;

        vec3 origin;
        vec3 axisU;
        vec3 axisV;
        vec2 sizeWH;
        decodeAxisQuadBasis(q, origin, axisU, axisV, normal, sizeWH);
        vec2 localUV = vec2(dot(localHit - origin, axisU), dot(localHit - origin, axisV));

        uint uvOrient = (q.posAndSize >> 25u) & 0x7u;
        tileUv = decodeAxisQuadTileUv(localUV, sizeWH, uvOrient);
        uvPerWorld = 1.0;
        isCutout = ((q.posAndSize >> 24u) & 1u) != 0u;
        tintType = (q.posAndSize >> 29u) & 3u;
        noShade = false;
        emissive = false;
        fallbackLight01 = decodeAxisQuadLight(q.sectionAndMeta, sec.lightEntry);
    } else {
        SubVoxelQuad q = b_SubVoxelQuads[primIdx];
        materialID = decodeSubVoxelMaterialID(q);
        sectionID = decodeSubVoxelSectionID(q);
        sec = b_Sections[sectionID];
        vec3 secOriginRel = vec3(sec.origin - u_Frame.camBlock) - u_Frame.camFrac;
        localHit = camRelHit - secOriginRel;
        worldXZ = vec2(sec.origin.xz) + localHit.xz;

        vec3 p0 = decodeSubVoxelP0(q);
        vec3 e1 = decodeSubVoxelE1(q);
        vec3 e2 = decodeSubVoxelE2(q);
        normal = normalize(cross(e1, e2));

        vec3 d = localHit - p0;
        float a = dot(e1, e1);
        float b = dot(e1, e2);
        float c = dot(e2, e2);
        float det = max(a * c - b * b, 1e-12);
        float de1 = dot(d, e1);
        float de2 = dot(d, e2);
        vec2 st = clamp(vec2((de1 * c - de2 * b) / det, (a * de2 - b * de1) / det), 0.0, 1.0);

        tileUv = clamp(decodeSubVoxelUv(q, st), 0.0, 1.0);
        vec2 uv0 = vec2(float(q.w5 & 0x3FFu), float((q.w5 >> 10u) & 0x3FFu)) / 1023.0;
        vec2 uv1 = vec2(float((q.w5 >> 20u) & 0x3FFu), float(q.w6 & 0x3FFu)) / 1023.0;
        vec2 uv2 = vec2(float((q.w6 >> 10u) & 0x3FFu), float((q.w6 >> 20u) & 0x3FFu)) / 1023.0;
        vec2 duv1 = uv1 - uv0;
        vec2 duv2 = uv2 - uv0;
        float rateSq = max(dot(duv1, duv1) / max(a, 1e-8), dot(duv2, duv2) / max(c, 1e-8));
        uvPerWorld = max(sqrt(rateSq), 1e-4);

        tintType = (q.w5 >> 30u) & 3u;
        uint subFlags = (q.w7 >> 20u) & 0xFFFu;
        isCutout = (subFlags & 1u) != 0u;
        emissive = (subFlags & 4u) != 0u;
        noShade = (subFlags & 8u) != 0u;
        fallbackLight01 = decodeSubVoxelQuadLight(q.w6, q.w7, sec.lightEntry);
    }

    MaterialEntry mat = b_Materials[materialID];
    bool isPromotedLeaf = ((meta.layerAndFlags & (1u << 16u)) != 0u) && (decodeVBufferFlag(visWord) == 0u);
    isCutout = isCutout || (mat.alphaCutoff > 0.0);
    bool effectiveIsCutout = isCutout && !isPromotedLeaf;
    float effectiveCutoff = isPromotedLeaf ? max(mat.alphaCutoff, 0.95) : mat.alphaCutoff;

    if (isCutout && dot(normal, -camRelHit) < 0.0) {
        normal = -normal;
    }

    vec2 light01 = emissive
        ? vec2(1.0)
        : sampleSparseVoxelLight(sectionID, sec, localHit, normal, fallbackLight01, layerID == 0u);

    // Zero-transfer .mcmeta animation calculation (SPEC §4.2)
    uint frameCount = mat.frameCount;
    float layer0;
    uint frame0 = 0u;
    float animPos = 0.0;
    if (frameCount <= 1u) {
        layer0 = float(mat.baseLayer);
    } else {
        float frameTime = max(mat.frameTime, 1.0);
        animPos = mod((float(u_Frame.currTick) + u_Frame.partialTick) / frameTime, float(frameCount));
        frame0 = uint(floor(animPos)) % frameCount;
        layer0 = float(mat.baseLayer + frame0);
    }

    vec4 texel = sampleMaterialWithGuard(
        mat, tileUv, camRelHit, normal, uvPerWorld, effectiveIsCutout, isPromotedLeaf, effectiveCutoff, layer0
    );
    if (frameCount > 1u && ((mat.pbrFlags & 1u) != 0u) && ((mat.pbrFlags & 4u) != 0u)) {
        uint frame1 = (frame0 + 1u) % frameCount;
        float layer1 = float(mat.baseLayer + frame1);
        vec4 texel1 = sampleMaterialWithGuard(
            mat, tileUv, camRelHit, normal, uvPerWorld, effectiveIsCutout, isPromotedLeaf, effectiveCutoff, layer1
        );
        texel = mix(texel, texel1, fract(animPos));
    }

    vec3 tint = decodeMaterialTint(mat.tintPacked);
    if (u_BiomeRingParams.z > 0.0 && (tintType == 1u || tintType == 2u)) {
        vec2 biomeUv = (worldXZ - u_BiomeRingParams.xy) / u_BiomeRingParams.z;
        vec3 biomeTint = textureLod(u_BiomeMap, vec3(biomeUv, float(tintType - 1u)), 0.0).rgb;
        tint *= biomeTint;
    }

    // Handheld dynamic lighting (main + offhand from EnvironmentUBO) with flicker & chromatic support
    float timeSec = (float(u_Frame.currTick) + u_Frame.partialTick) * 0.05;
    vec3 dynLight = vec3(0.0);
    float heldBlkLevel = 0.0;
    vec3 heldTintCol = vec3(1.0, 0.72, 0.38);
    float heldTintWeight = 0.0;
    if (u_Env.featureFlags.y > 0.5) {
        vec4 lightsPos[2] = vec4[2](u_Env.heldLightMainPosRange, u_Env.heldLightOffPosRange);
        vec4 lightsCol[2] = vec4[2](u_Env.heldLightMainColorInt, u_Env.heldLightOffColorInt);
        for (int li = 0; li < 2; li++) {
            float rad = lightsPos[li].w;
            float intensity = lightsCol[li].w;
            if (rad > 0.0 && intensity > 0.0) {
                vec3 toLight = lightsPos[li].xyz - camRelHit;
                float d2 = dot(toLight, toLight);
                if (d2 < rad * rad) {
                    float d = sqrt(max(d2, 1e-6));
                    vec3 L = toLight / d;
                    float ndotlWrap = clamp(dot(normal, L) * 0.65 + 0.35, 0.0, 1.0);
                    float falloff = clamp(1.0 - d / rad, 0.0, 1.0);
                    bool isFlame = lightsCol[li].r > lightsCol[li].b * 1.2;
                    float phase = float(li) * 1.9;
                    float flicker = isFlame
                        ? (0.94 + 0.06 * sin(timeSec * 8.3 + phase + sin(timeSec * 13.7 + phase)))
                        : (0.985 + 0.015 * sin(timeSec * 3.1 + phase));
                    float nearBoost = mix(1.0, 0.55, clamp(d / 3.5, 0.0, 1.0));
                    float shape = mix(ndotlWrap, 1.0, nearBoost * 0.35);
                    float blkContrib = clamp(pow(falloff, 1.20) * min(intensity, 1.35) * shape * flicker, 0.0, 1.0);
                    heldBlkLevel = max(heldBlkLevel, blkContrib);
                    dynLight += lightsCol[li].rgb * (intensity * 1.65 * pow(falloff, 1.50) * shape * flicker);
                    if (blkContrib > heldTintWeight) {
                        heldTintWeight = blkContrib;
                        heldTintCol = lightsCol[li].rgb;
                    }
                }
            }
        }
    }

    vec2 effectiveLight01 = vec2(light01.x, max(light01.y, heldBlkLevel));
    float nightVis = clamp(u_Env.fogAndVision.z, 0.0, 1.0);
    float fluidType = u_Env.eyeAndDimension.z;
    float sunLitWeight = light01.x * smoothstep(0.15, 0.55, clamp(u_Frame.sunDirAndIntensity.w, 0.05, 1.0));

#ifdef EUROPIUM_LUMEN
    vec3 albedoSrgb = texel.rgb * tint;
    vec3 albedoLin = pow(clamp(albedoSrgb, vec3(0.0), vec3(1.0)), vec3(2.2));
    vec3 worldPos = vec3(sec.origin) + localHit;
    float skyBrightness = clamp(u_Frame.sunDirAndIntensity.w, 0.05, 1.0);
    float sunLen = length(u_Frame.sunDirAndIntensity.xyz);
    vec3 sunDir = (sunLen > 1e-4) ? (u_Frame.sunDirAndIntensity.xyz / sunLen) : vec3(0.0, 1.0, 0.0);
    vec2 shadowAo = (u_BiomeRingParams.w > 0.5)
        ? texelFetch(u_ShadowAoTex, pixel, 0).rg
        : vec2(1.0, 1.0);
    vec2 uvScreen = (vec2(pixel) + 0.5) / vec2(max(dims, ivec2(1)));
    vec4 lumenGi = textureLod(u_LumenGiTex, uvScreen, 0.0);

    // Subtle zero-VRAM procedural micro-bump gradient from adjacent sprite texels (close-up relief)
    vec2 microGrad = vec2(0.0);
    if (!effectiveIsCutout && !emissive && !noShade && dot(camRelHit, camRelHit) < 1444.0) {
        bool arrBacked = ((mat.pbrFlags & 1u) != 0u) && (mat.bucketID < 5u);
        vec2 tSize = arrBacked ? vec2(float(16u << min(mat.bucketID, 4u))) : vec2(textureSize(u_BlockAtlas, 0));
        vec2 du = vec2(1.0 / 16.0, 0.0);
        vec2 dv = vec2(0.0, 1.0 / 16.0);
        vec2 uvX = arrBacked ? clamp(tileUv + du, 0.0, 1.0) : mapAtlasUvClamped(tileUv + du, mat.atlasUvRect, tSize, 0.0);
        vec2 uvY = arrBacked ? clamp(tileUv + dv, 0.0, 1.0) : mapAtlasUvClamped(tileUv + dv, mat.atlasUvRect, tSize, 0.0);
        float l0 = dot(texel.rgb, vec3(0.299, 0.587, 0.114));
        float lx = dot(sampleMaterialTexel(arrBacked, mat.bucketID, uvX, layer0, 0.0).rgb, vec3(0.299, 0.587, 0.114));
        float ly = dot(sampleMaterialTexel(arrBacked, mat.bucketID, uvY, layer0, 0.0).rgb, vec3(0.299, 0.587, 0.114));
        microGrad = vec2(l0 - lx, l0 - ly);
    }

    vec3 finalRgb = europiumLumenShadeSurface(
        albedoLin,
        normal,
        microGrad,
        camRelHit,
        worldPos,
        effectiveLight01,
        emissive,
        noShade,
        effectiveIsCutout,
        isPromotedLeaf,
        tintType,
        skyBrightness,
        sunDir,
        shadowAo,
        lumenGi,
        dynLight,
        heldTintCol,
        heldTintWeight,
        heldBlkLevel
    );
    if (nightVis > 0.01) {
        finalRgb = max(finalRgb, albedoLin * (0.48 * nightVis));
    }
    if (fluidType > 0.5 && fluidType < 1.5) {
        float uwDist = length(camRelHit);
        float uwFog = 1.0 - exp(-uwDist * 0.032);
        finalRgb = mix(finalRgb, vec3(0.03, 0.14, 0.30) * skyBrightness, clamp(uwFog, 0.0, 0.78));
    } else if (fluidType >= 1.5 && fluidType < 2.5) {
        float lavaFog = 1.0 - exp(-length(camRelHit) * 0.28);
        finalRgb = mix(finalRgb, vec3(0.85, 0.22, 0.04), clamp(lavaFog, 0.0, 0.92));
    }
    return max(finalRgb, vec3(0.0));
#elif defined(IRIS_SHADERPACK_SURFACE_SHADE)
    vec3 albedoSrgb = texel.rgb * tint;
    vec3 albedoLin = pow(clamp(albedoSrgb, vec3(0.0), vec3(1.0)), vec3(2.2));
    vec3 worldPos = vec3(sec.origin) + localHit;
    float skyBrightness = clamp(u_Frame.sunDirAndIntensity.w, 0.05, 1.0);
    float sunLen = length(u_Frame.sunDirAndIntensity.xyz);
    vec3 sunDir = (sunLen > 1e-4) ? (u_Frame.sunDirAndIntensity.xyz / sunLen) : vec3(0.0, 1.0, 0.0);
    vec2 shadowAo = (u_BiomeRingParams.w > 0.5)
        ? texelFetch(u_ShadowAoTex, pixel, 0).rg
        : vec2(1.0, 1.0);
    vec3 finalRgb = irisPackShadeSurface(
        albedoSrgb,
        normal,
        camRelHit,
        worldPos,
        effectiveLight01,
        emissive,
        noShade,
        effectiveIsCutout,
        skyBrightness,
        sunDir
    );
    if (emissive) {
        finalRgb = max(finalRgb, albedoLin * 1.75);
    } else {
        if (u_BiomeRingParams.w > 0.5) {
            float shadowDampen = sunLitWeight * (1.0 - heldBlkLevel * 0.65);
            float castShadow = mix(1.0, mix(0.45, 1.0, shadowAo.r), shadowDampen);
            float contactAo = mix(0.75, 1.0, shadowAo.y);
            finalRgb *= (castShadow * contactAo);
        }

        // Rain wetness & procedural puddles + directional sun specular
        float wetness = clamp(u_Env.cameraDirAndWetness.w, 0.0, 1.0);
        vec3 viewDirSurf = normalize(-camRelHit);
        float wetMask = wetness * smoothstep(0.55, 0.92, light01.x) * smoothstep(0.35, 0.85, normal.y);
        float puddle = wetMask * smoothstep(0.38, 0.72, resolveWetPuddle(worldPos.xz * 0.22));
        if (wetMask > 0.005) {
            finalRgb *= mix(1.0, 0.72, wetMask * 0.45 + puddle * 0.35);
            vec2 ripUv = fract(worldPos.xz * 1.65) - 0.5;
            float ripDist = length(ripUv);
            float ripple = sin(ripDist * 28.0 - timeSec * 14.0) * exp(-ripDist * 4.5);
            vec3 wetN = normalize(normal + vec3(ripple * 0.045, 0.0, ripple * 0.045) * puddle);
            float wetFresnel = pow(clamp(1.0 - max(dot(wetN, viewDirSurf), 0.0), 0.0, 1.0), 4.0);
            vec3 wetSkyRefl = mix(vec3(0.14, 0.18, 0.26), max(u_Env.skyColorAndRain.rgb, vec3(0.22, 0.30, 0.42)), skyBrightness) * skyBrightness;
            finalRgb = mix(finalRgb, wetSkyRefl * 0.95, clamp((0.06 + 0.52 * wetFresnel) * (puddle * 0.85 + wetMask * 0.20), 0.0, 0.65));
        }
        if (sunDir.y > -0.05 && fluidType < 0.5) {
            vec3 halfVec = normalize(sunDir + viewDirSurf);
            float specPower = mix(28.0, 110.0, puddle);
            float specAmt = pow(max(dot(normal, halfVec), 0.0), specPower);
            float specStrength = mix(0.08, 0.55, puddle) * sunLitWeight * (1.0 - clamp(u_Env.skyColorAndRain.w, 0.0, 1.0) * 0.75);
            if (u_BiomeRingParams.w > 0.5) {
                specStrength *= shadowAo.r;
            }
            finalRgb += u_Env.sunColorAndDayTime.rgb * (specAmt * specStrength);
        }
    }
    if (heldTintWeight > 0.05 && heldBlkLevel > light01.y + 0.05) {
        vec3 chromaBias = mix(vec3(1.0), normalize(max(heldTintCol, vec3(0.08))) * 1.25, 0.45);
        finalRgb *= mix(vec3(1.0), chromaBias, clamp((heldBlkLevel - light01.y) * 0.65, 0.0, 0.55));
    }
    finalRgb += albedoLin * dynLight * 0.72;
    if (nightVis > 0.01) {
        finalRgb = max(finalRgb, albedoLin * (0.48 * nightVis));
    }
    if (fluidType > 0.5 && fluidType < 1.5) {
        float uwDist = length(camRelHit);
        float uwFog = 1.0 - exp(-uwDist * 0.032);
        finalRgb = mix(finalRgb, vec3(0.04, 0.16, 0.34) * skyBrightness, clamp(uwFog, 0.0, 0.78));
    } else if (fluidType >= 1.5 && fluidType < 2.5) {
        float lavaFog = 1.0 - exp(-length(camRelHit) * 0.28);
        finalRgb = mix(finalRgb, vec3(0.85, 0.22, 0.04), clamp(lavaFog, 0.0, 0.92));
    }
#ifdef IRIS_SHADERPACK_HDR_OUTPUT
    return max(finalRgb, vec3(0.0));
#else
    return clamp(finalRgb, vec3(0.0), vec3(1.0));
#endif
#else
    fp16 dirShade = (noShade || emissive)
        ? fp16(1.0)
        : (layerID == 0u ? computeVanillaDirectionalShadeUnit(fp16vec3(normal)) : computeVanillaDirectionalShade(fp16vec3(normal)));
    fp16 skyBrightness = fp16(clamp(u_Frame.sunDirAndIntensity.w, 0.05, 1.0));
    fp16vec3 lightColor = emissive
        ? fp16vec3(1.0)
        : computeVanillaLightmapColor(fp16(effectiveLight01.x), fp16(effectiveLight01.y), skyBrightness);
    if (!emissive && u_BiomeRingParams.w > 0.5) {
        vec2 shadowAo = texelFetch(u_ShadowAoTex, pixel, 0).rg;
        float shadowFactor = mix(1.0, mix(0.42, 1.0, shadowAo.r), sunLitWeight * (1.0 - heldBlkLevel * 0.65)) * mix(0.75, 1.0, shadowAo.y);
        dirShade = dirShade * fp16(shadowFactor);
    }

    vec3 baseLit = texel.rgb * tint * vec3(lightColor) * float(dirShade);
    baseLit += texel.rgb * tint * dynLight * 0.55;
    if (nightVis > 0.01) {
        baseLit = max(baseLit, texel.rgb * tint * (0.55 * nightVis));
    }
    return clamp(baseLit, vec3(0.0), vec3(1.0));
#endif
}
