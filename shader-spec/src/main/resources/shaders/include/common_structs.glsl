#pragma once

// Common GLSL 460 Core std140 / std430 definitions synchronized with core-gl Java layouts (SPEC §7.3).

layout(std140, binding = 0) uniform FrameUBO {
    mat4  currViewProj;
    mat4  prevViewProj;
    mat4  invCurrViewProj;
    ivec3 camBlock;
    int   _pad0;
    vec3  camFrac;
    float _pad1;
    vec3  camDeltaToPrev;
    float _pad2;
    vec4  sunDirAndIntensity;
    vec4  jitterAndRes;
    uint  currTick;
    float partialTick;
    float drsScale;
    uint  frameIndex;
} u_Frame;

layout(std140, binding = 2) uniform EnvironmentUBO {
    vec4 skyColorAndRain;
    vec4 fogColorAndThunder;
    vec4 sunColorAndDayTime;
    vec4 moonDirAndPhase;
    vec4 eyeAndDimension;
    vec4 heldLightMainPosRange;
    vec4 heldLightMainColorInt;
    vec4 heldLightOffPosRange;
    vec4 heldLightOffColorInt;
    vec4 cameraDirAndWetness;
    vec4 fogAndVision;
    vec4 featureFlags;
} u_Env;

struct SectionInfo {
    ivec3 origin;
    uint  lightEntry;
};

struct PackedAxisQuad {
    uint posAndSize;
    uint materialAndUV;
    uint sectionAndMeta;
};

struct SubVoxelQuad {
    uint w0;
    uint w1;
    uint w2;
    uint w3;
    uint w4;
    uint w5;
    uint w6;
    uint w7;
};

struct TranslucentQuad {
    uint w0;
    uint w1;
    uint w2;
    uint w3;
    uint w4;
    uint w5;
    uint w6;
    uint w7;
};

struct ClusterMeta {
    uint  layerAndFlags;
    uint  primitiveOffset;
    uint  instanceOrChunk;
    uint  normalConePack;
    float aabbMinX;
    float aabbMinY;
    float aabbMinZ;
    uint  aabbExtentPack;
};

struct PoseTransform {
    vec4 currRow0;
    vec4 currRow1;
    vec4 currRow2;
    vec4 prevRow0;
    vec4 prevRow1;
    vec4 prevRow2;
};

struct KineticInstance {
    vec3  localPos;
    uint  sectionID;
    vec3  rotAxis;
    float angularVel;
    float basePhase;
    int   baseTick;
    float prevAngularVel;
    uint  meshletBase;
    uint  materialID;
    uint  lightPacked;
    uint  flags;
    uint  _pad;
};

struct MaterialEntry {
    uint  bucketID;
    uint  baseLayer;
    uint  frameCount;
    float frameTime;
    uint  pbrFlags;
    float alphaCutoff;
    uint  tintPacked;
    uint  _pad0;
    vec4  atlasUvRect;
};

// C2: 32-bit V-Buffer Word decoding
uint decodeVBufferClusterIdx(uint word) {
    return word >> 8u;
}

uint decodeVBufferLocalPrimID(uint word) {
    return (word >> 1u) & 0x7Fu;
}

uint decodeVBufferFlag(uint word) {
    return word & 1u;
}

// C5: Section-local -> Camera-relative FP32 coordinate conversion
vec3 sectionToCameraRelative(SectionInfo sec, vec3 localPos) {
    return vec3(sec.origin - u_Frame.camBlock) - u_Frame.camFrac + localPos;
}

// C1: SubVoxelQuad decoding helpers
float decodeSubVoxelP0Component(uint raw16) {
    return float(raw16 & 0xFFFFu) / 2048.0 - 8.0;
}

float decodeSubVoxelEdgeComponent(uint raw16) {
    int signedVal = int(raw16 & 0xFFFFu);
    if ((signedVal & 0x8000) != 0) {
        signedVal |= ~0xFFFF;
    }
    return float(signedVal) / 2048.0;
}

vec3 decodeSubVoxelP0(SubVoxelQuad q) {
    return vec3(
        decodeSubVoxelP0Component(q.w0),
        decodeSubVoxelP0Component(q.w0 >> 16u),
        decodeSubVoxelP0Component(q.w1)
    );
}

