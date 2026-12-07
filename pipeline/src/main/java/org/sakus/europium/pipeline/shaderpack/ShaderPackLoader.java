package org.sakus.europium.pipeline.shaderpack;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Loads {@link LoadedShaderPack} definitions from external directories, {@code .zip} archives,
 * or built-in classpath {@code shaderpacks/<id>/} resources.
 */
public final class ShaderPackLoader {
    public static final String MANIFEST_FILE = "pipeline.json";

    public static final List<String> BUILTIN_ORIGINAL_PACK_IDS = List.of(
        "europium-lumen"
    );

    public static final List<String> BUILTIN_OSS_PACK_IDS = List.of(
        "makeup-ultra-fast",
        "mellow",
        "miniature-shader",
        "vanillaa",
        "noble",
        "e-lite-shaders",
        "renderpearl",
        "arc",
        "pixel-perfect",
        "ctrvcr"
    );

    private ShaderPackLoader() {
    }

    public static LoadedShaderPack loadFromDirectory(Path dir) throws IOException {
        Objects.requireNonNull(dir, "dir");
        Path root = dir.toAbsolutePath().normalize();
        Path manifestPath = root.resolve(MANIFEST_FILE);
        if (!Files.isRegularFile(manifestPath)) {
            throw new IOException("Missing " + MANIFEST_FILE + " in shaderpack directory " + root);
        }
        ShaderPackManifest manifest = ShaderPackManifest.parseJson(Files.readString(manifestPath, StandardCharsets.UTF_8));
        String surfaceSrc = readDirectoryShader(root, manifest.surfaceShader());
        String postSrc = readDirectoryShader(root, manifest.postShader());
        String skySrc = readDirectoryShader(root, manifest.skyShader());
        Map<String, String> includes = new LinkedHashMap<>();

        Path shadersSubdir = root.resolve("shaders");
        if (Files.isDirectory(shadersSubdir)) {
            try (Stream<Path> walk = Files.walk(shadersSubdir)) {
                walk.filter(Files::isRegularFile).forEach(p -> {
                    String rel = root.relativize(p).toString().replace('\\', '/');
                    String shortRel = shadersSubdir.relativize(p).toString().replace('\\', '/');
                    try {
                        String content = Files.readString(p, StandardCharsets.UTF_8);
                        includes.putIfAbsent(rel, content);
                        includes.putIfAbsent(shortRel, content);
                    } catch (IOException ex) {
                        throw new IllegalStateException("Failed reading shader include " + p, ex);
                    }
                });
            } catch (IllegalStateException ex) {
                if (ex.getCause() instanceof IOException io) {
                    throw io;
                }
                throw ex;
            }
        }
        return new LoadedShaderPack(manifest, root.toString(), surfaceSrc, postSrc, skySrc, includes);
    }

    public static LoadedShaderPack loadFromZip(Path zipPath) throws IOException {
        Objects.requireNonNull(zipPath, "zipPath");
        Path normalizedZip = zipPath.toAbsolutePath().normalize();
        if (!Files.isRegularFile(normalizedZip)) {
            throw new IOException("Shaderpack zip not found: " + normalizedZip);
        }

        try (ZipFile zip = new ZipFile(normalizedZip.toFile(), StandardCharsets.UTF_8)) {
            String prefix = findZipManifestPrefix(zip);
            ZipEntry manifestEntry = zip.getEntry(prefix + MANIFEST_FILE);
            if (manifestEntry == null) {
                throw new IOException("Missing " + MANIFEST_FILE + " inside zip " + normalizedZip);
            }
            ShaderPackManifest manifest = ShaderPackManifest.parseJson(readZipEntry(zip, manifestEntry));

            Map<String, String> entries = new LinkedHashMap<>();
            Enumeration<? extends ZipEntry> all = zip.entries();
            while (all.hasMoreElements()) {
                ZipEntry entry = all.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName().replace('\\', '/');
                if (!name.startsWith(prefix)) {
                    continue;
                }
                String rel = name.substring(prefix.length());
                ShaderPackManifest.validateRelativePath(rel, "zipEntry");
                if (rel.endsWith(".glsl") || rel.endsWith(".frag") || rel.endsWith(".vert") || rel.endsWith(".comp")) {
                    String content = readZipEntry(zip, entry);
                    entries.put(rel, content);
                    if (rel.startsWith("shaders/")) {
                        entries.putIfAbsent(rel.substring("shaders/".length()), content);
                    }
                }
            }

            String surfaceSrc = resolveRequiredEntry(entries, manifest.surfaceShader(), "surfaceShader", normalizedZip.toString());
            String postSrc = resolveRequiredEntry(entries, manifest.postShader(), "postShader", normalizedZip.toString());
            String skySrc = resolveRequiredEntry(entries, manifest.skyShader(), "skyShader", normalizedZip.toString());
            return new LoadedShaderPack(manifest, normalizedZip.toString(), surfaceSrc, postSrc, skySrc, entries);
        }
    }

