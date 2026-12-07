package org.sakus.europium.coregl.shader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure Java GLSL {@code #include "..."} preprocessor.
 * Resolves relative paths first, then falls back to configured include root directories.
 */
public final class GlslPreprocessor {
    private static final Pattern INCLUDE_PATTERN = Pattern.compile("^\\s*#\\s*include\\s+\"([^\"]+)\"\\s*(?://.*)?$");
    private static final Pattern PRAGMA_ONCE_PATTERN = Pattern.compile("^\\s*#\\s*pragma\\s+once\\s*(?://.*)?$");

    @FunctionalInterface
    public interface IncludeResolver {
        /**
         * Resolves {@code includePath} relative to {@code currentFile}.
         *
         * @return resolved source pair (canonical key + source text), or {@code null} if not found.
         */
        ResolvedInclude resolve(String currentFile, String includePath) throws IOException;
    }

    public record ResolvedInclude(String canonicalPath, String source) {
    }

    private final IncludeResolver resolver;

    public GlslPreprocessor(IncludeResolver resolver) {
        this.resolver = Objects.requireNonNull(resolver, "resolver");
    }

    /**
     * Creates a filesystem-backed preprocessor searching relative to the including file first,
     * then across the provided {@code includeRoots}.
     */
    public static GlslPreprocessor forDirectories(Path... includeRoots) {
        List<Path> roots = new ArrayList<>(includeRoots.length);
        for (Path root : includeRoots) {
            roots.add(root.toAbsolutePath().normalize());
        }

        return new GlslPreprocessor((currentFile, includePath) -> {
            List<Path> candidates = new ArrayList<>();
            if (currentFile != null && !currentFile.isEmpty()) {
                Path parent = Path.of(currentFile).toAbsolutePath().normalize().getParent();
                if (parent != null) {
                    candidates.add(parent.resolve(includePath).normalize());
                }
            }
            for (Path root : roots) {
                candidates.add(root.resolve(includePath).normalize());
            }
            for (Path candidate : candidates) {
                if (Files.isRegularFile(candidate)) {
                    String content = Files.readString(candidate, StandardCharsets.UTF_8);
                    return new ResolvedInclude(candidate.toString().replace('\\', '/'), content);
                }
            }
            return null;
        });
    }

    /**
     * Expands all {@code #include "..."} directives in {@code source} as if originating from {@code rootFilePath}.
     */
    public String preprocess(String rootFilePath, String source) throws IOException {
        Objects.requireNonNull(rootFilePath, "rootFilePath");
        Objects.requireNonNull(source, "source");
        Set<String> pragmaOnceSeen = new HashSet<>();
        List<String> activeStack = new ArrayList<>();
        String normalizedRoot = rootFilePath.replace('\\', '/');
        activeStack.add(normalizedRoot);
        StringBuilder out = new StringBuilder(source.length() + 1024);
        expand(normalizedRoot, source, activeStack, pragmaOnceSeen, out);
        return out.toString();
    }

    /**
     * Convenience helper that reads {@code entryFile} from disk and returns its expanded GLSL source.
     */
    public String preprocessFile(Path entryFile) throws IOException {
        Path normalized = entryFile.toAbsolutePath().normalize();
        String source = Files.readString(normalized, StandardCharsets.UTF_8);
        return preprocess(normalized.toString(), source);
    }

    private void expand(
        String currentPath,
        String source,
        List<String> activeStack,
        Set<String> pragmaOnceSeen,
        StringBuilder out
    ) throws IOException {
        String[] lines = source.split("\\r?\\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];

            if (PRAGMA_ONCE_PATTERN.matcher(line).matches()) {
                pragmaOnceSeen.add(currentPath);
                continue;
            }

            Matcher includeMatcher = INCLUDE_PATTERN.matcher(line);
            if (includeMatcher.matches()) {
                String includeTarget = includeMatcher.group(1);
                ResolvedInclude resolved = resolver.resolve(currentPath, includeTarget);
                if (resolved == null) {
                    throw new IOException("Unresolved GLSL #include \"" + includeTarget + "\" from " + currentPath);
                }
                String canonical = resolved.canonicalPath().replace('\\', '/');
                if (activeStack.contains(canonical)) {
                    throw new IllegalStateException(
                        "Circular GLSL #include detected: " + String.join(" -> ", activeStack) + " -> " + canonical
                    );
                }
                if (pragmaOnceSeen.contains(canonical)) {
                    continue;
                }
                activeStack.add(canonical);
                expand(canonical, resolved.source(), activeStack, pragmaOnceSeen, out);
                activeStack.remove(activeStack.size() - 1);
                if (!out.isEmpty() && out.charAt(out.length() - 1) != '\n') {
                    out.append('\n');
                }
            } else {
                out.append(line);
                if (i < lines.length - 1) {
                    out.append('\n');
                }
            }
        }
    }
}