vec3 decodeSubVoxelE1(SubVoxelQuad q) {
    return vec3(
        decodeSubVoxelEdgeComponent(q.w1 >> 16u),
        decodeSubVoxelEdgeComponent(q.w2),
        decodeSubVoxelEdgeComponent(q.w2 >> 16u)
    );
}

vec3 decodeSubVoxelE2(SubVoxelQuad q) {
    return vec3(
        decodeSubVoxelEdgeComponent(q.w3),
        decodeSubVoxelEdgeComponent(q.w3 >> 16u),
        decodeSubVoxelEdgeComponent(q.w4)
    );
}

vec3 decodeSubVoxelNormal(SubVoxelQuad q) {
    vec3 e1 = decodeSubVoxelE1(q);
    vec3 e2 = decodeSubVoxelE2(q);
    return normalize(cross(e1, e2));
}

uint decodeSubVoxelMaterialID(SubVoxelQuad q) {
    return (q.w4 >> 16u) & 0xFFFFu;
}

uint decodeSubVoxelSectionID(SubVoxelQuad q) {
    return q.w7 & 0xFFFFFu;
}

// C1: Affine parallelogram UV decode (uv3 = uv1 + uv2 - uv0)
vec2 decodeSubVoxelUv(SubVoxelQuad q, vec2 corner) {
    vec2 uv0 = vec2(float(q.w5 & 0x3FFu), float((q.w5 >> 10u) & 0x3FFu)) / 1023.0;
    vec2 uv1 = vec2(float((q.w5 >> 20u) & 0x3FFu), float(q.w6 & 0x3FFu)) / 1023.0;
    vec2 uv2 = vec2(float((q.w6 >> 10u) & 0x3FFu), float((q.w6 >> 20u) & 0x3FFu)) / 1023.0;
    return uv0 + (uv1 - uv0) * corner.x + (uv2 - uv0) * corner.y;
}

vec2 decodeAxisQuadSpriteUv(vec2 localUV, vec4 atlasUvRect) {
    return atlasUvRect.xy + fract(localUV) * atlasUvRect.zw;
}

vec2 applyAxisUvOrient(vec2 tileUv, uint uvOrient) {
    vec2 res = ((uvOrient & 4u) != 0u) ? tileUv.yx : tileUv;
    if ((uvOrient & 1u) != 0u) {
        res.x = 1.0 - res.x;
    }
    if ((uvOrient & 2u) != 0u) {
        res.y = 1.0 - res.y;
    }
    return res;
}

vec2 decodeAxisQuadTileUv(vec2 localUV, vec2 sizeWH, uint uvOrient) {
    vec2 clampedLocal = clamp(localUV, vec2(0.0), max(sizeWH - vec2(1e-5), vec2(0.0)));
    return applyAxisUvOrient(fract(clampedLocal), uvOrient);
}

vec2 mapAtlasUv(vec2 normalizedUV, vec4 atlasUvRect) {
    return atlasUvRect.xy + clamp(normalizedUV, 0.0, 1.0) * atlasUvRect.zw;
}

vec2 mapAtlasUvClamped(vec2 normalizedUV, vec4 atlasUvRect, vec2 atlasSize, float lod) {
    vec2 rectMin = min(atlasUvRect.xy, atlasUvRect.xy + atlasUvRect.zw);
    vec2 rectMax = max(atlasUvRect.xy, atlasUvRect.xy + atlasUvRect.zw);
    vec2 halfTexel = min(0.5 * exp2(max(lod, 0.0)) / max(atlasSize, vec2(1.0)), 0.49 * abs(atlasUvRect.zw));
    vec2 lo = rectMin + halfTexel;
    vec2 hi = max(rectMax - halfTexel, lo);
    vec2 rawUv = atlasUvRect.xy + clamp(normalizedUV, 0.0, 1.0) * atlasUvRect.zw;
    return clamp(rawUv, lo, hi);
}

float computeSpriteMaxMip(vec4 atlasUvRect, vec2 atlasSize, int atlasLevels) {
    vec2 spriteTexels = abs(atlasUvRect.zw) * max(atlasSize, vec2(1.0));
    float minDim = max(min(spriteTexels.x, spriteTexels.y), 1.0);
    float maxSpriteMip = floor(log2(minDim));
    return clamp(maxSpriteMip, 0.0, float(max(atlasLevels - 1, 0)));
}

