package com.irisoptimize.tools;

import com.irisoptimize.coregl.shader.GlslPreprocessor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/**
 * CLI entrypoint invoked by Gradle {@code validateShaders} to expand {@code #include}s via
 * {@link GlslPreprocessor} into {@code build/validated-shaders/}.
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
        System.out.println("Preprocessed " + stageShaders.size() + " stage shader(s) into " + outputDir);
    }

    private static boolean isStageShader(Path path) {
        String name = path.getFileName().toString();
        return name.endsWith(".vert") || name.endsWith(".frag") || name.endsWith(".comp");
    }
}
