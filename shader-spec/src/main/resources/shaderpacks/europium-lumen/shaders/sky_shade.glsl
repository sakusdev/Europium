#pragma once

// Europium Lumen — Physical Earth Sky (CPU Rayleigh/Mie/Ozone + Multi-Scatter LUTs)
// & Multi-Scattering 3D Perlin-Worley Volumetric Clouds + High-Altitude Cirrus.

float lumenSkyHash31(vec3 p) {
    p = fract(p * vec3(443.8975, 397.2973, 491.1871));
    p += dot(p.zxy, p.yxz + 19.19);
    return fract(p.x * p.y * p.z);
}

float lumenCloudNoise3d(vec3 p) {
    vec3 i = floor(p);
    vec3 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float n000 = lumenSkyHash31(i + vec3(0.0, 0.0, 0.0));
    float n100 = lumenSkyHash31(i + vec3(1.0, 0.0, 0.0));
    float n010 = lumenSkyHash31(i + vec3(0.0, 1.0, 0.0));
    float n110 = lumenSkyHash31(i + vec3(1.0, 1.0, 0.0));
    float n001 = lumenSkyHash31(i + vec3(0.0, 0.0, 1.0));
    float n101 = lumenSkyHash31(i + vec3(1.0, 0.0, 1.0));
    float n011 = lumenSkyHash31(i + vec3(0.0, 1.0, 1.0));
    float n111 = lumenSkyHash31(i + vec3(1.0, 1.0, 1.0));
    return mix(
        mix(mix(n000, n100, f.x), mix(n010, n110, f.x), f.y),
        mix(mix(n001, n101, f.x), mix(n011, n111, f.x), f.y),
        f.z
    );
}

float lumenCloudWorley(vec3 p) {
    vec3 i = floor(p);
    vec3 f = fract(p);
    float minDist = 1.0;
    for (int z = -1; z <= 1; z++) {
        for (int y = -1; y <= 1; y++) {
            for (int x = -1; x <= 1; x++) {
                vec3 neighbor = vec3(float(x), float(y), float(z));
                float h0 = lumenSkyHash31(i + neighbor);
                float h1 = fract(h0 * 17.31);
                float h2 = fract(h0 * 41.73);
                vec3 cellPt = neighbor + vec3(h0, h1, h2) - f;
                minDist = min(minDist, dot(cellPt, cellPt));
            }
        }
    }
    return 1.0 - clamp(sqrt(minDist), 0.0, 1.0);
}

vec3 lumenRenderStarfieldAndMilkyWay(vec3 rayDir, float nightFactor, float overcast, float timeSec) {
    if (nightFactor <= 0.01 || rayDir.y <= 0.01) {
        return vec3(0.0);
    }
    vec3 col = vec3(0.0);
    float horizonFade = smoothstep(0.01, 0.25, rayDir.y) * nightFactor * (1.0 - overcast * 0.96);

    // Subtle Milky Way galactic band tilted across the sky
    float galPlane = dot(rayDir, normalize(vec3(0.45, 0.62, -0.64)));
    float band = exp(-galPlane * galPlane * 16.0);
    float dust = lumenCloudNoise3d(rayDir * 7.5 + vec3(1.2));
    float neb = lumenCloudNoise3d(rayDir * 16.0);
    col += vec3(0.016, 0.021, 0.036) * band * smoothstep(0.32, 0.78, dust) * (0.65 + 0.55 * neb) * horizonFade;

    // Color-temperature stars
    vec3 starGrid = floor(rayDir * 310.0);
    float sh = lumenSkyHash31(starGrid);
    if (sh > 0.9945) {
        float mag = smoothstep(0.9945, 0.9997, sh);
        float twinkle = 0.78 + 0.22 * sin(timeSec * 2.4 + sh * 140.0);
        float temp = fract(sh * 113.7);
        vec3 starTint = mix(vec3(1.0, 0.78, 0.58), vec3(0.76, 0.88, 1.05), temp);
        col += starTint * (mag * mag * 2.2 * twinkle * horizonFade);
    }
    return col;
}