float computeAnalyticAtlasLod(vec3 camRelHit, vec3 normal, float texelsPerMeter, float maxMipCap) {
    float dist = max(length(camRelHit), 1e-4);
    vec3 viewDir = -camRelHit / dist;
    float lenN = length(normal);
    vec3 n = (lenN > 1e-5) ? (normal / lenN) : vec3(0.0, 1.0, 0.0);
    float ndotv = max(abs(dot(n, viewDir)), 0.2);
    float projScaleY = length(vec3(u_Frame.currViewProj[0][1], u_Frame.currViewProj[1][1], u_Frame.currViewProj[2][1]));
    float resY = max(u_Frame.jitterAndRes.w, 1.0);
    float worldPerPixel = (2.0 * dist) / (resY * max(projScaleY, 1e-4));
    float texelsPerPixel = (worldPerPixel * max(texelsPerMeter, 0.0)) / sqrt(ndotv);
    float lod = log2(max(texelsPerPixel, 1e-4));
    return clamp(lod, 0.0, max(maxMipCap, 0.0));
}

float computeCutoutLod(
    vec3 camRelHit,
    vec3 normal,
    float texelsPerMeter,
    vec4 atlasUvRect,
    vec2 atlasSize,
    int atlasLevels
) {
    float maxMip = min(computeSpriteMaxMip(atlasUvRect, atlasSize, atlasLevels), 3.0);
    float rawLod = computeAnalyticAtlasLod(camRelHit, normal, texelsPerMeter, maxMip + 0.5);
    return clamp(rawLod - 0.5, 0.0, maxMip);
}

vec3 decodeClusterAabbExtent(uint pack) {
    return vec3(
        float(pack & 0x3FFu),
        float((pack >> 10u) & 0x3FFu),
        float((pack >> 20u) & 0x3FFu)
    ) / 32.0;
}

vec2 decodeSectionFallbackLight(uint sectionLightEntry) {
    if ((sectionLightEntry & 0x80000000u) == 0u) {
        return vec2(
            float((sectionLightEntry >> 4u) & 0xFu) / 15.0,
            float(sectionLightEntry & 0xFu) / 15.0
        );
    }
    return vec2(1.0, 0.0);
}

vec2 decodeAxisQuadLight(uint sectionAndMeta, uint sectionLightEntry) {
    uint subFlags = (sectionAndMeta >> 20u) & 0xFFFu;
    if ((subFlags & 0x100u) != 0u) {
        return vec2(
            float((subFlags >> 4u) & 0xFu) / 15.0,
            float(subFlags & 0xFu) / 15.0
        );
    }
    return decodeSectionFallbackLight(sectionLightEntry);
}

vec2 decodeSubVoxelQuadLight(uint w6, uint w7, uint sectionLightEntry) {
    if ((w6 & 0x40000000u) != 0u) {
        uint flags = (w7 >> 20u) & 0xFFFu;
        return vec2(
            float((flags >> 8u) & 0xFu) / 15.0,
            float((flags >> 4u) & 0xFu) / 15.0
        );
    }
    return decodeSectionFallbackLight(sectionLightEntry);
}

vec3 decodeMaterialTint(uint tintPacked) {
    if (tintPacked == 0u || tintPacked == 0xFFFFFFFFu) {
        return vec3(1.0);
    }
    return vec3(
        float((tintPacked >> 16u) & 0xFFu) / 255.0,
        float((tintPacked >> 8u) & 0xFFu) / 255.0,
        float(tintPacked & 0xFFu) / 255.0
    );
}

// Layer 1a PackedAxisQuad decoding
vec3 axisFaceNormal(uint faceDir) {
    if (faceDir == 0u) return vec3(0.0, -1.0, 0.0);
    if (faceDir == 1u) return vec3(0.0,  1.0, 0.0);
    if (faceDir == 2u) return vec3(0.0,  0.0, -1.0);
    if (faceDir == 3u) return vec3(0.0,  0.0,  1.0);
    if (faceDir == 4u) return vec3(-1.0, 0.0, 0.0);
    return vec3(1.0, 0.0, 0.0);
}

