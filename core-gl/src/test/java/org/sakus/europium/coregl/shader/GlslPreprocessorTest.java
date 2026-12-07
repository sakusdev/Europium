package org.sakus.europium.coregl.shader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class GlslPreprocessorTest {

    @Test
    void expandsNestedIncludesAndRespectsPragmaOnce(@TempDir Path dir) throws IOException {
        Path includeDir = dir.resolve("include");
        Files.createDirectories(includeDir);

        Files.writeString(includeDir.resolve("types.glsl"), "#pragma once\n#define MY_CONST 42\n");
        Files.writeString(includeDir.resolve("helpers.glsl"), "#include \"types.glsl\"\nint getVal() { return MY_CONST; }\n");
        Path entry = dir.resolve("test.comp");
        Files.writeString(entry, "#version 460 core\n#include \"include/types.glsl\"\n#include \"include/helpers.glsl\"\nvoid main() {}\n");

        GlslPreprocessor preprocessor = GlslPreprocessor.forDirectories(dir, includeDir);
        String expanded = preprocessor.preprocessFile(entry);

        assertTrue(expanded.startsWith("#version 460 core"));
        assertTrue(expanded.contains("int getVal() { return MY_CONST; }"));
        // #pragma once ensures MY_CONST is only emitted once
        assertEquals(expanded.indexOf("#define MY_CONST 42"), expanded.lastIndexOf("#define MY_CONST 42"));
    }

    @Test
    void detectsCircularIncludes(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("a.glsl"), "#include \"b.glsl\"\n");
        Files.writeString(dir.resolve("b.glsl"), "#include \"a.glsl\"\n");
        GlslPreprocessor preprocessor = GlslPreprocessor.forDirectories(dir);

        assertThrows(IllegalStateException.class, () -> preprocessor.preprocessFile(dir.resolve("a.glsl")));
    }

    @Test
    void failsOnMissingInclude(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("main.vert"), "#version 460 core\n#include \"missing.glsl\"\n");
        GlslPreprocessor preprocessor = GlslPreprocessor.forDirectories(dir);

        assertThrows(IOException.class, () -> preprocessor.preprocessFile(dir.resolve("main.vert")));
    }
}