vec3 irisPackShadeSky(
    vec3 rayDir,
    vec3 sunDir,
    vec3 moonDir,
    float skyBrightness,
    float rainStrength,
    float timeSec,
    vec3 camWorld
) {
    float dimId = u_Env.eyeAndDimension.w;
    float fluid = u_Env.eyeAndDimension.z;
    if (fluid > 1.5 && fluid < 2.5) {
        return vec3(0.85, 0.20, 0.03);
    }
    if (dimId < -0.5) {
        vec3 baseFog = max(u_Env.fogColorAndThunder.rgb, vec3(0.07, 0.02, 0.015));
        float v = clamp(rayDir.y * 0.5 + 0.5, 0.0, 1.0);
        return mix(baseFog * 0.42, baseFog * 1.15 + vec3(0.10, 0.02, 0.01), v);
    }
    if (dimId > 0.5) {
        float horizonGlow = exp(-abs(rayDir.y) * 5.2);
        vec3 endCol = vec3(0.016, 0.012, 0.028) + vec3(0.07, 0.035, 0.12) * horizonGlow;
        vec3 starCell = floor(rayDir * 240.0);
        float sh = lumenSkyHash31(starCell);
        if (sh > 0.9935) {
            float tw = 0.65 + 0.35 * sin(timeSec * 2.0 + sh * 100.0);
            endCol += vec3(0.78, 0.68, 1.0) * smoothstep(0.9935, 0.9992, sh) * tw;
        }
        return endCol;
    }

    float overcast = clamp(rainStrength * 0.80 + u_Env.fogColorAndThunder.w * 0.20, 0.0, 0.95);
    float nightFactor = smoothstep(0.06, -0.18, sunDir.y);

#ifdef EUROPIUM_SKY_LUT_PASS
    float altKm = max(0.04, 0.06 + max(camWorld.y - 64.0, 0.0) * 0.004);
    float turbidity = mix(1.05, 3.20, overcast);
    vec3 skyCol = evaluatePhysicalSky(
        u_AtmosTransmittanceLut,
        u_AtmosMultiScatterLut,
        rayDir,
        sunDir,
        altKm,
        turbidity
    );

    // Subtle physical night airglow / ambient sky floor
    float dayUp = clamp(rayDir.y, 0.0, 1.0);
    vec3 nightSky = mix(vec3(0.012, 0.019, 0.038), vec3(0.005, 0.008, 0.018), pow(dayUp, 0.65));
    skyCol = max(skyCol, nightSky * nightFactor);

    // Rain storm atmospheric darkening & overcast tint
    vec3 overcastCol = mix(vec3(0.015, 0.020, 0.028), vec3(0.24, 0.27, 0.31), smoothstep(-0.08, 0.35, sunDir.y));
    skyCol = mix(skyCol, overcastCol, overcast * 0.72);
#else
    float az = atan(rayDir.x, -rayDir.z);
    float el = asin(clamp(rayDir.y, -1.0, 1.0));
    vec2 lutUv = vec2(az / 6.2831853 + 0.5, el / 3.14159265 + 0.5);
    vec3 skyCol = textureLod(u_SkyLutTex, lutUv, 0.0).rgb;
#endif

    // Crisp sun & moon discs attenuated by CPU physical transmittance
    float muSun = max(dot(rayDir, sunDir), 0.0);
    float sunVis = smoothstep(-0.06, 0.03, sunDir.y) * (1.0 - overcast * 0.96);
    if (sunVis > 0.001 && muSun > 0.995) {
        vec3 sunTrans = sampleAtmosTransmittance(u_AtmosTransmittanceLut, ATMOS_R_GROUND + 0.06, max(sunDir.y, 0.01));
        float angularR = clamp((1.0 - muSun) / 0.00018, 0.0, 1.0);
        float limb = sqrt(max(0.0, 1.0 - angularR));
        float sunDisc = smoothstep(0.99968, 0.99990, muSun);
        skyCol += sunTrans * vec3(1.12, 1.04, 0.95) * (sunDisc * mix(0.65, 1.15, limb) * 24.0 * sunVis);
    }

    float muMoon = max(dot(rayDir, moonDir), 0.0);
    if (nightFactor > 0.01 && muMoon > 0.98) {
        float moonHalo = pow(muMoon, 48.0) * 0.08 * nightFactor * (1.0 - overcast * 0.90);
        float moonDisc = smoothstep(0.9992, 0.99965, muMoon) * nightFactor * (1.0 - overcast * 0.94);
        skyCol += vec3(0.68, 0.76, 0.94) * (moonHalo + moonDisc * 2.2);
    }

    skyCol += lumenRenderStarfieldAndMilkyWay(rayDir, nightFactor, overcast, timeSec);

    if (fluid > 0.5 && fluid < 1.5) {
        skyCol = mix(skyCol, vec3(0.03, 0.14, 0.30) * skyBrightness, 0.72);
    }
    return max(skyCol, vec3(0.0));
}

