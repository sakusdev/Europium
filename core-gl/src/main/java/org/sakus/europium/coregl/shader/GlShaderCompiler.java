package org.sakus.europium.coregl.shader;

import org.sakus.europium.coregl.debug.GlDebugLabels;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL41C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.opengl.KHRShaderSubgroup;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * GLSL 460 Core shader compiler with {@link GlslPreprocessor} expansion, conditional FP16 define injection
 * (SPEC M7 single-source {@code fp16_types.glsl}), full info-log error reporting, and optional {@link ProgramBinaryCache}.
 */
public final class GlShaderCompiler {
    public static final class ShaderCompilationException extends RuntimeException {
        public ShaderCompilationException(String message) {
            super(message);
        }
    }

    public record Fp16Support(boolean hasNvGpuShader5, boolean hasAmdGpuShaderHalfFloat) {
        public boolean isSupported() {
            return hasNvGpuShader5 || hasAmdGpuShaderHalfFloat;
        }

        public static Fp16Support detectFromCurrentContext() {
            GLCapabilities caps = GL.getCapabilities();
            return new Fp16Support(caps.GL_NV_gpu_shader5, caps.GL_AMD_gpu_shader_half_float);
        }
    }

    public record SubgroupSupport(boolean hasExtension, boolean computeSupported, boolean arithmeticSupported) {
        public boolean isSupported() {
            return hasExtension && computeSupported && arithmeticSupported;
        }

        public static SubgroupSupport detectFromCurrentContext() {
            GLCapabilities caps = GL.getCapabilities();
            if (!caps.GL_KHR_shader_subgroup) {
                return new SubgroupSupport(false, false, false);
            }
            int supportedStages = GL11C.glGetInteger(KHRShaderSubgroup.GL_SUBGROUP_SUPPORTED_STAGES_KHR);
            int supportedFeatures = GL11C.glGetInteger(KHRShaderSubgroup.GL_SUBGROUP_SUPPORTED_FEATURES_KHR);
            boolean compute = (supportedStages & GL43C.GL_COMPUTE_SHADER_BIT) != 0;
            boolean arithmetic = (supportedFeatures & KHRShaderSubgroup.GL_SUBGROUP_FEATURE_ARITHMETIC_BIT_KHR) != 0;
            return new SubgroupSupport(true, compute, arithmetic);
        }
    }

    private final GlslPreprocessor preprocessor;

    public GlShaderCompiler(GlslPreprocessor preprocessor) {
        this.preprocessor = Objects.requireNonNull(preprocessor, "preprocessor");
    }

    public static GlShaderCompiler forIncludeDirectories(Path... includeRoots) {
        return new GlShaderCompiler(GlslPreprocessor.forDirectories(includeRoots));
    }

    public int compileCompute(String rootPath, String source) throws IOException {
        return compileCompute(rootPath, source, Collections.emptyMap(), false);
    }

    public int compileCompute(
        String rootPath,
        String source,
        Map<String, String> defines,
        boolean requestFp16
    ) throws IOException {
        return compileCompute(rootPath, source, defines, requestFp16, false);
    }

    public int compileCompute(
        String rootPath,
        String source,
        Map<String, String> defines,
        boolean requestFp16,
        boolean requestSubgroup
    ) throws IOException {
        Fp16Support fp16 = requestFp16 ? Fp16Support.detectFromCurrentContext() : new Fp16Support(false, false);
        SubgroupSupport subgroup = requestSubgroup
            ? SubgroupSupport.detectFromCurrentContext()
            : new SubgroupSupport(false, false, false);
        Map<String, String> effectiveDefines = buildEffectiveDefines(
            defines,
            requestFp16,
            fp16,
            requestSubgroup,
            subgroup
        );
        String expanded = preprocessor.preprocess(rootPath, source);
        String finalSource = injectDefinesAfterVersion(expanded, effectiveDefines);
        return linkComputeProgram(rootPath, finalSource);
    }

    public int compileComputeCached(
        ProgramBinaryCache cache,
        String rootPath,
        String source,
        Map<String, String> defines,
        boolean requestFp16
    ) throws IOException {
        return compileComputeCached(cache, rootPath, source, defines, requestFp16, false);
    }

    public int compileComputeCached(
        ProgramBinaryCache cache,
        String rootPath,
        String source,
        Map<String, String> defines,
        boolean requestFp16,
        boolean requestSubgroup
    ) throws IOException {
        Objects.requireNonNull(cache, "cache");
        Fp16Support fp16 = requestFp16 ? Fp16Support.detectFromCurrentContext() : new Fp16Support(false, false);
        SubgroupSupport subgroup = requestSubgroup
            ? SubgroupSupport.detectFromCurrentContext()
            : new SubgroupSupport(false, false, false);
        Map<String, String> effectiveDefines = buildEffectiveDefines(
            defines,
            requestFp16,
            fp16,
            requestSubgroup,
            subgroup
        );
        String expanded = preprocessor.preprocess(rootPath, source);
        String finalSource = injectDefinesAfterVersion(expanded, effectiveDefines);
        String key = ProgramBinaryCache.computeCacheKeyForCurrentContext(List.of(finalSource), effectiveDefines);

        int cached = cache.tryLoad(key);
        if (cached != 0) {
            GlDebugLabels.labelProgram(cached, rootPath);
            return cached;
        }
        int program = linkComputeProgram(rootPath, finalSource);
        cache.save(key, program);
        return program;
    }

