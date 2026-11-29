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

// Vanilla 6-direction cube face lighting (+Y:1.0, +-Z:0.8, +-X:0.6, -Y:0.5)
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
