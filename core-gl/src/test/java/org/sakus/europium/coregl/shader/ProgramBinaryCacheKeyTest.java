package org.sakus.europium.coregl.shader;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ProgramBinaryCacheKeyTest {

    @Test
    void cacheKeyIsDeterministicOrderIndependentForDefinesAndSensitiveToDriver() {
        Map<String, String> definesA = new LinkedHashMap<>();
        definesA.put("USE_FP16", "1");
        definesA.put("TILE_SIZE", "8");

        Map<String, String> definesB = new LinkedHashMap<>();
        definesB.put("TILE_SIZE", "8");
        definesB.put("USE_FP16", "1");

        List<String> sources = List.of("#version 460 core\nvoid main() {}\n");

        String keyA = ProgramBinaryCache.computeCacheKey(sources, definesA, "Vendor", "GPU", "4.6.0");
        String keyB = ProgramBinaryCache.computeCacheKey(sources, definesB, "Vendor", "GPU", "4.6.0");
        assertEquals(64, keyA.length());
        assertEquals(keyA, keyB);

        String diffDriver = ProgramBinaryCache.computeCacheKey(sources, definesA, "Vendor", "GPU2", "4.6.0");
        String diffSource = ProgramBinaryCache.computeCacheKey(
            List.of("#version 460 core\nvoid main() { int x = 1; }\n"),
            definesA,
            "Vendor",
            "GPU",
            "4.6.0"
        );
        String diffBoundary1 = ProgramBinaryCache.computeCacheKey(List.of("a", "bc"), Map.of(), "V", "R", "1");
        String diffBoundary2 = ProgramBinaryCache.computeCacheKey(List.of("ab", "c"), Map.of(), "V", "R", "1");
        String diffGlslVerA = ProgramBinaryCache.computeCacheKey(sources, definesA, "Vendor", "GPU", "4.6.0", "4.60");
        String diffGlslVerB = ProgramBinaryCache.computeCacheKey(sources, definesA, "Vendor", "GPU", "4.6.0", "4.60.1");

        assertEquals(2, ProgramBinaryCache.FILE_VERSION);
        assertNotEquals(keyA, diffDriver);
        assertNotEquals(keyA, diffSource);
        assertNotEquals(diffBoundary1, diffBoundary2);
        assertNotEquals(diffGlslVerA, diffGlslVerB);
    }

    @Test
    void injectsDefinesImmediatelyAfterVersionDirective() {
        String src = "#version 460 core\nlayout(local_size_x = 1) in;\nvoid main() {}\n";
        Map<String, String> defines = GlShaderCompiler.buildEffectiveDefines(
            Map.of("CUSTOM_FLAG", "42"),
            true,
            new GlShaderCompiler.Fp16Support(true, false)
        );
        String result = GlShaderCompiler.injectDefinesAfterVersion(src, defines);
        String[] lines = result.split("\\r?\\n");
        assertEquals("#version 460 core", lines[0]);
        assertTrue(result.contains("#define USE_FP16 1"));
        assertTrue(result.contains("#define HAS_NV_GPU_SHADER5 1"));
        assertTrue(result.contains("#define CUSTOM_FLAG 42"));
    }

    @Test
    void injectsSubgroupDefineOnlyWhenRequestedAndSupported() {
        String src = "#version 460 core\n#ifdef USE_SUBGROUP\n#extension GL_KHR_shader_subgroup_arithmetic : enable\n#endif\nvoid main() {}\n";

        Map<String, String> supportedDefines = GlShaderCompiler.buildEffectiveDefines(
            Map.of(),
            false,
            new GlShaderCompiler.Fp16Support(false, false),
            true,
            new GlShaderCompiler.SubgroupSupport(true, true, true)
        );
        String withSubgroup = GlShaderCompiler.injectDefinesAfterVersion(src, supportedDefines);
        String[] lines = withSubgroup.split("\\r?\\n");
        assertEquals("#version 460 core", lines[0]);
        assertEquals("#define USE_SUBGROUP 1", lines[1]);

        Map<String, String> unsupportedDefines = GlShaderCompiler.buildEffectiveDefines(
            Map.of(),
            false,
            new GlShaderCompiler.Fp16Support(false, false),
            true,
            new GlShaderCompiler.SubgroupSupport(true, false, true)
        );
        assertFalse(unsupportedDefines.containsKey("USE_SUBGROUP"));
    }
}
