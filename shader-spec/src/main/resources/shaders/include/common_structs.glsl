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
    uint  _pad0;
    uint  _pad1;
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

// Layer 1a PackedAxisQuad decoding
vec3 axisFaceNormal(uint faceDir) {
    if (faceDir == 0u) return vec3(0.0, -1.0, 0.0);
    if (faceDir == 1u) return vec3(0.0,  1.0, 0.0);
    if (faceDir == 2u) return vec3(0.0,  0.0, -1.0);
    if (faceDir == 3u) return vec3(0.0,  0.0,  1.0);
    if (faceDir == 4u) return vec3(-1.0, 0.0, 0.0);
    return vec3(1.0, 0.0, 0.0);
}

void decodeAxisQuadCorner(
    PackedAxisQuad q,
    uint cornerIdx,
    out vec3 localPos,
    out vec3 normal,
    out vec2 uv
) {
    float x = float(q.posAndSize & 0xFu);
    float y = float((q.posAndSize >> 4u) & 0xFu);
    float z = float((q.posAndSize >> 8u) & 0xFu);
    float w = float(((q.posAndSize >> 12u) & 0xFu) + 1u);
    float h = float(((q.posAndSize >> 16u) & 0xFu) + 1u);
    uint faceDir = (q.posAndSize >> 20u) & 0x7u;

    vec2 c = vec2(float(cornerIdx & 1u), float((cornerIdx >> 1u) & 1u));
    vec3 origin = vec3(x, y, z);

    vec3 tangentU;
    vec3 tangentV;
    if (faceDir <= 1u) {
        if (faceDir == 1u) origin.y += 1.0;
        tangentU = vec3(w, 0.0, 0.0);
        tangentV = vec3(0.0, 0.0, h);
    } else if (faceDir <= 3u) {
        if (faceDir == 3u) origin.z += 1.0;
        tangentU = vec3(w, 0.0, 0.0);
        tangentV = vec3(0.0, h, 0.0);
    } else {
        if (faceDir == 5u) origin.x += 1.0;
        tangentU = vec3(0.0, 0.0, w);
        tangentV = vec3(0.0, h, 0.0);
    }

    localPos = origin + tangentU * c.x + tangentV * c.y;
    normal = axisFaceNormal(faceDir);
    uv = c * vec2(w, h);
}

// M3: Integer tick phase evaluation
float computeKineticPhase(KineticInstance inst) {
    float dt = float(int(u_Frame.currTick) - inst.baseTick) + u_Frame.partialTick;
    return mod(inst.basePhase + inst.angularVel * dt, 6.2831853);
}
