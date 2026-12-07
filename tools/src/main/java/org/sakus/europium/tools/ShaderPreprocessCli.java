package org.sakus.europium.tools;

import org.sakus.europium.coregl.shader.GlShaderCompiler;
import org.sakus.europium.coregl.shader.GlslPreprocessor;
import org.sakus.europium.pipeline.shaderpack.LoadedShaderPack;
import org.sakus.europium.pipeline.shaderpack.ShaderPackLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * CLI entrypoint invoked by Gradle {@code validateShaders} to expand {@code #include}s via
 * {@link GlslPreprocessor} into {@code build/validated-shaders/}, including all bundled shaderpacks.
 */
public final class ShaderPreprocessCli {
    private ShaderPreprocessCli() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 2) {
            System.err.println("Usage: ShaderPreprocessCli <shaderSourceDir> <outputDir>");
            System.exit(2);
        }

        Path sourceDir = Path.of(args[0]).toAbsolutePath().normalize();
        Path outputDir = Path.of(args[1]).toAbsolutePath().normalize();
        Path includeDir = sourceDir.resolve("include");
        GlslPreprocessor preprocessor = Files.isDirectory(includeDir)
            ? GlslPreprocessor.forDirectories(sourceDir, includeDir)
            : GlslPreprocessor.forDirectories(sourceDir);

        Files.createDirectories(outputDir);

        List<Path> stageShaders;
        try (Stream<Path> walk = Files.walk(sourceDir)) {
            stageShaders = walk
                .filter(Files::isRegularFile)
                .filter(ShaderPreprocessCli::isStageShader)
                .sorted()
                .toList();
        }

        for (Path src : stageShaders) {
            Path rel = sourceDir.relativize(src);
            Path dst = outputDir.resolve(rel);
            Files.createDirectories(dst.getParent());
            String expanded = preprocessor.preprocessFile(src);
            Files.writeString(dst, expanded, StandardCharsets.UTF_8);
        }

        int packStages = preprocessShaderPacks(sourceDir, includeDir, outputDir);
        System.out.println(
            "Preprocessed " + stageShaders.size() + " stage shader(s) and "
                + packStages + " shaderpack stage variant(s) into " + outputDir
        );
    }

    private static int preprocessShaderPacks(
        Path sourceDir,
        Path includeDir,
        Path outputDir
    ) throws IOException {
        Path packsRoot = sourceDir.getParent().resolve("shaderpacks");
        if (!Files.isDirectory(packsRoot)) {
            return 0;
        }
        List<Path> packDirs;
        try (Stream<Path> children = Files.list(packsRoot)) {
            packDirs = children
                .filter(Files::isDirectory)
                .filter(p -> Files.isRegularFile(p.resolve(ShaderPackLoader.MANIFEST_FILE)))
                .sorted()
                .toList();
        }
        if (packDirs.isEmpty()) {
            return 0;
        }

        Path resolveTemplate = sourceDir.resolve("resolve/resolve_mvp.comp");
        Path resolveDirectTemplate = sourceDir.resolve("resolve/resolve_direct.frag");
        Path compositeTemplate = sourceDir.resolve("composite/composite_to_vanilla.frag");
        Path skyLutTemplate = sourceDir.resolve("atmosphere/sky_lut.comp");
        Path cloudsTemplate = sourceDir.resolve("atmosphere/volumetric_clouds.comp");
        String resolveSrc = Files.readString(resolveTemplate, StandardCharsets.UTF_8);
        String resolveDirectSrc = Files.readString(resolveDirectTemplate, StandardCharsets.UTF_8);
        String compositeSrc = Files.readString(compositeTemplate, StandardCharsets.UTF_8);
        String skyLutSrc = Files.readString(skyLutTemplate, StandardCharsets.UTF_8);
        String cloudsSrc = Files.readString(cloudsTemplate, StandardCharsets.UTF_8);

        int count = 0;
        for (Path packDir : packDirs) {
            LoadedShaderPack pack = ShaderPackLoader.loadFromDirectory(packDir);
            String packId = pack.manifest().id();
            GlslPreprocessor packPreproc = createPackPreprocessor(sourceDir, includeDir, pack);

            if (pack.hasSurfaceShader()) {
                Map<String, String> resolveDefines = pack.buildResolveDefines(Collections.emptyMap());
                String expandedResolve = packPreproc.preprocess(resolveTemplate.toString(), resolveSrc);
                String finalResolve = GlShaderCompiler.injectDefinesAfterVersion(
                    expandedResolve,
                    resolveDefines
                );
                Path dstResolve = outputDir.resolve("shaderpacks").resolve(packId).resolve("resolve_mvp.comp");
                Files.createDirectories(dstResolve.getParent());
                Files.writeString(dstResolve, finalResolve, StandardCharsets.UTF_8);
                count++;

                if (!pack.hasPostShader() && !pack.hasSkyShader()) {
                    String expandedDirect = packPreproc.preprocess(resolveDirectTemplate.toString(), resolveDirectSrc);
                    String finalDirect = GlShaderCompiler.injectDefinesAfterVersion(
                        expandedDirect,
                        resolveDefines
                    );
                    Path dstDirect = outputDir.resolve("shaderpacks").resolve(packId).resolve("resolve_direct.frag");
                    Files.createDirectories(dstDirect.getParent());
                    Files.writeString(dstDirect, finalDirect, StandardCharsets.UTF_8);
                    count++;
                }
            }

            if (pack.hasPostShader()) {
                String expandedComposite = packPreproc.preprocess(compositeTemplate.toString(), compositeSrc);
                String finalComposite = GlShaderCompiler.injectDefinesAfterVersion(
                    expandedComposite,
                    pack.buildCompositeDefines()
                );
                Path dstComposite = outputDir.resolve("shaderpacks").resolve(packId).resolve("composite_to_vanilla.frag");
                Files.createDirectories(dstComposite.getParent());
                Files.writeString(dstComposite, finalComposite, StandardCharsets.UTF_8);
                count++;
            }

            if (pack.hasSkyShader()) {
                Map<String, String> skyDefines = pack.buildSkyDefines();
                String expandedSkyLut = packPreproc.preprocess(skyLutTemplate.toString(), skyLutSrc);
                String finalSkyLut = GlShaderCompiler.injectDefinesAfterVersion(expandedSkyLut, skyDefines);
                Path dstSkyLut = outputDir.resolve("shaderpacks").resolve(packId).resolve("sky_lut.comp");
                Files.createDirectories(dstSkyLut.getParent());
                Files.writeString(dstSkyLut, finalSkyLut, StandardCharsets.UTF_8);
                count++;

                String expandedClouds = packPreproc.preprocess(cloudsTemplate.toString(), cloudsSrc);
                String finalClouds = GlShaderCompiler.injectDefinesAfterVersion(expandedClouds, skyDefines);
                Path dstClouds = outputDir.resolve("shaderpacks").resolve(packId).resolve("volumetric_clouds.comp");
                Files.createDirectories(dstClouds.getParent());
                Files.writeString(dstClouds, finalClouds, StandardCharsets.UTF_8);
                count++;
            }
        }
        return count;
    }

    private static GlslPreprocessor createPackPreprocessor(
        Path sourceDir,
        Path includeDir,
        LoadedShaderPack pack
    ) {
        return new GlslPreprocessor((currentFile, includePath) -> {
            String normalized = includePath.replace('\\', '/');
            if (normalized.startsWith("shaderpack/")) {
                String sub = normalized.substring("shaderpack/".length());
                String content = pack.resolveShaderpackInclude(sub);
                if (content != null) {
                    return new GlslPreprocessor.ResolvedInclude("shaderpack/" + sub, content);
                }
            } else if (currentFile != null && currentFile.startsWith("shaderpack/")) {
                String trimmed = normalized.startsWith("/") ? normalized.substring(1) : normalized;
                String content = pack.resolveShaderpackInclude(trimmed);
                if (content != null) {
                    return new GlslPreprocessor.ResolvedInclude("shaderpack/" + trimmed, content);
                }
            }
            if (currentFile != null && !currentFile.isEmpty() && !currentFile.startsWith("shaderpack/")) {
                Path parent = Path.of(currentFile).toAbsolutePath().normalize().getParent();
                if (parent != null) {
                    Path rel = parent.resolve(normalized).normalize();
                    if (Files.isRegularFile(rel)) {
                        return new GlslPreprocessor.ResolvedInclude(
                            rel.toString().replace('\\', '/'),
                            Files.readString(rel, StandardCharsets.UTF_8)
                        );
                    }
                }
            }
            for (Path root : new Path[]{sourceDir, includeDir}) {
                if (root != null && Files.isDirectory(root)) {
                    Path candidate = root.resolve(normalized).normalize();
                    if (Files.isRegularFile(candidate)) {
                        return new GlslPreprocessor.ResolvedInclude(
                            candidate.toString().replace('\\', '/'),
                            Files.readString(candidate, StandardCharsets.UTF_8)
                        );
                    }
                }
            }
            return null;
        });
    }

    private static boolean isStageShader(Path path) {
        String name = path.getFileName().toString();
        return name.endsWith(".vert") || name.endsWith(".frag") || name.endsWith(".comp");
    }
}
