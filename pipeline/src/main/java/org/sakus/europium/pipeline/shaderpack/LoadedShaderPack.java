package org.sakus.europium.pipeline.shaderpack;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable loaded shaderpack containing parsed {@link ShaderPackManifest}, entry GLSL hook sources
 * ({@code surface_shade.glsl} and {@code post_composite.glsl}), and pack-local include files.
 */
public final class LoadedShaderPack {
    private final ShaderPackManifest manifest;
    private final String sourceDescription;
    private final String surfaceShaderSource;
    private final String postShaderSource;
    private final String skyShaderSource;
    private final Map<String, String> includeFiles;

    public LoadedShaderPack(
        ShaderPackManifest manifest,
        String sourceDescription,
        String surfaceShaderSource,
        String postShaderSource,
        Map<String, String> includeFiles
    ) {
        this(manifest, sourceDescription, surfaceShaderSource, postShaderSource, null, includeFiles);
    }

    public LoadedShaderPack(
        ShaderPackManifest manifest,
        String sourceDescription,
        String surfaceShaderSource,
        String postShaderSource,
        String skyShaderSource,
        Map<String, String> includeFiles
    ) {
        this.manifest = Objects.requireNonNull(manifest, "manifest");
        this.sourceDescription = sourceDescription != null ? sourceDescription : manifest.id();
        this.surfaceShaderSource = surfaceShaderSource;
        this.postShaderSource = postShaderSource;
        this.skyShaderSource = skyShaderSource;
        this.includeFiles = includeFiles == null
            ? Map.of()
            : Collections.unmodifiableMap(new LinkedHashMap<>(includeFiles));
    }

    public ShaderPackManifest manifest() {
        return manifest;
    }

    public String sourceDescription() {
        return sourceDescription;
    }

    public boolean hasSurfaceShader() {
        return surfaceShaderSource != null && !surfaceShaderSource.isBlank();
    }

    public boolean hasPostShader() {
        return postShaderSource != null && !postShaderSource.isBlank();
    }

    public boolean hasSkyShader() {
        return skyShaderSource != null && !skyShaderSource.isBlank();
    }

    public String surfaceShaderSource() {
        return surfaceShaderSource;
    }

    public String postShaderSource() {
        return postShaderSource;
    }

    public String skyShaderSource() {
        return skyShaderSource;
    }

    public Map<String, String> includeFiles() {
        return includeFiles;
    }

    /**
     * Resolves an include path inside {@code shaderpack/<relativePath>}.
     */
    public String resolveShaderpackInclude(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return null;
        }
        String normalized = relativePath.replace('\\', '/');
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        if ("surface_shade.glsl".equals(normalized) && hasSurfaceShader()) {
            return surfaceShaderSource;
        }
        if ("post_composite.glsl".equals(normalized) && hasPostShader()) {
            return postShaderSource;
        }
        if ("sky_shade.glsl".equals(normalized) && hasSkyShader()) {
            return skyShaderSource;
        }
        String direct = includeFiles.get(normalized);
        if (direct != null) {
            return direct;
        }
        if (normalized.startsWith("shaders/")) {
            return includeFiles.get(normalized.substring("shaders/".length()));
        }
        return includeFiles.get("shaders/" + normalized);
    }

    public Map<String, String> buildResolveDefines(Map<String, String> baseDefines) {
        LinkedHashMap<String, String> merged = new LinkedHashMap<>(manifest.defines());
        if (baseDefines != null) {
            merged.putAll(baseDefines);
        }
        if (hasSurfaceShader()) {
            merged.put("IRIS_SHADERPACK_SURFACE_SHADE", "1");
            if (manifest.hdrOutput()) {
                merged.put("IRIS_SHADERPACK_HDR_OUTPUT", "1");
            }
        }
        return Collections.unmodifiableMap(merged);
    }

    public Map<String, String> buildCompositeDefines() {
        LinkedHashMap<String, String> merged = new LinkedHashMap<>(manifest.defines());
        if (hasPostShader()) {
            merged.put("IRIS_SHADERPACK_POST_COMPOSITE", "1");
        }
        return Collections.unmodifiableMap(merged);
    }

    public Map<String, String> buildSkyDefines() {
        LinkedHashMap<String, String> merged = new LinkedHashMap<>(manifest.defines());
        if (hasSkyShader()) {
            merged.put("IRIS_SHADERPACK_SKY_SHADE", "1");
        }
        return Collections.unmodifiableMap(merged);
    }
}
