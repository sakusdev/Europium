package org.sakus.europium.tools;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * C4 static GLSL sampler-array linter (SPEC C4 + §9).
 *
 * <p>Strips GLSL comments while preserving line numbers, finds all {@code uniform <*sampler*> <ident>[N]}
 * declarations, and verifies that every subscript {@code <ident>[<expr>]} uses an integer constant literal.
 * Dynamic or expression-based indexing (undefined in GLSL 460 Core) fails the lint check.
 */
public final class GlslSamplerArrayLinter {
    private static final Pattern SAMPLER_ARRAY_DECL_PATTERN = Pattern.compile(
        "\\buniform\\b[^;]*?\\b[A-Za-z0-9_]*sampler[A-Za-z0-9_]*\\b\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*\\[",
        Pattern.DOTALL
    );

    private static final Pattern INTEGER_CONSTANT_LITERAL = Pattern.compile(
        "^(?:0[xX][0-9a-fA-F]+|0[0-7]*|[1-9][0-9]*)[uU]?$"
    );

    public record LintViolation(
        String sourceName,
        int line,
        String samplerIdent,
        String indexExpression,
        String message
    ) {
        public String format() {
            return sourceName + ":" + line + ": C4 violation on sampler array '" + samplerIdent
                + "[" + indexExpression + "]': " + message;
        }
    }

    private GlslSamplerArrayLinter() {
    }

    /**
     * Strips {@code // ...} and {@code /* ... *\/} comments while preserving newlines so line numbers match.
     */
    public static String stripCommentsPreservingLines(String source) {
        Objects.requireNonNull(source, "source");
        StringBuilder out = new StringBuilder(source.length());
        int n = source.length();
        int i = 0;
        while (i < n) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < n) {
                char next = source.charAt(i + 1);
                if (next == '/') {
                    i += 2;
                    while (i < n && source.charAt(i) != '\n') {
                        i++;
                    }
                    continue;
                }
                if (next == '*') {
                    i += 2;
                    while (i < n) {
                        char bc = source.charAt(i);
                        if (bc == '\n') {
                            out.append('\n');
                        } else if (bc == '*' && i + 1 < n && source.charAt(i + 1) == '/') {
                            i += 2;
                            out.append(' ');
                            break;
                        }
                        i++;
                    }
                    continue;
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    /**
     * Lints a single GLSL source string and returns all C4 violations.
     */
    public static List<LintViolation> lint(String sourceName, String source) {
        Objects.requireNonNull(sourceName, "sourceName");
        Objects.requireNonNull(source, "source");

        String clean = stripCommentsPreservingLines(source);
        Map<String, Set<Integer>> declarationBracketPositions = new HashMap<>();

        Matcher declMatcher = SAMPLER_ARRAY_DECL_PATTERN.matcher(clean);
        while (declMatcher.find()) {
            String ident = declMatcher.group(1);
            int openBracketIndex = declMatcher.end() - 1;
            declarationBracketPositions
                .computeIfAbsent(ident, k -> new HashSet<>())
                .add(openBracketIndex);
        }

        if (declarationBracketPositions.isEmpty()) {
            return List.of();
        }

        List<LintViolation> violations = new ArrayList<>();
        for (Map.Entry<String, Set<Integer>> entry : declarationBracketPositions.entrySet()) {
            String ident = entry.getKey();
            Set<Integer> declBrackets = entry.getValue();
            Pattern usagePattern = Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(ident) + "\\s*\\[");
            Matcher usageMatcher = usagePattern.matcher(clean);
            while (usageMatcher.find()) {
                int openIdx = usageMatcher.end() - 1;
                if (declBrackets.contains(openIdx)) {
                    continue;
                }
                int closeIdx = findMatchingBracket(clean, openIdx);
                int line = lineNumberAt(clean, openIdx);
                if (closeIdx < 0) {
                    violations.add(new LintViolation(
                        sourceName,
                        line,
                        ident,
                        "<unterminated>",
                        "Unterminated sampler array subscript"
                    ));
                    continue;
                }
                String expr = clean.substring(openIdx + 1, closeIdx).trim();
                if (!INTEGER_CONSTANT_LITERAL.matcher(expr).matches()) {
                    violations.add(new LintViolation(
                        sourceName,
                        line,
                        ident,
                        expr,
                        "Non-constant sampler array index is forbidden (GLSL 460 Core C4); use switch() with literal indices"
                    ));
                }
            }
        }
        violations.sort(Comparator.comparingInt(LintViolation::line).thenComparing(LintViolation::samplerIdent));
        return violations;
    }

    public static List<LintViolation> lintFile(Path file) throws IOException {
        String content = Files.readString(file, StandardCharsets.UTF_8);
        return lint(file.toString().replace('\\', '/'), content);
    }

    private static int findMatchingBracket(String text, int openBracketIndex) {
        int depth = 0;
        for (int i = openBracketIndex; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static int lineNumberAt(String text, int offset) {
        int line = 1;
        for (int i = 0; i < offset && i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }
}