void decodeAxisQuadBasis(
    PackedAxisQuad q,
    out vec3 origin,
    out vec3 axisU,
    out vec3 axisV,
    out vec3 normal,
    out vec2 sizeWH
) {
    float x = float(q.posAndSize & 0xFu);
    float y = float((q.posAndSize >> 4u) & 0xFu);
    float z = float((q.posAndSize >> 8u) & 0xFu);
    float w = float(((q.posAndSize >> 12u) & 0xFu) + 1u);
    float h = float(((q.posAndSize >> 16u) & 0xFu) + 1u);
    uint faceDir = (q.posAndSize >> 20u) & 0x7u;

    origin = vec3(x, y, z);
    if (faceDir == 0u) {
        axisU = vec3(1.0, 0.0, 0.0);
        axisV = vec3(0.0, 0.0, 1.0);
    } else if (faceDir == 1u) {
        origin.y += 1.0;
        origin.z += h;
        axisU = vec3(1.0, 0.0, 0.0);
        axisV = vec3(0.0, 0.0, -1.0);
    } else if (faceDir == 2u) {
        origin.x += w;
        axisU = vec3(-1.0, 0.0, 0.0);
        axisV = vec3(0.0, 1.0, 0.0);
    } else if (faceDir == 3u) {
        origin.z += 1.0;
        axisU = vec3(1.0, 0.0, 0.0);
        axisV = vec3(0.0, 1.0, 0.0);
    } else if (faceDir == 4u) {
        axisU = vec3(0.0, 0.0, 1.0);
        axisV = vec3(0.0, 1.0, 0.0);
    } else {
        origin.x += 1.0;
        origin.z += w;
        axisU = vec3(0.0, 0.0, -1.0);
        axisV = vec3(0.0, 1.0, 0.0);
    }

    normal = axisFaceNormal(faceDir);
    sizeWH = vec2(w, h);
}

void decodeAxisQuadCorner(
    PackedAxisQuad q,
    uint cornerIdx,
    out vec3 localPos,
    out vec3 normal,
    out vec2 uv
) {
    vec3 origin;
    vec3 axisU;
    vec3 axisV;
    vec2 sizeWH;
    decodeAxisQuadBasis(q, origin, axisU, axisV, normal, sizeWH);

    vec2 c = vec2(float(cornerIdx & 1u), float((cornerIdx >> 1u) & 1u));
    localPos = origin + axisU * (c.x * sizeWH.x) + axisV * (c.y * sizeWH.y);
    uv = c * sizeWH;
}

// M3: Integer tick phase evaluation
float computeKineticPhase(KineticInstance inst) {
    float dt = float(int(u_Frame.currTick) - inst.baseTick) + u_Frame.partialTick;
    return mod(inst.basePhase + inst.angularVel * dt, 6.2831853);
}

// Layer 1c TranslucentQuad (32B) decoding helpers (SPEC M1)
vec3 decodeTranslucentP0(TranslucentQuad q) {
    return vec3(
        decodeSubVoxelP0Component(q.w0),
        decodeSubVoxelP0Component(q.w0 >> 16u),
        decodeSubVoxelP0Component(q.w1)
    );
}

vec3 decodeTranslucentE1(TranslucentQuad q) {
    return vec3(
        decodeSubVoxelEdgeComponent(q.w1 >> 16u),
        decodeSubVoxelEdgeComponent(q.w2),
        decodeSubVoxelEdgeComponent(q.w2 >> 16u)
    );
}

vec3 decodeTranslucentE2(TranslucentQuad q) {
    return vec3(
        decodeSubVoxelEdgeComponent(q.w3),
        decodeSubVoxelEdgeComponent(q.w3 >> 16u),
        decodeSubVoxelEdgeComponent(q.w4)
    );
}

uint decodeTranslucentMaterialID(TranslucentQuad q) {
    return (q.w4 >> 16u) & 0xFFFFu;
}

uint decodeTranslucentSectionID(TranslucentQuad q) {
    return q.w7 & 0xFFFFFu;
}

uint decodeTranslucentFlags(TranslucentQuad q) {
    return (q.w7 >> 20u) & 0xFFFu;
}

vec2 decodeTranslucentUv(TranslucentQuad q, vec2 corner) {
    float u0 = float((q.w6 >> 8u) & 0x3Fu) / 63.0;
    float v0 = float((q.w6 >> 14u) & 0x3Fu) / 63.0;
    float du = float((q.w6 >> 20u) & 0x3Fu) / 63.0;
    float dv = float((q.w6 >> 26u) & 0x3Fu) / 63.0;
    return vec2(u0 + du * corner.x, v0 + dv * corner.y);
}