float evalDetailCloudDensity(vec3 p, float heightFrac, float timeSec, float rain) {
    vec2 baseWind = vec2(timeSec * 1.45, timeSec * 0.42);
    float baseShape = sampleAnalyticCloudDensity2D(p.xz - baseWind, timeSec, rain);
    // Vertical anvil / cumulus profile
    float hProfile = smoothstep(0.0, 0.18, heightFrac) * smoothstep(1.0, 0.45, heightFrac);
    float d = baseShape * hProfile;
    if (d <= 0.02) {
        return 0.0;
    }
    vec3 detailPos = p * 0.019 + vec3(timeSec * 0.25, timeSec * 0.04, -timeSec * 0.12);
    float worleyErode = lumenCloudWorley(detailPos) * 0.65 + lumenCloudNoise3d(detailPos * 2.1) * 0.35;
    float eroded = clamp((d - worleyErode * 0.26 * (1.0 - d * 0.45)) * 1.45, 0.0, 1.0);
    return eroded * mix(0.055, 0.095, rain);
}

vec4 irisPackShadeClouds(
    vec3 rayDir,
    vec3 sunDir,
    vec3 moonDir,
    float skyBrightness,
    float rainStrength,
    float timeSec,
    vec3 camWorld
) {
    const float CLOUD_BOTTOM = 228.0;
    const float CLOUD_TOP = 328.0;

    if (rayDir.y < 0.015) {
        return vec4(0.0);
    }

    // High-altitude wispy Cirrus sheet (560m)
    float tCirrus = clamp((560.0 - camWorld.y) / max(rayDir.y, 0.02), 60.0, 5200.0);
    vec2 cirrusCoord = (camWorld + rayDir * tCirrus).xz * 0.0014 + vec2(timeSec * 0.0012, -timeSec * 0.0005);
    float cirrusN0 = atmosCloudNoise2d(cirrusCoord * vec2(1.0, 2.4));
    float cirrusN1 = atmosCloudNoise2d(cirrusCoord * vec2(2.6, 5.2) + vec2(3.1, 7.4));
    float cirrusD = smoothstep(0.56, 0.88, cirrusN0 * 0.65 + cirrusN1 * 0.35) * 0.22 * (1.0 - rainStrength * 0.85);

    float tStart = max(0.0, (CLOUD_BOTTOM - camWorld.y) / rayDir.y);
    float tEnd = max(tStart, (CLOUD_TOP - camWorld.y) / rayDir.y);
    if (camWorld.y > CLOUD_TOP) {
        return vec4(0.0);
    }
    tEnd = min(tEnd, tStart + 1400.0);
    if (tStart > 3600.0 || tEnd <= tStart + 1.0) {
        return vec4(0.0);
    }

    const int STEPS = 8;
    float dt = (tEnd - tStart) / float(STEPS);

    vec3 sunTrans = (sunDir.y > -0.05)
        ? sampleAtmosTransmittance(u_AtmosTransmittanceLut, ATMOS_R_GROUND + 0.25, max(sunDir.y, 0.01))
        : vec3(0.0);
    float dayMix = smoothstep(-0.06, 0.25, sunDir.y);
    vec3 directSun = sunTrans * vec3(1.12, 1.05, 0.96) * (3.6 * dayMix) * (1.0 - rainStrength * 0.72);
    vec3 nightMoon = vec3(0.05, 0.075, 0.14) * smoothstep(0.05, -0.18, sunDir.y) * max(moonDir.y * 0.5 + 0.5, 0.2);

    vec3 skyAmbTop = mix(vec3(0.018, 0.025, 0.048), vec3(0.32, 0.44, 0.66), dayMix) * (1.0 - rainStrength * 0.55);
    vec3 skyAmbBottom = skyAmbTop * vec3(0.58, 0.64, 0.76);

    float cosTheta = dot(rayDir, sunDir);
    float phase = atmosDualMiePhase(cosTheta, 0.72, -0.22, 0.82) * 3.8;

    float transmittance = 1.0;
    vec3 accumLight = vec3(0.0);

    for (int i = 0; i < STEPS; i++) {
        float t = tStart + (float(i) + 0.5) * dt;
        vec3 p = camWorld + rayDir * t;
        float hFrac = clamp((p.y - CLOUD_BOTTOM) / (CLOUD_TOP - CLOUD_BOTTOM), 0.0, 1.0);
        float density = evalDetailCloudDensity(p, hFrac, timeSec, rainStrength);
        if (density > 0.0005) {
            // 3-step self-shadow optical depth toward sun
            float odSun = 0.0;
            for (int ls = 1; ls <= 3; ls++) {
                float stepLen = float(ls) * 18.0;
                vec3 lp = p + sunDir * stepLen;
                float lh = clamp((lp.y - CLOUD_BOTTOM) / (CLOUD_TOP - CLOUD_BOTTOM), 0.0, 1.0);
                if (lh > 0.0 && lh < 1.0) {
                    odSun += evalDetailCloudDensity(lp, lh, timeSec, rainStrength) * 18.0;
                }
            }

            // Dual-octave multiple scattering powder approximation (Frostbite / UE5 style)
            float msLight = 0.0;
            float powder = 1.0 - exp(-density * 26.0);
            float atten = 1.0;
            float scatterContrib = 1.0;
            for (int oct = 0; oct < 3; oct++) {
                msLight += scatterContrib * exp(-odSun * atten) * mix(1.0, phase, pow(0.65, float(oct)));
                atten *= 0.26;
                scatterContrib *= 0.55;
            }
            msLight *= mix(0.68, 1.35, powder);

            vec3 amb = mix(skyAmbBottom, skyAmbTop, hFrac) * 0.55;
            vec3 sampleLit = directSun * msLight + amb + nightMoon;

            float stepTrans = exp(-density * dt);
            accumLight += transmittance * sampleLit * (1.0 - stepTrans);
            transmittance *= stepTrans;
            if (transmittance < 0.02) {
                transmittance = 0.0;
                break;
            }
        }
    }

    if (cirrusD > 0.005) {
        vec3 cirrusCol = directSun * (0.45 + 0.35 * phase) + skyAmbTop * 0.45 + nightMoon;
        accumLight += transmittance * cirrusCol * cirrusD;
        transmittance *= (1.0 - cirrusD);
    }

    float alpha = clamp(1.0 - transmittance, 0.0, 0.98);
    float horizFade = smoothstep(0.015, 0.14, rayDir.y) * exp(-tStart * 0.00028);
    return vec4(max(accumLight, vec3(0.0)), alpha * horizFade);
}