    public int compileGraphics(
        String vertPath,
        String vertSource,
        String fragPath,
        String fragSource
    ) throws IOException {
        return compileGraphics(vertPath, vertSource, fragPath, fragSource, Collections.emptyMap(), false);
    }

    public int compileGraphics(
        String vertPath,
        String vertSource,
        String fragPath,
        String fragSource,
        Map<String, String> defines,
        boolean requestFp16
    ) throws IOException {
        Fp16Support fp16 = requestFp16 ? Fp16Support.detectFromCurrentContext() : new Fp16Support(false, false);
        Map<String, String> effectiveDefines = buildEffectiveDefines(defines, requestFp16, fp16);
        String vertExpanded = preprocessor.preprocess(vertPath, vertSource);
        String fragExpanded = preprocessor.preprocess(fragPath, fragSource);
        String vertFinal = injectDefinesAfterVersion(vertExpanded, effectiveDefines);
        String fragFinal = injectDefinesAfterVersion(fragExpanded, effectiveDefines);
        return linkGraphicsProgram(vertPath, vertFinal, fragPath, fragFinal);
    }

    public int compileGraphicsCached(
        ProgramBinaryCache cache,
        String vertPath,
        String vertSource,
        String fragPath,
        String fragSource,
        Map<String, String> defines,
        boolean requestFp16
    ) throws IOException {
        Objects.requireNonNull(cache, "cache");
        Fp16Support fp16 = requestFp16 ? Fp16Support.detectFromCurrentContext() : new Fp16Support(false, false);
        Map<String, String> effectiveDefines = buildEffectiveDefines(defines, requestFp16, fp16);
        String vertExpanded = preprocessor.preprocess(vertPath, vertSource);
        String fragExpanded = preprocessor.preprocess(fragPath, fragSource);
        String vertFinal = injectDefinesAfterVersion(vertExpanded, effectiveDefines);
        String fragFinal = injectDefinesAfterVersion(fragExpanded, effectiveDefines);
        String key = ProgramBinaryCache.computeCacheKeyForCurrentContext(
            List.of(vertFinal, fragFinal),
            effectiveDefines
        );

        int cached = cache.tryLoad(key);
        if (cached != 0) {
            GlDebugLabels.labelProgram(cached, vertPath + "+" + fragPath);
            return cached;
        }
        int program = linkGraphicsProgram(vertPath, vertFinal, fragPath, fragFinal);
        cache.save(key, program);
        return program;
    }

    public static Map<String, String> buildEffectiveDefines(
        Map<String, String> userDefines,
        boolean requestFp16,
        Fp16Support fp16Support
    ) {
        return buildEffectiveDefines(userDefines, requestFp16, fp16Support, false, null);
    }

    public static Map<String, String> buildEffectiveDefines(
        Map<String, String> userDefines,
        boolean requestFp16,
        Fp16Support fp16Support,
        boolean requestSubgroup,
        SubgroupSupport subgroupSupport
    ) {
        TreeMap<String, String> merged = new TreeMap<>();
        if (userDefines != null) {
            merged.putAll(userDefines);
        }
        if (requestFp16 && fp16Support != null && fp16Support.isSupported()) {
            merged.put("USE_FP16", "1");
            if (fp16Support.hasNvGpuShader5()) {
                merged.put("HAS_NV_GPU_SHADER5", "1");
            } else if (fp16Support.hasAmdGpuShaderHalfFloat()) {
                merged.put("HAS_AMD_GPU_SHADER_HALF_FLOAT", "1");
            }
        }
        if (requestSubgroup && subgroupSupport != null && subgroupSupport.isSupported()) {
            merged.put("USE_SUBGROUP", "1");
        }
        return merged;
    }

