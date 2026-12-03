#pragma once

// Shared culling, Hi-Z occlusion, Front-to-Back band, and indirect compaction helpers (SPEC §6 + §7.2 + C2).

struct DrawArraysIndirectCommand {
    uint count;
    uint instanceCount;
    uint first;
    uint baseInstance;
};

struct DispatchIndirectCommand {
    uint numGroupsX;
    uint numGroupsY;
    uint numGroupsZ;
    uint _pad0;
};

// IndirectCountBuffer (512 bytes = 128 uints, std430) indices:
const uint CNT_OPAQUE_2A_DRAWS    = 0u;
const uint CNT_CUTOUT_2A_DRAWS    = 1u;
const uint CNT_OPAQUE_2B_DRAWS    = 2u;
const uint CNT_CUTOUT_2B_DRAWS    = 3u;
const uint CNT_TOTAL_VIS_CLUSTERS = 4u;
const uint CNT_PASS2A_VIS         = 5u;
const uint CNT_PASS2B_VIS         = 6u;
const uint CNT_DISOCCLUDED_CANDS  = 7u;
const uint CNT_VISIBLE_OVERFLOW   = 8u;
const uint CNT_CULLED_BACKFACE    = 9u;
const uint CNT_PROMOTED_LEAVES    = 10u;
const uint CNT_TOTAL_LEAVES       = 11u;
const uint CNT_PASS2A_TOTAL_PRIMS = 12u;
const uint CNT_PASS2B_TOTAL_PRIMS = 13u;
const uint CNT_PASS2A_CUTOUT_PRIM = 14u;
const uint CNT_PASS2B_CUTOUT_PRIM = 15u;
const uint CNT_PASS2B_OPAQUE_PRIM = 16u;
const uint CNT_END_HIZ_SKIPPED    = 17u;
const uint CNT_PASS2A_SLOT_BASE   = 20u; // 24 uints: [20..43]
const uint CNT_PASS2B_SLOT_BASE   = 44u; // 24 uints: [44..67]
const uint CNT_SLOT_RANGE_BASE    = 68u; // 48 uints: [68..115] (startPrim, endPrim) x 24
const uint CNT_CUTOUT_1A_2A_DRAWS = 116u;
const uint CNT_CUTOUT_1B_2A_DRAWS = 117u;
const uint CNT_CUTOUT_1A_2B_DRAWS = 118u;
const uint CNT_CUTOUT_1B_2B_DRAWS = 119u;

const uint MAX_VISIBLE_CLUSTER_LIMIT = 16777216u; // 2^24 (SPEC C2)
const uint NUM_INDIRECT_SLOTS = 24u;

bool isAabbInsideReversedZFrustum(vec3 aabbMin, vec3 aabbMax, mat4 viewProj) {
    vec4 row0 = vec4(viewProj[0][0], viewProj[1][0], viewProj[2][0], viewProj[3][0]);
    vec4 row1 = vec4(viewProj[0][1], viewProj[1][1], viewProj[2][1], viewProj[3][1]);
    vec4 row2 = vec4(viewProj[0][2], viewProj[1][2], viewProj[2][2], viewProj[3][2]);
    vec4 row3 = vec4(viewProj[0][3], viewProj[1][3], viewProj[2][3], viewProj[3][3]);

    vec4 planes[6] = vec4[6](
        row3 + row0, // Left:   cw + cx >= 0
        row3 - row0, // Right:  cw - cx >= 0
        row3 + row1, // Bottom: cw + cy >= 0
        row3 - row1, // Top:    cw - cy >= 0
        row2,        // Far:    cz >= 0 (GL_ZERO_TO_ONE Reversed-Z)
        row3 - row2  // Near:   cw - cz >= 0 (GL_ZERO_TO_ONE Reversed-Z)
    );

    for (int i = 0; i < 6; i++) {
        vec4 p = planes[i];
        vec3 pVertex = vec3(
            (p.x >= 0.0) ? aabbMax.x : aabbMin.x,
            (p.y >= 0.0) ? aabbMax.y : aabbMin.y,
            (p.z >= 0.0) ? aabbMax.z : aabbMin.z
        );
        if (dot(p.xyz, pVertex) + p.w < 0.0) {
            return false;
        }
    }
    return true;
}

