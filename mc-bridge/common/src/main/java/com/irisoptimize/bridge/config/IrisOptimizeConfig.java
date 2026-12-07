package com.irisoptimize.bridge.config;

import com.irisoptimize.bridge.IrisOptimizeBootstrap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/**
 * Persistent user configuration stored at {@code <gameDir>/config/irisoptimize/config.properties}.
 */
public final class IrisOptimizeConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger(IrisOptimizeConfig.class);

    public static final String KEY_SHADER_PACK = "shaderPack";
    public static final String KEY_FUSED_RESOLVE = "fusedResolve";
    public static final String KEY_HIZ_CULLING = "hiZCulling";
    public static final String KEY_LEAF_SOLIDIFY_DISTANCE = "leafSolidifyDistance";
    public static final String KEY_STOCHASTIC_ALPHA = "stochasticAlpha";
    public static final String KEY_PROFILE_LOG = "profileLog";
    public static final String KEY_SPIKE_LOG = "spikeLog";
    public static final String KEY_HYBRID_SHADOWS = "hybridShadows";
    public static final String KEY_CLUSTERED_LIGHTS = "clusteredLights";
    public static final String KEY_TRANSLUCENT_PASS = "translucentPass";
    public static final String KEY_LAYER2_ENTITIES = "layer2Entities";
    public static final String KEY_GPU_PARTICLES = "gpuParticles";
    public static final String KEY_ATMOSPHERE_CLOUDS = "atmosphereClouds";
    public static final String KEY_TAAU_DRS = "taauDrs";
    public static final String KEY_VOXEL_CLIPMAPS = "voxelClipmaps";

    private final Path configFile;
    private volatile String shaderPack = "default";
    private volatile boolean fusedResolve = true;
    private volatile boolean hiZCulling = true;
    private volatile float leafSolidifyDistance = IrisOptimizeBootstrap.DEFAULT_LEAF_SOLIDIFY_DISTANCE;
    private volatile boolean stochasticAlpha = false;
    private volatile boolean profileLog = false;
    private volatile boolean spikeLog = false;
    private volatile boolean hybridShadows = false;
    private volatile boolean clusteredLights = false;
    private volatile boolean translucentPass = false;
    private volatile boolean layer2Entities = false;
    private volatile boolean gpuParticles = false;
    private volatile boolean atmosphereClouds = false;
    private volatile boolean taauDrs = false;
    private volatile boolean voxelClipmaps = false;

    public IrisOptimizeConfig(Path configFile) {
        this.configFile = configFile;
    }

    public static IrisOptimizeConfig load(Path configFile) {
        IrisOptimizeConfig cfg = new IrisOptimizeConfig(configFile);
        cfg.reloadFromDisk();
        cfg.applyExplicitOverrides(
            System.getProperty(IrisOptimizeBootstrap.SHADER_PACK_PROPERTY),
            System.getenv(IrisOptimizeBootstrap.SHADER_PACK_ENV),
            System.getProperty("irisoptimize.fusedResolve"),
            System.getenv("IRISOPTIMIZE_FUSED_RESOLVE"),
            System.getProperty("irisoptimize.hiZCulling"),
            System.getenv("IRISOPTIMIZE_HIZ_CULLING"),
            System.getProperty(IrisOptimizeBootstrap.LEAF_SOLIDIFY_DISTANCE_PROPERTY),
            System.getenv(IrisOptimizeBootstrap.LEAF_SOLIDIFY_DISTANCE_ENV),
            System.getProperty(IrisOptimizeBootstrap.STOCHASTIC_ALPHA_PROPERTY),
            System.getenv(IrisOptimizeBootstrap.STOCHASTIC_ALPHA_ENV),
            System.getProperty(IrisOptimizeBootstrap.PROFILE_LOG_PROPERTY),
            System.getenv(IrisOptimizeBootstrap.PROFILE_LOG_ENV),
            System.getProperty(IrisOptimizeBootstrap.SPIKE_LOG_PROPERTY),
            System.getenv(IrisOptimizeBootstrap.SPIKE_LOG_ENV),
            System.getProperty("irisoptimize.hybridShadows"),
            System.getenv("IRISOPTIMIZE_HYBRID_SHADOWS"),
            System.getProperty("irisoptimize.clusteredLights"),
            System.getenv("IRISOPTIMIZE_CLUSTERED_LIGHTS")
        );
        String layer2Candidate = firstNonBlank(
            System.getProperty("irisoptimize.layer2Entities"),
            System.getenv("IRISOPTIMIZE_LAYER2_ENTITIES")
        );
        if (layer2Candidate != null) {
            cfg.setLayer2Entities(parseFlagValue(layer2Candidate, cfg.isLayer2Entities()));
        } else if (IrisOptimizeBootstrap.isFlywheelLoaded()) {
            cfg.setLayer2Entities(true);
        }
        String translucentCandidate = firstNonBlank(
            System.getProperty("irisoptimize.translucentPass"),
            System.getenv("IRISOPTIMIZE_TRANSLUCENT_PASS")
        );
        if (translucentCandidate != null) {
            cfg.setTranslucentPass(parseFlagValue(translucentCandidate, cfg.isTranslucentPass()));
        }
        String atmosCandidate = firstNonBlank(
            System.getProperty("irisoptimize.atmosphereClouds"),
            System.getenv("IRISOPTIMIZE_ATMOSPHERE_CLOUDS")
        );
        if (atmosCandidate != null) {
            cfg.setAtmosphereClouds(parseFlagValue(atmosCandidate, cfg.isAtmosphereClouds()));
        }
        return cfg;
    }

    public synchronized void reloadFromDisk() {
        if (configFile == null || !Files.isRegularFile(configFile)) {
            return;
        }
        Properties props = new Properties();
        try (Reader reader = Files.newBufferedReader(configFile, StandardCharsets.UTF_8)) {
            props.load(reader);
        } catch (IOException ex) {
            LOGGER.warn("Failed reading config {}: {}", configFile, ex.getMessage());
            return;
        }
        this.shaderPack = normalizePackId(props.getProperty(KEY_SHADER_PACK, this.shaderPack));
        this.fusedResolve = parseBoolean(props.getProperty(KEY_FUSED_RESOLVE), this.fusedResolve);
        this.hiZCulling = parseBoolean(props.getProperty(KEY_HIZ_CULLING), this.hiZCulling);
        this.leafSolidifyDistance = parseDistance(props.getProperty(KEY_LEAF_SOLIDIFY_DISTANCE), this.leafSolidifyDistance);
        this.stochasticAlpha = parseBoolean(props.getProperty(KEY_STOCHASTIC_ALPHA), this.stochasticAlpha);
        this.profileLog = parseBoolean(props.getProperty(KEY_PROFILE_LOG), this.profileLog);
        this.spikeLog = parseBoolean(props.getProperty(KEY_SPIKE_LOG), this.spikeLog);
        this.hybridShadows = parseBoolean(props.getProperty(KEY_HYBRID_SHADOWS), this.hybridShadows);
        this.clusteredLights = parseBoolean(props.getProperty(KEY_CLUSTERED_LIGHTS), this.clusteredLights);
        this.translucentPass = parseBoolean(props.getProperty(KEY_TRANSLUCENT_PASS), this.translucentPass);
        this.layer2Entities = parseBoolean(props.getProperty(KEY_LAYER2_ENTITIES), this.layer2Entities);
        this.gpuParticles = parseBoolean(props.getProperty(KEY_GPU_PARTICLES), this.gpuParticles);
        this.atmosphereClouds = parseBoolean(props.getProperty(KEY_ATMOSPHERE_CLOUDS), this.atmosphereClouds);
        this.taauDrs = parseBoolean(props.getProperty(KEY_TAAU_DRS), this.taauDrs);
        this.voxelClipmaps = parseBoolean(props.getProperty(KEY_VOXEL_CLIPMAPS), this.voxelClipmaps);
    }

    public void applyExplicitOverrides(
        String shaderPackProp,
        String shaderPackEnv,
        String fusedProp,
        String fusedEnv,
        String hiZProp,
        String hiZEnv,
        String leafProp,
        String leafEnv,
        String stochasticProp,
        String stochasticEnv,
        String profileProp,
        String profileEnv,
        String spikeProp,
        String spikeEnv
    ) {
        applyExplicitOverrides(
            shaderPackProp,
            shaderPackEnv,
            fusedProp,
            fusedEnv,
            hiZProp,
            hiZEnv,
            leafProp,
            leafEnv,
            stochasticProp,
            stochasticEnv,
            profileProp,
            profileEnv,
            spikeProp,
            spikeEnv,
            null,
            null,
            null,
            null
        );
    }

    public void applyExplicitOverrides(
        String shaderPackProp,
        String shaderPackEnv,
        String fusedProp,
        String fusedEnv,
        String hiZProp,
        String hiZEnv,
        String leafProp,
        String leafEnv,
        String stochasticProp,
        String stochasticEnv,
        String profileProp,
        String profileEnv,
        String spikeProp,
        String spikeEnv,
        String hybridShadowsProp,
        String hybridShadowsEnv,
        String clusteredLightsProp,
        String clusteredLightsEnv
    ) {
        String packCandidate = firstNonBlank(shaderPackProp, shaderPackEnv);
        if (packCandidate != null) {
            this.shaderPack = normalizePackId(packCandidate);
        }
        String fusedCandidate = firstNonBlank(fusedProp, fusedEnv);
        if (fusedCandidate != null) {
            this.fusedResolve = parseFlagValue(fusedCandidate, this.fusedResolve);
        }
        String hiZCandidate = firstNonBlank(hiZProp, hiZEnv);
        if (hiZCandidate != null) {
            this.hiZCulling = parseFlagValue(hiZCandidate, this.hiZCulling);
        }
        String leafCandidate = firstNonBlank(leafProp, leafEnv);
        if (leafCandidate != null) {
            this.leafSolidifyDistance = parseDistance(leafCandidate, this.leafSolidifyDistance);
        }
        String stochasticCandidate = firstNonBlank(stochasticProp, stochasticEnv);
        if (stochasticCandidate != null) {
            this.stochasticAlpha = parseFlagValue(stochasticCandidate, this.stochasticAlpha);
        }
        String profileCandidate = firstNonBlank(profileProp, profileEnv);
        if (profileCandidate != null) {
            this.profileLog = parseFlagValue(profileCandidate, this.profileLog);
        }
        String spikeCandidate = firstNonBlank(spikeProp, spikeEnv);
        if (spikeCandidate != null) {
            this.spikeLog = parseFlagValue(spikeCandidate, this.spikeLog);
        }
        String hybridCandidate = firstNonBlank(hybridShadowsProp, hybridShadowsEnv);
        if (hybridCandidate != null) {
            this.hybridShadows = parseFlagValue(hybridCandidate, this.hybridShadows);
        }
        String clusteredCandidate = firstNonBlank(clusteredLightsProp, clusteredLightsEnv);
        if (clusteredCandidate != null) {
            this.clusteredLights = parseFlagValue(clusteredCandidate, this.clusteredLights);
        }
    }

    public synchronized void save() {
        if (configFile == null) {
            return;
        }
        Properties props = new Properties();
        props.setProperty(KEY_SHADER_PACK, shaderPack);
        props.setProperty(KEY_FUSED_RESOLVE, Boolean.toString(fusedResolve));
        props.setProperty(KEY_HIZ_CULLING, Boolean.toString(hiZCulling));
        props.setProperty(KEY_LEAF_SOLIDIFY_DISTANCE, Float.toString(leafSolidifyDistance));
        props.setProperty(KEY_STOCHASTIC_ALPHA, Boolean.toString(stochasticAlpha));
        props.setProperty(KEY_PROFILE_LOG, Boolean.toString(profileLog));
        props.setProperty(KEY_SPIKE_LOG, Boolean.toString(spikeLog));
        props.setProperty(KEY_HYBRID_SHADOWS, Boolean.toString(hybridShadows));
        props.setProperty(KEY_CLUSTERED_LIGHTS, Boolean.toString(clusteredLights));
        props.setProperty(KEY_TRANSLUCENT_PASS, Boolean.toString(translucentPass));
        props.setProperty(KEY_LAYER2_ENTITIES, Boolean.toString(layer2Entities));
        props.setProperty(KEY_GPU_PARTICLES, Boolean.toString(gpuParticles));
        props.setProperty(KEY_ATMOSPHERE_CLOUDS, Boolean.toString(atmosphereClouds));
        props.setProperty(KEY_TAAU_DRS, Boolean.toString(taauDrs));
        props.setProperty(KEY_VOXEL_CLIPMAPS, Boolean.toString(voxelClipmaps));
        try {
            Path parent = configFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = configFile.resolveSibling(configFile.getFileName().toString() + ".tmp");
            try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                props.store(writer, "IrisOptimize Configuration");
            }
            try {
                Files.move(tmp, configFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                try {
                    Files.move(tmp, configFile, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException moveFailed) {
                    try (Writer writer = Files.newBufferedWriter(configFile, StandardCharsets.UTF_8)) {
                        props.store(writer, "IrisOptimize Configuration");
                    }
                    Files.deleteIfExists(tmp);
                }
            }
        } catch (IOException ex) {
            LOGGER.warn("Failed saving config {}: {}", configFile, ex.getMessage());
        }
    }

    public Path configFile() {
        return configFile;
    }

    public String shaderPack() {
        return shaderPack;
    }

    public void setShaderPack(String shaderPack) {
        this.shaderPack = normalizePackId(shaderPack);
    }

    public boolean isFusedResolve() {
        return fusedResolve;
    }

    public void setFusedResolve(boolean fusedResolve) {
        this.fusedResolve = fusedResolve;
    }

    public boolean isHiZCulling() {
        return hiZCulling;
    }

    public void setHiZCulling(boolean hiZCulling) {
        this.hiZCulling = hiZCulling;
    }

    public float leafSolidifyDistance() {
        return leafSolidifyDistance;
    }

    public void setLeafSolidifyDistance(float leafSolidifyDistance) {
        this.leafSolidifyDistance = Float.isFinite(leafSolidifyDistance)
            ? Math.max(0.0f, leafSolidifyDistance)
            : IrisOptimizeBootstrap.DEFAULT_LEAF_SOLIDIFY_DISTANCE;
    }

    public boolean isStochasticAlpha() {
        return stochasticAlpha;
    }

    public void setStochasticAlpha(boolean stochasticAlpha) {
        this.stochasticAlpha = stochasticAlpha;
    }

    public boolean isProfileLog() {
        return profileLog;
    }

    public void setProfileLog(boolean profileLog) {
        this.profileLog = profileLog;
    }

    public boolean isSpikeLog() {
        return spikeLog;
    }

    public void setSpikeLog(boolean spikeLog) {
        this.spikeLog = spikeLog;
    }

    public boolean isHybridShadows() {
        return hybridShadows;
    }

    public void setHybridShadows(boolean hybridShadows) {
        this.hybridShadows = hybridShadows;
    }

    public boolean isClusteredLights() {
        return clusteredLights;
    }

    public void setClusteredLights(boolean clusteredLights) {
        this.clusteredLights = clusteredLights;
    }

    public boolean isTranslucentPass() {
        return translucentPass;
    }

    public void setTranslucentPass(boolean translucentPass) {
        this.translucentPass = translucentPass;
    }

    public boolean isLayer2Entities() {
        return layer2Entities;
    }

    public void setLayer2Entities(boolean layer2Entities) {
        this.layer2Entities = layer2Entities;
    }

    public boolean isGpuParticles() {
        return gpuParticles;
    }

    public void setGpuParticles(boolean gpuParticles) {
        this.gpuParticles = gpuParticles;
    }

    public boolean isAtmosphereClouds() {
        return atmosphereClouds;
    }

    public void setAtmosphereClouds(boolean atmosphereClouds) {
        this.atmosphereClouds = atmosphereClouds;
    }

    public boolean isTaauDrs() {
        return taauDrs;
    }

    public void setTaauDrs(boolean taauDrs) {
        this.taauDrs = taauDrs;
    }

    public boolean isVoxelClipmaps() {
        return voxelClipmaps;
    }

    public void setVoxelClipmaps(boolean voxelClipmaps) {
        this.voxelClipmaps = voxelClipmaps;
    }

    public static String normalizePackId(String packSpec) {
        if (packSpec == null || packSpec.isBlank()) {
            return "default";
        }
        String trimmed = packSpec.trim();
        String lower = trimmed.toLowerCase();
        if ("default".equals(lower) || "none".equals(lower) || "vanilla".equals(lower)) {
            return "default";
        }
        return trimmed;
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a.trim();
        }
        if (b != null && !b.isBlank()) {
            return b.trim();
        }
        return null;
    }

    private static boolean parseBoolean(String value, boolean fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return parseFlagValue(value, fallback);
    }

    private static boolean parseFlagValue(String value, boolean fallback) {
        String trimmed = value.trim();
        if ("1".equals(trimmed) || "true".equalsIgnoreCase(trimmed)) {
            return true;
        }
        if ("0".equals(trimmed) || "false".equalsIgnoreCase(trimmed)) {
            return false;
        }
        return fallback;
    }

    private static float parseDistance(String value, float fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            float parsed = Float.parseFloat(value.trim());
            if (Float.isFinite(parsed) && parsed >= 0.0f) {
                return parsed;
            }
        } catch (NumberFormatException ignored) {
        }
        return fallback;
    }
}
