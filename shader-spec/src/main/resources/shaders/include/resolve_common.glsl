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

    // Handheld dynamic lighting (main + offhand from EnvironmentUBO)
    vec3 dynLight = vec3(0.0);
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
                    float att = pow(clamp(1.0 - d / rad, 0.0, 1.0), 1.8);
                    float nearBoost = mix(1.0, 0.45, clamp(d / 3.0, 0.0, 1.0));
                    dynLight += lightsCol[li].rgb * (intensity * att * max(ndotlWrap, nearBoost * 0.65));
                }
            }
        }
    }

    float nightVis = clamp(u_Env.fogAndVision.z, 0.0, 1.0);
    float fluidType = u_Env.eyeAndDimension.z;
    float sunLitWeight = light01.x * smoothstep(0.15, 0.55, clamp(u_Frame.sunDirAndIntensity.w, 0.05, 1.0));

#ifdef IRIS_SHADERPACK_SURFACE_SHADE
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
        light01,
        emissive,
        noShade,
        effectiveIsCutout,
        skyBrightness,
        sunDir
    );
    if (!emissive && u_BiomeRingParams.w > 0.5) {
        float castShadow = mix(1.0, mix(0.45, 1.0, shadowAo.r), sunLitWeight);
        float contactAo = mix(0.75, 1.0, shadowAo.y);
        finalRgb *= (castShadow * contactAo);
    }
    finalRgb += albedoLin * dynLight;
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
        : computeVanillaLightmapColor(fp16(light01.x), fp16(light01.y), skyBrightness);
    if (!emissive && u_BiomeRingParams.w > 0.5) {
        vec2 shadowAo = texelFetch(u_ShadowAoTex, pixel, 0).rg;
        float shadowFactor = mix(1.0, mix(0.42, 1.0, shadowAo.r), sunLitWeight) * mix(0.75, 1.0, shadowAo.y);
        dirShade = dirShade * fp16(shadowFactor);
    }

    vec3 baseLit = texel.rgb * tint * vec3(lightColor) * float(dirShade);
    baseLit += texel.rgb * tint * dynLight;
    if (nightVis > 0.01) {
        baseLit = max(baseLit, texel.rgb * tint * (0.55 * nightVis));
    }
    return clamp(baseLit, vec3(0.0), vec3(1.0));
#endif
}