bool isBackfacingAxisCluster(uint layerAndFlags, vec3 aabbMin, vec3 aabbMax) {
    if ((layerAndFlags & (1u << 15u)) == 0u) {
        return false;
    }
    uint faceDir = (layerAndFlags >> 3u) & 7u;
    return (faceDir == 0u && aabbMax.y <= 0.0)
        || (faceDir == 1u && aabbMin.y >= 0.0)
        || (faceDir == 2u && aabbMax.z <= 0.0)
        || (faceDir == 3u && aabbMin.z >= 0.0)
        || (faceDir == 4u && aabbMax.x <= 0.0)
        || (faceDir == 5u && aabbMin.x >= 0.0);
}

uint computeFrontToBackBand(float dist) {
    float bandF = floor(log2(max(dist, 2.0))) - 1.0;
    return uint(clamp(bandF, 0.0, 7.0));
}

uint computeIndirectSlot(uint layerID, uint isCutout, float dist) {
    uint band = computeFrontToBackBand(dist);
    if (isCutout != 0u) {
        uint cutBand = band >> 1u; // 4 Front-to-Back bands: [0..3]
        return (layerID == 0u) ? (16u + cutBand) : (20u + cutBand);
    }
    return (layerID == 0u) ? band : (8u + band);
}

// Conservative Reversed-Z Hi-Z test: returns true if potentially visible, false if strictly occluded.
bool testAabbAgainstHiZ(
    sampler2D hiZTex,
    mat4 viewProj,
    vec3 aabbMin,
    vec3 aabbMax,
    bool treatOffscreenAsVisible
) {
    vec2 minUV = vec2(1e30);
    vec2 maxUV = vec2(-1e30);
    float maxZ = 0.0;

    for (int i = 0; i < 8; i++) {
        vec3 corner = vec3(
            ((i & 1) != 0) ? aabbMax.x : aabbMin.x,
            ((i & 2) != 0) ? aabbMax.y : aabbMin.y,
            ((i & 4) != 0) ? aabbMax.z : aabbMin.z
        );
        vec4 clip = viewProj * vec4(corner, 1.0);
        // Any corner behind camera or intersecting near plane is conservatively visible.
        if (clip.w <= 1e-5 || clip.z > clip.w) {
            return true;
        }
        vec3 ndc = clip.xyz / clip.w;
        vec2 uv = ndc.xy * 0.5 + 0.5;
        minUV = min(minUV, uv);
        maxUV = max(maxUV, uv);
        maxZ = max(maxZ, ndc.z);
    }

    if (maxUV.x <= 0.0 || minUV.x >= 1.0 || maxUV.y <= 0.0 || minUV.y >= 1.0) {
        return treatOffscreenAsVisible;
    }

    minUV = clamp(minUV, vec2(0.0), vec2(1.0));
    maxUV = clamp(maxUV, vec2(0.0), vec2(1.0));

    vec2 hiZSize = vec2(textureSize(hiZTex, 0));
    float spanTexels = max((maxUV.x - minUV.x) * hiZSize.x, (maxUV.y - minUV.y) * hiZSize.y);
    int maxMip = max(textureQueryLevels(hiZTex) - 1, 0);
    int mip = clamp(int(ceil(log2(max(spanTexels, 1.0)))), 0, maxMip);

    vec2 mipSize = vec2(textureSize(hiZTex, mip));
    ivec2 tc00 = ivec2(clamp(floor(minUV * mipSize), vec2(0.0), mipSize - 1.0));
    ivec2 tc11 = ivec2(clamp(floor(maxUV * mipSize), vec2(0.0), mipSize - 1.0));

    float d00 = texelFetch(hiZTex, tc00, mip).r;
    float d10 = texelFetch(hiZTex, ivec2(tc11.x, tc00.y), mip).r;
    float d01 = texelFetch(hiZTex, ivec2(tc00.x, tc11.y), mip).r;
    float d11 = texelFetch(hiZTex, tc11, mip).r;
    float minHiZ = min(min(d00, d10), min(d01, d11));

    return (maxZ + 5e-7) >= minHiZ;
}
