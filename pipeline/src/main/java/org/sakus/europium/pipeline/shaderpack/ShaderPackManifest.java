package org.sakus.europium.pipeline.shaderpack;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Pure-Java declarative shaderpack manifest parsed from {@code pipeline.json} (SPEC §1, §10 Phase 5).
 *
 * <p>Uses a strict built-in JSON parser so {@code :pipeline} remains dependency-free.
 */
public record ShaderPackManifest(
    int schemaVersion,
    String id,
    String name,
    String version,
    String author,
    String license,
    String upstreamUrl,
    String surfaceShader,
    String postShader,
    String skyShader,
    boolean hdrOutput,
    Map<String, String> defines
) {
    public static final int SUPPORTED_SCHEMA_VERSION = 1;

    public ShaderPackManifest(
        int schemaVersion,
        String id,
        String name,
        String version,
        String author,
        String license,
        String upstreamUrl,
        String surfaceShader,
        String postShader,
        boolean hdrOutput,
        Map<String, String> defines
    ) {
        this(
            schemaVersion,
            id,
            name,
            version,
            author,
            license,
            upstreamUrl,
            surfaceShader,
            postShader,
            null,
            hdrOutput,
            defines
        );
    }

    public ShaderPackManifest {
        if (schemaVersion != SUPPORTED_SCHEMA_VERSION) {
            throw new IllegalArgumentException(
                "Unsupported shaderpack schemaVersion=" + schemaVersion + " (expected " + SUPPORTED_SCHEMA_VERSION + ")"
            );
        }
        id = requireNonBlank(id, "id");
        name = requireNonBlank(name, "name");
        version = version != null ? version : "1.0.0";
        author = author != null ? author : "";
        license = license != null ? license : "";
        upstreamUrl = upstreamUrl != null ? upstreamUrl : "";
        surfaceShader = normalizeOptionalRelativePath(surfaceShader, "surfaceShader");
        postShader = normalizeOptionalRelativePath(postShader, "postShader");
        skyShader = normalizeOptionalRelativePath(skyShader, "skyShader");
        defines = defines == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(defines));
    }

    public static ShaderPackManifest parseJson(String json) throws IOException {
        Objects.requireNonNull(json, "json");
        Object rootObj;
        try {
            rootObj = new JsonParser(json).parseDocument();
        } catch (IllegalArgumentException ex) {
            throw new IOException("Invalid pipeline.json syntax: " + ex.getMessage(), ex);
        }
        if (!(rootObj instanceof Map<?, ?> root)) {
            throw new IOException("pipeline.json root must be a JSON object");
        }

        Number schemaNum = asNumber(root.get("schemaVersion"), "schemaVersion");
        int schemaVersion = schemaNum != null ? schemaNum.intValue() : 0;
        String id = asString(root.get("id"), "id");
        String name = asString(root.get("name"), "name");
        String version = asOptionalString(root.get("version"));
        String author = asOptionalString(root.get("author"));
        String license = asOptionalString(root.get("license"));
        String upstreamUrl = asOptionalString(root.get("upstreamUrl"));
        String surfaceShader = asOptionalString(root.get("surfaceShader"));
        String postShader = asOptionalString(root.get("postShader"));
        String skyShader = asOptionalString(root.get("skyShader"));
        boolean hdrOutput = asOptionalBoolean(root.get("hdrOutput"), true);

        Map<String, String> defines = new LinkedHashMap<>();
        Object rawDefines = root.get("defines");
        if (rawDefines != null) {
            if (!(rawDefines instanceof Map<?, ?> defMap)) {
                throw new IOException("pipeline.json 'defines' must be a JSON object");
            }
            for (Map.Entry<?, ?> entry : defMap.entrySet()) {
                String k = String.valueOf(entry.getKey());
                Object v = entry.getValue();
                if (v == null) {
                    defines.put(k, "");
                } else if (v instanceof Boolean b) {
                    defines.put(k, b ? "1" : "0");
                } else if (v instanceof Number n) {
                    defines.put(k, formatNumber(n));
                } else {
                    defines.put(k, String.valueOf(v));
                }
            }
        }

        try {
            return new ShaderPackManifest(
                schemaVersion,
                id,
                name,
                version,
                author,
                license,
                upstreamUrl,
                surfaceShader,
                postShader,
                skyShader,
                hdrOutput,
                defines
            );
        } catch (IllegalArgumentException ex) {
            throw new IOException("Invalid pipeline.json manifest: " + ex.getMessage(), ex);
        }
    }

    static String validateRelativePath(String path, String fieldName) {
        String normalized = path.replace('\\', '/').trim();
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        if (normalized.isEmpty() || normalized.startsWith("/") || normalized.contains(":")) {
            throw new IllegalArgumentException(fieldName + " must be a clean relative path, got '" + path + "'");
        }
        for (String seg : normalized.split("/")) {
            if (seg.equals("..") || seg.isEmpty()) {
                throw new IllegalArgumentException(fieldName + " contains invalid path segment in '" + path + "'");
            }
        }
        return normalized;
    }

    private static String normalizeOptionalRelativePath(String path, String fieldName) {
        if (path == null || path.isBlank()) {
            return null;
        }
        return validateRelativePath(path, fieldName);
    }

    private static String requireNonBlank(String val, String fieldName) {
        if (val == null || val.isBlank()) {
            throw new IllegalArgumentException("Missing required non-blank field '" + fieldName + "'");
        }
        return val.trim();
    }

    private static Number asNumber(Object val, String field) throws IOException {
        if (val == null) {
            throw new IOException("Missing required numeric field '" + field + "'");
        }
        if (!(val instanceof Number n)) {
            throw new IOException("Field '" + field + "' must be a number");
        }
        return n;
    }

    private static String asString(Object val, String field) throws IOException {
        if (!(val instanceof String s) || s.isBlank()) {
            throw new IOException("Missing required string field '" + field + "'");
        }
        return s;
    }

    private static String asOptionalString(Object val) throws IOException {
        if (val == null) {
            return null;
        }
        if (!(val instanceof String s)) {
            throw new IOException("Expected string or null, got " + val.getClass().getSimpleName());
        }
        return s;
    }

    private static boolean asOptionalBoolean(Object val, boolean fallback) throws IOException {
        if (val == null) {
            return fallback;
        }
        if (!(val instanceof Boolean b)) {
            throw new IOException("Expected boolean, got " + val.getClass().getSimpleName());
        }
        return b;
    }

    private static String formatNumber(Number n) {
        if (n instanceof Long l) {
            return Long.toString(l);
        }
        double d = n.doubleValue();
        if (d == Math.rint(d) && Math.abs(d) <= Long.MAX_VALUE) {
            return Long.toString((long) d);
        }
        return Double.toString(d);
    }

    private static final class JsonParser {
        private final String src;
        private int pos;

        JsonParser(String src) {
            this.src = src;
        }

        Object parseDocument() {
            skipWhitespace();
            if (pos < src.length() && src.charAt(pos) == '\uFEFF') {
                pos++;
                skipWhitespace();
            }
            Object val = parseValue();
            skipWhitespace();
            if (pos != src.length()) {
                throw new IllegalArgumentException("Unexpected trailing characters at index " + pos);
            }
            return val;
        }

        private Object parseValue() {
            skipWhitespace();
            if (pos >= src.length()) {
                throw new IllegalArgumentException("Unexpected end of JSON input");
            }
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't', 'f' -> parseBoolean();
                case 'n' -> parseNull();
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        yield parseNumber();
                    }
                    throw new IllegalArgumentException("Unexpected character '" + c + "' at index " + pos);
                }
            };
        }

        private Map<String, Object> parseObject() {
            expect('{');
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object val = parseValue();
                map.put(key, val);
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek('}')) {
                    pos++;
                    return map;
                }
                throw new IllegalArgumentException("Expected ',' or '}' at index " + pos);
            }
        }

        private java.util.List<Object> parseArray() {
            expect('[');
            java.util.List<Object> list = new java.util.ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek(']')) {
                    pos++;
                    return list;
                }
                throw new IllegalArgumentException("Expected ',' or ']' at index " + pos);
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= src.length()) {
                        throw new IllegalArgumentException("Unterminated escape sequence");
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > src.length()) {
                                throw new IllegalArgumentException("Incomplete unicode escape");
                            }
                            sb.append((char) Integer.parseInt(src.substring(pos, pos + 4), 16));
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("Invalid JSON escape '\\" + esc + "'");
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated JSON string");
        }

        private Boolean parseBoolean() {
            if (src.startsWith("true", pos)) {
                pos += 4;
                return Boolean.TRUE;
            }
            if (src.startsWith("false", pos)) {
                pos += 5;
                return Boolean.FALSE;
            }
            throw new IllegalArgumentException("Invalid boolean literal at index " + pos);
        }

        private Object parseNull() {
            if (src.startsWith("null", pos)) {
                pos += 4;
                return null;
            }
            throw new IllegalArgumentException("Invalid null literal at index " + pos);
        }

        private Number parseNumber() {
            int start = pos;
            if (src.charAt(pos) == '-') {
                pos++;
            }
            boolean isFloat = false;
            int digits = 0;
            while (pos < src.length() && Character.isDigit(src.charAt(pos))) {
                pos++;
                digits++;
            }
            if (digits == 0) {
                throw new IllegalArgumentException("Invalid number at index " + start);
            }
            if (pos < src.length() && src.charAt(pos) == '.') {
                isFloat = true;
                pos++;
                while (pos < src.length() && Character.isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            if (pos < src.length() && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
                isFloat = true;
                pos++;
                if (pos < src.length() && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) {
                    pos++;
                }
                while (pos < src.length() && Character.isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            String token = src.substring(start, pos);
            if (!isFloat) {
                try {
                    return Long.parseLong(token);
                } catch (NumberFormatException ignored) {
                }
            }
            return Double.parseDouble(token);
        }

        private void skipWhitespace() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private boolean peek(char expected) {
            return pos < src.length() && src.charAt(pos) == expected;
        }

        private void expect(char expected) {
            if (pos >= src.length() || src.charAt(pos) != expected) {
                throw new IllegalArgumentException("Expected '" + expected + "' at index " + pos);
            }
            pos++;
        }
    }
}
