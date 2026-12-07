package org.sakus.europium.tools;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * CLI entrypoint invoked by Gradle {@code lintShaders} to enforce C4 sampler array constant indexing.
 */
public final class GlslSamplerArrayLinterCli {
    private GlslSamplerArrayLinterCli() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length == 0) {
            System.err.println("Usage: GlslSamplerArrayLinterCli <shaderDir> [<shaderDir2> ...]");
            System.exit(2);
        }

        int filesChecked = 0;
        List<GlslSamplerArrayLinter.LintViolation> allViolations = new ArrayList<>();

        for (String arg : args) {
            Path dir = Path.of(arg).toAbsolutePath().normalize();
            if (!Files.exists(dir)) {
                continue;
            }
            List<Path> files;
            try (Stream<Path> walk = Files.walk(dir)) {
                files = walk
                    .filter(Files::isRegularFile)
                    .filter(GlslSamplerArrayLinterCli::isShaderFile)
                    .sorted()
                    .toList();
            }
            for (Path file : files) {
                filesChecked++;
                allViolations.addAll(GlslSamplerArrayLinter.lintFile(file));
            }
        }

        if (!allViolations.isEmpty()) {
            for (GlslSamplerArrayLinter.LintViolation v : allViolations) {
                System.err.println(v.format());
            }
            System.exit(1);
        }
        System.out.println("C4 GLSL sampler-array lint PASSED across " + filesChecked + " shader file(s).");
    }

    private static boolean isShaderFile(Path path) {
        String name = path.getFileName().toString();
        return name.endsWith(".glsl")
            || name.endsWith(".vert")
            || name.endsWith(".frag")
            || name.endsWith(".comp");
    }
}
