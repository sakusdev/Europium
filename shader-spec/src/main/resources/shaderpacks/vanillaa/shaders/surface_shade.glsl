#pragma once

// This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0.
// If a copy of the MPL was not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.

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
    fp16 dirShade = (noShade || emissive)
        ? fp16(1.0)
        : computeVanillaDirectionalShade(fp16vec3(normal));
    fp16vec3 lightColor = emissive
        ? fp16vec3(1.0)
        : computeVanillaLightmapColor(fp16(light01.x), fp16(light01.y), fp16(skyBrightness));
    return clamp(albedoSrgb * vec3(lightColor) * float(dirShade), vec3(0.0), vec3(1.0));
}
