package org.sakus.europium.pipeline.shaderpack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class ShaderPackLoaderTest {

    @Test
    void parsesValidManifestAndRejectsTraversalOrInvalidSchema() throws Exception {
        String validJson = """
            {
              "schemaVersion": 1,
              "id": "demo-pack",
              "name": "Demo Pack",
              "version": "2.0",
              "author": "Tester",
              "license": "MIT",
              "upstreamUrl": "https://example.com/demo",
              "surfaceShader": "shaders/surface_shade.glsl",
              "postShader": "shaders/post_composite.glsl",
              "skyShader": "shaders/sky_shade.glsl",
              "hdrOutput": true,
              "defines": {
                "TONEMAP_MODE": 2,
                "USE_BLOOM": true,
                "GRADE_GAIN": 1.15
              }
            }
            """;

        ShaderPackManifest manifest = ShaderPackManifest.parseJson(validJson);
        assertEquals(1, manifest.schemaVersion());
        assertEquals("demo-pack", manifest.id());
        assertEquals("Demo Pack", manifest.name());
        assertEquals("shaders/sky_shade.glsl", manifest.skyShader());
        assertTrue(manifest.hdrOutput());
        assertEquals("2", manifest.defines().get("TONEMAP_MODE"));
        assertEquals("1", manifest.defines().get("USE_BLOOM"));
        assertEquals("1.15", manifest.defines().get("GRADE_GAIN"));

        String badPath = """
            {
              "schemaVersion": 1,
              "id": "bad",
              "name": "Bad",
              "surfaceShader": "../secret.glsl"
            }
            """;
        assertThrows(IOException.class, () -> ShaderPackManifest.parseJson(badPath));
        assertThrows(IOException.class, () -> ShaderPackManifest.parseJson("{ not-json }"));
        assertThrows(IOException.class, () -> ShaderPackManifest.parseJson("{\"schemaVersion\":99,\"id\":\"x\",\"name\":\"y\"}"));
    }

    @Test
    void loadsDirectoryAndWrappedZipPacksAndResolvesBySearchOrder(@TempDir Path tempDir) throws Exception {
        Path packsDir = tempDir.resolve("shaderpacks");
        Path dirPack = packsDir.resolve("my-pack");
        Files.createDirectories(dirPack.resolve("shaders/lib"));
        Files.writeString(dirPack.resolve("pipeline.json"), """
            {
              "schemaVersion": 1,
              "id": "my-pack",
              "name": "My Dir Pack",
              "surfaceShader": "shaders/surface_shade.glsl",
              "postShader": "shaders/post_composite.glsl",
              "skyShader": "shaders/sky_shade.glsl",
              "defines": { "MY_DEF": 7 }
            }
            """, StandardCharsets.UTF_8);
        Files.writeString(dirPack.resolve("shaders/surface_shade.glsl"), "#include \"lib/helper.glsl\"\n", StandardCharsets.UTF_8);
        Files.writeString(dirPack.resolve("shaders/lib/helper.glsl"), "// helper\n", StandardCharsets.UTF_8);
        Files.writeString(dirPack.resolve("shaders/post_composite.glsl"), "// post\n", StandardCharsets.UTF_8);
        Files.writeString(dirPack.resolve("shaders/sky_shade.glsl"), "// sky\n", StandardCharsets.UTF_8);

        LoadedShaderPack loadedDir = ShaderPackLoader.loadFromDirectory(dirPack);
        assertTrue(loadedDir.hasSurfaceShader());
        assertTrue(loadedDir.hasPostShader());
        assertTrue(loadedDir.hasSkyShader());
        assertNotNull(loadedDir.resolveShaderpackInclude("lib/helper.glsl"));
        assertEquals("// sky\n", loadedDir.resolveShaderpackInclude("sky_shade.glsl"));
        Map<String, String> resolveDefines = loadedDir.buildResolveDefines(Map.of("SINGLE_BUCKET_ID", "0"));
        assertEquals("1", resolveDefines.get("IRIS_SHADERPACK_SURFACE_SHADE"));
        assertEquals("1", resolveDefines.get("IRIS_SHADERPACK_HDR_OUTPUT"));
        assertEquals("7", resolveDefines.get("MY_DEF"));
        assertEquals("0", resolveDefines.get("SINGLE_BUCKET_ID"));
        assertEquals("1", loadedDir.buildCompositeDefines().get("IRIS_SHADERPACK_POST_COMPOSITE"));
        assertEquals("1", loadedDir.buildSkyDefines().get("IRIS_SHADERPACK_SKY_SHADE"));

        LoadedShaderPack classpathPack = ShaderPackLoader.resolvePack("makeup-ultra-fast", List.of(), getClass().getClassLoader());
        assertNotNull(classpathPack);
        assertTrue(classpathPack.hasSkyShader(), "Built-in makeup-ultra-fast should include skyShader");

        // Wrapped zip archive (zip-pack/pipeline.json + zip-pack/shaders/...)
        Path zipPath = packsDir.resolve("zipped-pack.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipPath), StandardCharsets.UTF_8)) {
            zos.putNextEntry(new ZipEntry("wrapped-root/pipeline.json"));
            zos.write("""
                {
                  "schemaVersion": 1,
                  "id": "zipped-pack",
                  "name": "Zipped Pack",
                  "postShader": "shaders/post_composite.glsl"
                }
                """.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry("wrapped-root/shaders/post_composite.glsl"));
            zos.write("// zipped post\n".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }

        assertNull(ShaderPackLoader.resolvePack("default", List.of(packsDir), getClass().getClassLoader()));
        LoadedShaderPack resolvedDir = ShaderPackLoader.resolvePack("my-pack", List.of(packsDir), getClass().getClassLoader());
        assertEquals("my-pack", resolvedDir.manifest().id());

        LoadedShaderPack resolvedZip = ShaderPackLoader.resolvePack("zipped-pack", List.of(packsDir), getClass().getClassLoader());
        assertEquals("zipped-pack", resolvedZip.manifest().id());
        assertFalse(resolvedZip.hasSurfaceShader());
        assertTrue(resolvedZip.hasPostShader());

        List<String> available = ShaderPackLoader.listAvailablePackIds(List.of(packsDir), getClass().getClassLoader());
        assertTrue(available.contains("my-pack"));
        assertTrue(available.contains("zipped-pack"));
        assertTrue(available.containsAll(ShaderPackLoader.BUILTIN_OSS_PACK_IDS));
    }
}
