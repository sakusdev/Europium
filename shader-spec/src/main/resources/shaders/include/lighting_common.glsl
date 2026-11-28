#pragma once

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