    public static LoadedShaderPack loadFromClasspath(String packId, ClassLoader cl) throws IOException {
        if (packId == null || packId.isBlank()) {
            return null;
        }
        ClassLoader loader = cl != null ? cl : ShaderPackLoader.class.getClassLoader();
        String safeId = ShaderPackManifest.validateRelativePath(packId.trim(), "packId");
        String base = "shaderpacks/" + safeId + "/";
        String manifestJson = readClasspathText(loader, base + MANIFEST_FILE);
        if (manifestJson == null) {
            return null;
        }
        ShaderPackManifest manifest = ShaderPackManifest.parseJson(manifestJson);
        String surfaceSrc = readClasspathShader(loader, base, manifest.surfaceShader(), "surfaceShader");
        String postSrc = readClasspathShader(loader, base, manifest.postShader(), "postShader");
        String skySrc = readClasspathShader(loader, base, manifest.skyShader(), "skyShader");
        return new LoadedShaderPack(manifest, "classpath:" + base, surfaceSrc, postSrc, skySrc, Collections.emptyMap());
    }

    public static LoadedShaderPack resolvePack(
        String packSpec,
        List<Path> searchDirs,
        ClassLoader cl
    ) throws IOException {
        if (isDefaultPackSpec(packSpec)) {
            return null;
        }
        String trimmed = packSpec.trim();
        Path direct = Path.of(trimmed);
        if (Files.isDirectory(direct) && Files.isRegularFile(direct.resolve(MANIFEST_FILE))) {
            return loadFromDirectory(direct);
        }
        if (Files.isRegularFile(direct) && trimmed.toLowerCase().endsWith(".zip")) {
            return loadFromZip(direct);
        }

        if (searchDirs != null) {
            for (Path dir : searchDirs) {
                if (dir == null || !Files.isDirectory(dir)) {
                    continue;
                }
                Path dirCandidate = dir.resolve(trimmed);
                if (Files.isDirectory(dirCandidate) && Files.isRegularFile(dirCandidate.resolve(MANIFEST_FILE))) {
                    return loadFromDirectory(dirCandidate);
                }
                String zipName = trimmed.toLowerCase().endsWith(".zip") ? trimmed : trimmed + ".zip";
                Path zipCandidate = dir.resolve(zipName);
                if (Files.isRegularFile(zipCandidate)) {
                    return loadFromZip(zipCandidate);
                }
            }
        }

        LoadedShaderPack classpathPack = loadFromClasspath(trimmed, cl);
        if (classpathPack != null) {
            return classpathPack;
        }
        throw new IOException("Shaderpack not found: '" + packSpec + "'");
    }

