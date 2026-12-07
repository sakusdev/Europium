package org.sakus.europium.pipeline.section;

import org.sakus.europium.coregl.layout.EnvironmentUboLayout;

/**
 * Zero-allocation world environment, celestial, weather, dimension, vision, and handheld dynamic light state
 * synchronized to {@code EnvironmentUBO} (UBO binding = 2, 192 bytes).
 */
public final class WorldEnvironmentState {
    private float skyR = 0.47f;
    private float skyG = 0.66f;
    private float skyB = 1.0f;
    private float rainStrength;

    private float fogR = 0.75f;
    private float fogG = 0.84f;
    private float fogB = 1.0f;
    private float thunderStrength;

    private float sunColorR = 1.0f;
    private float sunColorG = 0.96f;
    private float sunColorB = 0.88f;
    private float dayTimeNormalized = 0.25f;

    private float moonDirX;
    private float moonDirY = -1.0f;
    private float moonDirZ;
    private float moonPhase;

    private float eyeSky = 1.0f;
    private float eyeBlock;
    private float isEyeInWater;
    private float dimensionId;

    private float heldMainPosX;
    private float heldMainPosY;
    private float heldMainPosZ;
    private float heldMainRange;
    private float heldMainColorR;
    private float heldMainColorG;
    private float heldMainColorB;
    private float heldMainIntensity;

    private float heldOffPosX;
    private float heldOffPosY;
    private float heldOffPosZ;
    private float heldOffRange;
    private float heldOffColorR;
    private float heldOffColorG;
    private float heldOffColorB;
    private float heldOffIntensity;

    private float camDirX;
    private float camDirY;
    private float camDirZ = -1.0f;
    private float wetness;

    private float fogStart = 32.0f;
    private float fogEnd = 192.0f;
    private float nightVision;
    private float darknessFactor;

    private float skyWriteMode;
    private float dynamicLightsActive;
    private float shadowsActive;
    private float waterSsrActive;

    public void setSkyAndWeather(
        float skyR,
        float skyG,
        float skyB,
        float rainStrength,
        float fogR,
        float fogG,
        float fogB,
        float thunderStrength,
        float wetness
    ) {
        this.skyR = skyR;
        this.skyG = skyG;
        this.skyB = skyB;
        this.rainStrength = rainStrength;
        this.fogR = fogR;
        this.fogG = fogG;
        this.fogB = fogB;
        this.thunderStrength = thunderStrength;
        this.wetness = wetness;
    }

    public void setCelestialAndDimension(
        float sunColorR,
        float sunColorG,
        float sunColorB,
        float dayTimeNormalized,
        float moonDirX,
        float moonDirY,
        float moonDirZ,
        float moonPhase,
        float dimensionId
    ) {
        this.sunColorR = sunColorR;
        this.sunColorG = sunColorG;
        this.sunColorB = sunColorB;
        this.dayTimeNormalized = dayTimeNormalized;
        this.moonDirX = moonDirX;
        this.moonDirY = moonDirY;
        this.moonDirZ = moonDirZ;
        this.moonPhase = moonPhase;
        this.dimensionId = dimensionId;
    }

    public void setEyeAndVision(
        float eyeSky,
        float eyeBlock,
        float isEyeInWater,
        float camDirX,
        float camDirY,
        float camDirZ,
        float fogStart,
        float fogEnd,
        float nightVision,
        float darknessFactor
    ) {
        this.eyeSky = eyeSky;
        this.eyeBlock = eyeBlock;
        this.isEyeInWater = isEyeInWater;
        this.camDirX = camDirX;
        this.camDirY = camDirY;
        this.camDirZ = camDirZ;
        this.fogStart = fogStart;
        this.fogEnd = fogEnd;
        this.nightVision = nightVision;
        this.darknessFactor = darknessFactor;
    }

    public void setHeldLightMain(
        float posX,
        float posY,
        float posZ,
        float range,
        float r,
        float g,
        float b,
        float intensity
    ) {
        this.heldMainPosX = posX;
        this.heldMainPosY = posY;
        this.heldMainPosZ = posZ;
        this.heldMainRange = range;
        this.heldMainColorR = r;
        this.heldMainColorG = g;
        this.heldMainColorB = b;
        this.heldMainIntensity = intensity;
    }