    public static String injectDefinesAfterVersion(String source, Map<String, String> defines) {
        if (defines == null || defines.isEmpty()) {
            return source;
        }
        StringBuilder defineBlock = new StringBuilder();
        for (Map.Entry<String, String> entry : defines.entrySet()) {
            defineBlock.append("#define ").append(entry.getKey());
            String val = entry.getValue();
            if (val != null && !val.isEmpty()) {
                defineBlock.append(' ').append(val);
            }
            defineBlock.append('\n');
        }

        String[] lines = source.split("\\r?\\n", -1);
        int versionIdx = -1;
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.startsWith("#version")) {
                versionIdx = i;
                break;
            }
        }
        StringBuilder out = new StringBuilder(source.length() + defineBlock.length() + 16);
        if (versionIdx < 0) {
            out.append(defineBlock);
            out.append(source);
            return out.toString();
        }
        for (int i = 0; i < lines.length; i++) {
            out.append(lines[i]);
            if (i < lines.length - 1) {
                out.append('\n');
            }
            if (i == versionIdx) {
                if (i == lines.length - 1) {
                    out.append('\n');
                }
                out.append(defineBlock);
            }
        }
        return out.toString();
    }

    private static int linkComputeProgram(String compPath, String compSource) {
        int compShader = compileShaderStage(GL43C.GL_COMPUTE_SHADER, compPath, compSource);
        int program = GL20C.glCreateProgram();
        if (program == 0) {
            GL20C.glDeleteShader(compShader);
            throw new ShaderCompilationException("glCreateProgram returned 0 for compute shader " + compPath);
        }
        try {
            GL41C.glProgramParameteri(program, GL41C.GL_PROGRAM_BINARY_RETRIEVABLE_HINT, GL11C.GL_TRUE);
            GL20C.glAttachShader(program, compShader);
            GL20C.glLinkProgram(program);
            if (GL20C.glGetProgrami(program, GL20C.GL_LINK_STATUS) != GL11C.GL_TRUE) {
                String log = GL20C.glGetProgramInfoLog(program);
                throw new ShaderCompilationException(
                    "Compute program link failed (" + compPath + "):\n" + log
                );
            }
            GL20C.glDetachShader(program, compShader);
            GL20C.glDeleteShader(compShader);
            GlDebugLabels.labelProgram(program, compPath);
            int result = program;
            program = 0;
            return result;
        } finally {
            if (program != 0) {
                GL20C.glDetachShader(program, compShader);
                GL20C.glDeleteShader(compShader);
                GL20C.glDeleteProgram(program);
            }
        }
    }

    private static int linkGraphicsProgram(
        String vertPath,
        String vertSource,
        String fragPath,
        String fragSource
    ) {
        int vertShader = compileShaderStage(GL20C.GL_VERTEX_SHADER, vertPath, vertSource);
        int fragShader;
        try {
            fragShader = compileShaderStage(GL20C.GL_FRAGMENT_SHADER, fragPath, fragSource);
        } catch (RuntimeException ex) {
            GL20C.glDeleteShader(vertShader);
            throw ex;
        }

        int program = GL20C.glCreateProgram();
        if (program == 0) {
            GL20C.glDeleteShader(vertShader);
            GL20C.glDeleteShader(fragShader);
            throw new ShaderCompilationException("glCreateProgram returned 0 for " + vertPath + " / " + fragPath);
        }
        try {
            GL41C.glProgramParameteri(program, GL41C.GL_PROGRAM_BINARY_RETRIEVABLE_HINT, GL11C.GL_TRUE);
            GL20C.glAttachShader(program, vertShader);
            GL20C.glAttachShader(program, fragShader);
            GL20C.glLinkProgram(program);
            if (GL20C.glGetProgrami(program, GL20C.GL_LINK_STATUS) != GL11C.GL_TRUE) {
                String log = GL20C.glGetProgramInfoLog(program);
                throw new ShaderCompilationException(
                    "Graphics program link failed (" + vertPath + ", " + fragPath + "):\n" + log
                );
            }
            GL20C.glDetachShader(program, vertShader);
            GL20C.glDetachShader(program, fragShader);
            GL20C.glDeleteShader(vertShader);
            GL20C.glDeleteShader(fragShader);
            GlDebugLabels.labelProgram(program, vertPath + "+" + fragPath);
            int result = program;
            program = 0;
            return result;
        } finally {
            if (program != 0) {
                GL20C.glDetachShader(program, vertShader);
                GL20C.glDetachShader(program, fragShader);
                GL20C.glDeleteShader(vertShader);
                GL20C.glDeleteShader(fragShader);
                GL20C.glDeleteProgram(program);
            }
        }
    }

    private static int compileShaderStage(int stage, String label, String source) {
        int shader = GL20C.glCreateShader(stage);
        if (shader == 0) {
            throw new ShaderCompilationException("glCreateShader returned 0 for " + label);
        }
        GL20C.glShaderSource(shader, source);
        GL20C.glCompileShader(shader);
        if (GL20C.glGetShaderi(shader, GL20C.GL_COMPILE_STATUS) != GL11C.GL_TRUE) {
            String log = GL20C.glGetShaderInfoLog(shader);
            GL20C.glDeleteShader(shader);
            throw new ShaderCompilationException(
                "GLSL compile failed (" + label + "):\n" + log
            );
        }
        return shader;
    }
}
