#pragma once

// Europium Lumen — Physically Based Cook-Torrance GGX PBR + CPU Atmosphere Sun +
// Analytic Cloud Shadows + Half-Res Lumen Multi-Bounce GI + Foliage SSS + Wet Puddles.

const float LUMEN_PI = 3.14159265;

float lumenWetHash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

float lumenWetPuddle(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float a = lumenWetHash12(i);
    float b = lumenWetHash12(i + vec2(1.0, 0.0));
    float c = lumenWetHash12(i + vec2(0.0, 1.0));
    float d = lumenWetHash12(i + vec2(1.0, 1.0));
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

float distributionGgx(float ndoth, float roughness) {
    float a = roughness * roughness;
    float a2 = a * a;
    float denom = ndoth * ndoth * (a2 - 1.0) + 1.0;
    return a2 / max(LUMEN_PI * denom * denom, 1e-5);
}

float geometrySchlickGgx(float ndotv, float roughness) {
    float r = roughness + 1.0;
    float k = (r * r) / 8.0;
    return ndotv / max(ndotv * (1.0 - k) + k, 1e-5);
}

float geometrySmith(float ndotv, float ndotl, float roughness) {
    return geometrySchlickGgx(ndotv, roughness) * geometrySchlickGgx(ndotl, roughness);
}

vec3 fresnelSchlickRoughness(float cosTheta, vec3 F0, float roughness) {
    return F0 + (max(vec3(1.0 - roughness), F0) - F0) * pow(clamp(1.0 - cosTheta, 0.0, 1.0), 5.0);
}

vec3 sampleLumenSkyIbl(vec3 dir) {
    float az = atan(dir.x, -dir.z);
    float el = asin(clamp(dir.y, -1.0, 1.0));
    vec2 lutUv = vec2(az / 6.2831853 + 0.5, el / 3.14159265 + 0.5);
    return textureLod(u_SkyLutTex, lutUv, 0.0).rgb;
}

vec3 europiumLumenShadeSurface(
    vec3 albedoLin,
    vec3 rawNormal,
    vec2 microGrad,
    vec3 camRelHit,
    vec3 worldPos,
    vec2 light01,
    bool emissive,
    bool noShade,
    bool isCutout,
    bool isPromotedLeaf,
    uint tintType,
    float skyBrightness,
    vec3 sunDir,
    vec2 shadowAo,
    vec4 lumenGi,
    vec3 dynLight,
    vec3 heldTintCol,
    float heldTintWeight,
    float heldBlkLevel
) {
    if (emissive) {
        return albedoLin * 3.4;
    }

    vec3 geomN = (length(rawNormal) > 1e-4) ? normalize(rawNormal) : vec3(0.0, 1.0, 0.0);
    vec3 V = normalize(-camRelHit);
    float viewDist = length(camRelHit);
    float timeSec = (float(u_Frame.currTick) + u_Frame.partialTick) * 0.05;

    // Derive crisp tangent frame for subtle micro-bump normal relief
    vec3 upRef = (abs(geomN.y) < 0.85) ? vec3(0.0, 1.0, 0.0) : vec3(0.0, 0.0, 1.0);
    vec3 T = normalize(cross(upRef, geomN));
    vec3 B = cross(geomN, T);
    float bumpFade = 1.0 - smoothstep(10.0, 36.0, viewDist);
    vec3 N = normalize(geomN + (T * microGrad.x + B * microGrad.y) * (1.85 * bumpFade));

    // Estimate PBR material roughness & specularity from linear albedo properties
    float luma = dot(albedoLin, vec3(0.2126, 0.7152, 0.0722));
    float maxC = max(albedoLin.r, max(albedoLin.g, albedoLin.b));
    float minC = min(albedoLin.r, min(albedoLin.g, albedoLin.b));
    float chroma = (maxC - minC) / max(maxC, 1e-3);
    bool isFoliage = isCutout || isPromotedLeaf || (tintType > 0u);

    float roughness = isFoliage
        ? 0.78
        : clamp(0.86 - abs(microGrad.x) * 0.8 - abs(microGrad.y) * 0.8 - smoothstep(0.45, 0.85, luma) * 0.25 + chroma * 0.14, 0.34, 0.90);
    float f0Base = isFoliage ? 0.03 : mix(0.04, 0.08, smoothstep(0.50, 0.90, luma));
    vec3 F0 = vec3(f0Base);

    // Rain wetness & procedural puddles with ripples
    float wetness = clamp(u_Env.cameraDirAndWetness.w, 0.0, 1.0);
    float rain = clamp(u_Env.skyColorAndRain.w, 0.0, 1.0);
    float wetMask = wetness * smoothstep(0.55, 0.92, light01.x) * smoothstep(0.35, 0.85, geomN.y) * (isFoliage ? 0.25 : 1.0);
    float puddle = wetMask * smoothstep(0.38, 0.72, lumenWetPuddle(worldPos.xz * 0.20));

    vec3 wetAlbedo = albedoLin;
    if (wetMask > 0.005) {
        wetAlbedo *= mix(1.0, 0.58, wetMask * 0.42 + puddle * 0.38);
        roughness = mix(roughness, 0.06, puddle * 0.92 + wetMask * 0.32);
        vec2 ripUv = fract(worldPos.xz * 1.65) - 0.5;
        float ripDist = length(ripUv);
        float ripple = sin(ripDist * 28.0 - timeSec * 14.0) * exp(-ripDist * 4.5);
        N = normalize(mix(N, normalize(geomN + vec3(ripple * 0.05, 0.0, ripple * 0.05)), puddle * 0.85));
    }

    // Physical direct sunlight via CPU atmosphere transmittance LUT + cloud shadow + Brick-Skip DDA shadow
    float sunVis = clamp(shadowAo.r, 0.0, 1.0);
    float gtao = clamp(shadowAo.g, 0.20, 1.0);
    float skyAccess = pow(clamp(light01.x, 0.0, 1.0), 1.30);

    vec3 sunTrans = (sunDir.y > -0.05)
        ? sampleAtmosTransmittance(u_AtmosTransmittanceLut, ATMOS_R_GROUND + 0.06, max(sunDir.y, 0.01))
        : vec3(0.0);
    float dayElev = smoothstep(-0.04, 0.14, sunDir.y);
    float cloudVis = sampleAnalyticCloudShadow(worldPos, sunDir, timeSec, rain);
    vec3 directSunCol = sunTrans * vec3(1.10, 1.03, 0.95) * (3.65 * dayElev * (1.0 - rain * 0.78));

    float ndotl = noShade ? 0.72 : max(dot(N, sunDir), 0.0);
    float ndotv = max(dot(N, V), 0.001);
    float shadowTerm = sunVis * cloudVis * smoothstep(0.18, 0.65, light01.x);

    vec3 H = normalize(sunDir + V);
    float ndoth = max(dot(N, H), 0.0);
    float D = distributionGgx(ndoth, roughness);
    float G = geometrySmith(ndotv, max(ndotl, 0.001), roughness);
    vec3 F = fresnelSchlickRoughness(max(dot(H, V), 0.0), F0, roughness);
    vec3 kD = (vec3(1.0) - F);

    vec3 specSun = (D * G * F) / max(4.0 * ndotv * max(ndotl, 0.001), 0.001);
    vec3 diffSun = (wetAlbedo / LUMEN_PI) * kD * LUMEN_PI;
    vec3 directLit = (diffSun + specSun * mix(0.65, 1.25, puddle)) * directSunCol * (ndotl * shadowTerm);

    // Foliage / Grass Subsurface Scattering (translucency when backlit by sun)
    if (isFoliage && sunDir.y > -0.02) {
        float backScatter = pow(clamp(dot(-V, sunDir), 0.0, 1.0), 3.0);
        float wrapSss = clamp(dot(geomN, sunDir) * 0.4 + 0.6, 0.0, 1.0);
        directLit += wetAlbedo * directSunCol * ((backScatter * 0.65 + wrapSss * 0.22) * cloudVis * smoothstep(0.25, 0.85, light01.x));
    }

    // Cool moonlight direct term at night
    vec3 rawMoon = u_Env.moonDirAndPhase.xyz;
    vec3 moonDir = (length(rawMoon) > 1e-4) ? normalize(rawMoon) : -sunDir;
    float nightElev = smoothstep(0.05, -0.15, sunDir.y);
    if (nightElev > 0.01 && moonDir.y > 0.02) {
        float mNdotl = max(dot(N, moonDir), 0.0);
        vec3 moonCol = vec3(0.09, 0.14, 0.26) * (nightElev * skyAccess * (1.0 - rain * 0.82));
        directLit += wetAlbedo * moonCol * (mNdotl * mix(0.35, 1.0, sunVis));
    }

    // Half-Res Lumen Multi-Bounce GI + Bent Sky Portal Illumination
    vec3 skyFill = sampleLumenSkyIbl(normalize(mix(N, vec3(0.0, 1.0, 0.0), 0.45))) * 0.28;
    vec3 fallbackAmb = skyFill * skyAccess * max(lumenGi.a, 0.15);
    vec3 indirectGi = (lumenGi.rgb * 0.78 + fallbackAmb * 0.68) * gtao;
    vec3 indirectLit = wetAlbedo * indirectGi;

    // Glossy Sky/Sun Specular IBL Reflection (especially visible on wet surfaces & smooth stone)
    vec3 R = reflect(-V, N);
    vec3 envSpec = sampleLumenSkyIbl(R);
    vec3 F_ibl = fresnelSchlickRoughness(ndotv, F0, roughness);
    float specAtten = (1.0 - roughness) * mix(0.22, 1.0, skyAccess) * mix(0.35, 1.0, gtao);
    vec3 iblLit = envSpec * F_ibl * specAtten;

    // Warm Blackbody Torches / Furnaces / Glowstone (3000K-2200K)
    float blkPow = pow(clamp(light01.y, 0.0, 1.0), 2.15);
    vec3 blkCol = vec3(1.85, 0.78, 0.28) * blkPow;
    if (heldTintWeight > 0.05 && heldBlkLevel > light01.y + 0.05) {
        blkCol *= mix(vec3(1.0), normalize(max(heldTintCol, vec3(0.08))) * 1.25, 0.45);
    }
    vec3 pointLit = wetAlbedo * (blkCol + dynLight * 0.85);

    // Subtle deep cave minimum luminance floor (never pitch-black unplayable void, never flat gray)
    vec3 minCave = wetAlbedo * (0.008 + 0.010 * gtao);
    return max(directLit + indirectLit + iblLit + pointLit + minCave, vec3(0.0));
}

// Fallback signature compatibility if compiled without EUROPIUM_LUMEN define
vec3 irisPackShadeSurface(
    vec3 albedoSrgb,
    vec3 normal,
    vec3 camRelHit,
    vec3 worldPos,
    vec2 light01,
    bool emissive,
    bool noShade,
    bool isCutout,
    float skyBrightness,
    vec3 sunDir
) {
    vec3 albedoLin = pow(clamp(albedoSrgb, vec3(0.0), vec3(1.0)), vec3(2.2));
    return europiumLumenShadeSurface(
        albedoLin,
        normal,
        vec2(0.0),
        camRelHit,
        worldPos,
        light01,
        emissive,
        noShade,
        isCutout,
        false,
        0u,
        skyBrightness,
        sunDir,
        vec2(1.0, 1.0),
        vec4(0.12, 0.14, 0.18, 1.0),
        vec3(0.0),
        vec3(1.0, 0.72, 0.38),
        0.0,
        0.0
    );
}