    public void setHeldLightOff(
        float posX,
        float posY,
        float posZ,
        float range,
        float r,
        float g,
        float b,
        float intensity
    ) {
        this.heldOffPosX = posX;
        this.heldOffPosY = posY;
        this.heldOffPosZ = posZ;
        this.heldOffRange = range;
        this.heldOffColorR = r;
        this.heldOffColorG = g;
        this.heldOffColorB = b;
        this.heldOffIntensity = intensity;
    }

    public void clearHeldLights() {
        this.heldMainRange = 0.0f;
        this.heldMainIntensity = 0.0f;
        this.heldOffRange = 0.0f;
        this.heldOffIntensity = 0.0f;
    }

    public void setFeatureFlags(
        float skyWriteMode,
        float dynamicLightsActive,
        float shadowsActive,
        float waterSsrActive
    ) {
        this.skyWriteMode = skyWriteMode;
        this.dynamicLightsActive = dynamicLightsActive;
        this.shadowsActive = shadowsActive;
        this.waterSsrActive = waterSsrActive;
    }

    public float dimensionId() {
        return dimensionId;
    }

    public float isEyeInWater() {
        return isEyeInWater;
    }

    public float rainStrength() {
        return rainStrength;
    }

    public float thunderStrength() {
        return thunderStrength;
    }

    public float skyWriteMode() {
        return skyWriteMode;
    }

    public float dynamicLightsActive() {
        return dynamicLightsActive;
    }

    public void writeToEnvironmentUbo(long writePtr) {
        EnvironmentUboLayout.writeVec4(
            writePtr, EnvironmentUboLayout.OFFSET_SKY_COLOR_RAIN, skyR, skyG, skyB, rainStrength
        );
        EnvironmentUboLayout.writeVec4(
            writePtr, EnvironmentUboLayout.OFFSET_FOG_COLOR_THUNDER, fogR, fogG, fogB, thunderStrength
        );
        EnvironmentUboLayout.writeVec4(
            writePtr, EnvironmentUboLayout.OFFSET_SUN_COLOR_DAY_TIME, sunColorR, sunColorG, sunColorB, dayTimeNormalized
        );
        EnvironmentUboLayout.writeVec4(
            writePtr, EnvironmentUboLayout.OFFSET_MOON_DIR_PHASE, moonDirX, moonDirY, moonDirZ, moonPhase
        );
        EnvironmentUboLayout.writeVec4(
            writePtr, EnvironmentUboLayout.OFFSET_EYE_AND_DIMENSION, eyeSky, eyeBlock, isEyeInWater, dimensionId
        );
        EnvironmentUboLayout.writeVec4(
            writePtr, EnvironmentUboLayout.OFFSET_HELD_MAIN_POS_RANGE, heldMainPosX, heldMainPosY, heldMainPosZ, heldMainRange
        );
        EnvironmentUboLayout.writeVec4(
            writePtr, EnvironmentUboLayout.OFFSET_HELD_MAIN_COLOR_INT, heldMainColorR, heldMainColorG, heldMainColorB, heldMainIntensity
        );
        EnvironmentUboLayout.writeVec4(
            writePtr, EnvironmentUboLayout.OFFSET_HELD_OFF_POS_RANGE, heldOffPosX, heldOffPosY, heldOffPosZ, heldOffRange
        );
        EnvironmentUboLayout.writeVec4(
            writePtr, EnvironmentUboLayout.OFFSET_HELD_OFF_COLOR_INT, heldOffColorR, heldOffColorG, heldOffColorB, heldOffIntensity
        );
        EnvironmentUboLayout.writeVec4(
            writePtr, EnvironmentUboLayout.OFFSET_CAM_DIR_WETNESS, camDirX, camDirY, camDirZ, wetness
        );
        EnvironmentUboLayout.writeVec4(
            writePtr, EnvironmentUboLayout.OFFSET_FOG_AND_VISION, fogStart, fogEnd, nightVision, darknessFactor
        );
        EnvironmentUboLayout.writeVec4(
            writePtr, EnvironmentUboLayout.OFFSET_FEATURE_FLAGS, skyWriteMode, dynamicLightsActive, shadowsActive, waterSsrActive
        );
    }
}