    public static List<String> listAvailablePackIds(List<Path> searchDirs, ClassLoader cl) {
        Set<String> extraIds = new LinkedHashSet<>(BUILTIN_OSS_PACK_IDS);
        if (searchDirs != null) {
            for (Path dir : searchDirs) {
                if (dir == null || !Files.isDirectory(dir)) {
                    continue;
                }
                try (Stream<Path> children = Files.list(dir)) {
                    children.forEach(p -> {
                        String name = p.getFileName().toString();
                        if (Files.isDirectory(p) && Files.isRegularFile(p.resolve(MANIFEST_FILE))) {
                            extraIds.add(name);
                        } else if (Files.isRegularFile(p) && name.toLowerCase().endsWith(".zip")) {
                            extraIds.add(name.substring(0, name.length() - 4));
                        }
                    });
                } catch (IOException ignored) {
                }
            }
        }
        List<String> sortedExtras = new ArrayList<>(extraIds);
        sortedExtras.removeAll(BUILTIN_ORIGINAL_PACK_IDS);
        Collections.sort(sortedExtras);
        List<String> combined = new ArrayList<>(BUILTIN_ORIGINAL_PACK_IDS.size() + sortedExtras.size());
        combined.addAll(BUILTIN_ORIGINAL_PACK_IDS);
        combined.addAll(sortedExtras);
        return Collections.unmodifiableList(combined);
    }

    public static boolean isDefaultPackSpec(String packSpec) {
        if (packSpec == null || packSpec.isBlank()) {
            return true;
        }
        String lower = packSpec.trim().toLowerCase();
        return "default".equals(lower) || "none".equals(lower) || "vanilla".equals(lower);
    }

    private static String findZipManifestPrefix(ZipFile zip) throws IOException {
        if (zip.getEntry(MANIFEST_FILE) != null) {
            return "";
        }
        String matchedPrefix = null;
        Enumeration<? extends ZipEntry> all = zip.entries();
        while (all.hasMoreElements()) {
            ZipEntry entry = all.nextElement();
            if (entry.isDirectory()) {
                continue;
            }
            String name = entry.getName().replace('\\', '/');
            int slash = name.indexOf('/');
            if (slash > 0 && slash == name.lastIndexOf('/') && name.substring(slash + 1).equals(MANIFEST_FILE)) {
                String prefix = name.substring(0, slash + 1);
                if (matchedPrefix == null || !matchedPrefix.equals(prefix)) {
                    matchedPrefix = prefix;
                }
            }
        }
        if (matchedPrefix == null) {
            throw new IOException("No " + MANIFEST_FILE + " found in zip archive");
        }
        return matchedPrefix;
    }

    private static String readDirectoryShader(Path root, String relativePath) throws IOException {
        if (relativePath == null) {
            return null;
        }
        Path resolved = root.resolve(relativePath).normalize();
        if (!resolved.startsWith(root) || !Files.isRegularFile(resolved)) {
            throw new IOException("Missing shaderpack file '" + relativePath + "' in " + root);
        }
        return Files.readString(resolved, StandardCharsets.UTF_8);
    }

    private static String resolveRequiredEntry(
        Map<String, String> entries,
        String relativePath,
        String fieldName,
        String sourceName
    ) throws IOException {
        if (relativePath == null) {
            return null;
        }
        String src = entries.get(relativePath);
        if (src == null) {
            throw new IOException("Missing " + fieldName + " '" + relativePath + "' in " + sourceName);
        }
        return src;
    }

    private static String readClasspathShader(
        ClassLoader cl,
        String base,
        String relativePath,
        String fieldName
    ) throws IOException {
        if (relativePath == null) {
            return null;
        }
        String text = readClasspathText(cl, base + relativePath);
        if (text == null) {
            throw new IOException("Missing classpath shaderpack " + fieldName + " at " + base + relativePath);
        }
        return text;
    }

    private static String readClasspathText(ClassLoader cl, String path) throws IOException {
        try (InputStream in = cl.getResourceAsStream(path)) {
            if (in == null) {
                return null;
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String readZipEntry(ZipFile zip, ZipEntry entry) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
