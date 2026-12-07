package org.sakus.europium.tools;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GlslSamplerArrayLinterTest {

    @Test
    void allowsConstantSwitchIndexingAndIgnoresComments() {
        String validShader = """
            #version 460 core
            layout(binding = 0) uniform sampler2DArray u_Bucket[5];
            // Commented out invalid example: u_Bucket[bucketID]
            /* Multi-line comment:
               vec4 bad = textureLod(u_Bucket[i], uv, 0.0);
            */
            vec4 sampleConstant(uint bucketID, vec3 uvw) {
                switch (bucketID) {
                    case 0u: return textureLod(u_Bucket[0], uvw, 0.0);
                    case 1u: return textureLod(u_Bucket[1u], uvw, 0.0);
                    case 2u: return textureLod(u_Bucket[0x2], uvw, 0.0);
                    case 3u: return textureLod(u_Bucket[3U], uvw, 0.0);
                    default: return textureLod(u_Bucket[4], uvw, 0.0);
                }
            }
            """;

        List<GlslSamplerArrayLinter.LintViolation> violations =
            GlslSamplerArrayLinter.lint("valid_switch.comp", validShader);
        assertTrue(violations.isEmpty(), () -> "Expected 0 violations, got: " + violations);
    }

    @Test
    void rejectsDynamicVariableAndExpressionIndexing() {
        String invalidShader = """
            #version 460 core
            layout(binding = 0) uniform sampler2DArray u_Bucket[5];
            layout(binding = 5) uniform usampler2D u_Extra[2];

            vec4 sampleBad(uint bucketID, int i, vec3 uvw) {
                vec4 a = textureLod(u_Bucket[bucketID], uvw, 0.0);
                vec4 b = textureLod(u_Bucket[i + 1], uvw, 0.0);
                uvec4 c = texelFetch(u_Extra[i], ivec2(0), 0);
                return a + b + vec4(c);
            }
            """;

        List<GlslSamplerArrayLinter.LintViolation> violations =
            GlslSamplerArrayLinter.lint("invalid_dynamic.comp", invalidShader);
        assertEquals(3, violations.size());
        assertEquals("u_Bucket", violations.get(0).samplerIdent());
        assertEquals("bucketID", violations.get(0).indexExpression());
        assertEquals(6, violations.get(0).line());
        assertEquals("i + 1", violations.get(1).indexExpression());
        assertEquals(7, violations.get(1).line());
        assertEquals("u_Extra", violations.get(2).samplerIdent());
        assertEquals("i", violations.get(2).indexExpression());
        assertEquals(8, violations.get(2).line());
    }

    @Test
    void referenceResolveBucketSwitchShaderPassesLint() throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/shaders/resolve/resolve_bucket_switch.comp")) {
            assertNotNull(in, "resolve_bucket_switch.comp must be on classpath from :shader-spec");
            String src = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            List<GlslSamplerArrayLinter.LintViolation> violations =
                GlslSamplerArrayLinter.lint("resolve_bucket_switch.comp", src);
            assertTrue(violations.isEmpty(), () -> "Expected 0 violations, got: " + violations);
        }
    }
}
