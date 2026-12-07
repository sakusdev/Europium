package org.sakus.europium.coregl.shader;

import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL41C;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Disk-backed OpenGL program binary cache keyed by SHA-256 of preprocessed GLSL sources,
 * preprocessor defines, and GL driver identity ({@code GL_VENDOR}, {@code GL_RENDERER}, {@code GL_VERSION},
 * {@code GL_SHADING_LANGUAGE_VERSION}).
 */
public final class ProgramBinaryCache {
    public static final int FILE_MAGIC = 0x4952_4953; // "IRIS"
    public static final int FILE_VERSION = 2;
    private static final int HEADER_BYTES = 16;

    private final Path cacheDirectory;

    public ProgramBinaryCache(Path cacheDirectory) {
        this.cacheDirectory = Objects.requireNonNull(cacheDirectory, "cacheDirectory").toAbsolutePath().normalize();
    }

    public Path cacheDirectory() {
        return cacheDirectory;
    }

    public Path cacheFileForKey(String cacheKey) {
        Objects.requireNonNull(cacheKey, "cacheKey");
        return cacheDirectory.resolve(cacheKey + ".glbin");
    }

    /**
     * Computes a deterministic 64-character SHA-256 cache key from preprocessed GLSL sources,
     * defines, and GL context strings. Safe to call without an OpenGL context.
     */
    public static String computeCacheKey(
        List<String> preprocessedSources,
        Map<String, String> defines,
        String glVendor,
        String glRenderer,
        String glVersion
    ) {
        return computeCacheKey(preprocessedSources, defines, glVendor, glRenderer, glVersion, "");
    }

    /**
     * Computes a deterministic 64-character SHA-256 cache key including {@code GL_SHADING_LANGUAGE_VERSION}.
     * Safe to call without an OpenGL context.
     */
    public static String computeCacheKey(
        List<String> preprocessedSources,
        Map<String, String> defines,
        String glVendor,
        String glRenderer,
        String glVersion,
        String glShadingLanguageVersion
    ) {
        Objects.requireNonNull(preprocessedSources, "preprocessedSources");
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            updateLengthPrefixed(md, glVendor != null ? glVendor : "");
            updateLengthPrefixed(md, glRenderer != null ? glRenderer : "");
            updateLengthPrefixed(md, glVersion != null ? glVersion : "");
            updateLengthPrefixed(md, glShadingLanguageVersion != null ? glShadingLanguageVersion : "");

            TreeMap<String, String> sortedDefines = new TreeMap<>();
            if (defines != null) {
                sortedDefines.putAll(defines);
            }
            updateInt(md, sortedDefines.size());
            for (Map.Entry<String, String> entry : sortedDefines.entrySet()) {
                updateLengthPrefixed(md, entry.getKey());
                updateLengthPrefixed(md, entry.getValue() != null ? entry.getValue() : "");
            }

            updateInt(md, preprocessedSources.size());
            for (String src : preprocessedSources) {
                updateLengthPrefixed(md, src != null ? src : "");
            }

            byte[] digest = md.digest();
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >>> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public static String computeCacheKeyForCurrentContext(
        List<String> preprocessedSources,
        Map<String, String> defines
    ) {
        String vendor = GL11C.glGetString(GL11C.GL_VENDOR);
        String renderer = GL11C.glGetString(GL11C.GL_RENDERER);
        String version = GL11C.glGetString(GL11C.GL_VERSION);
        String shadingLanguageVersion = GL11C.glGetString(GL20C.GL_SHADING_LANGUAGE_VERSION);
        return computeCacheKey(preprocessedSources, defines, vendor, renderer, version, shadingLanguageVersion);
    }

    /**
     * Attempts to load and link a cached OpenGL program binary via {@code glProgramBinary}.
     * Deletes corrupt or driver-rejected {@code .glbin} entries and drains GL errors cleanly.
     *
     * @return valid linked OpenGL program handle, or {@code 0} on cache miss, corrupt file, or rejected binary.
     */
    public int tryLoad(String cacheKey) {
        if (GL11C.glGetInteger(GL41C.GL_NUM_PROGRAM_BINARY_FORMATS) <= 0) {
            return 0;
        }
        Path file = cacheFileForKey(cacheKey);
        if (!Files.isRegularFile(file)) {
            return 0;
        }
        byte[] allBytes;
        try {
            allBytes = Files.readAllBytes(file);
        } catch (IOException ex) {
            return 0;
        }
        if (allBytes.length < HEADER_BYTES) {
            deleteQuietly(file);
            return 0;
        }
        ByteBuffer header = ByteBuffer.wrap(allBytes, 0, HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        int magic = header.getInt();
        int version = header.getInt();
        int binaryFormat = header.getInt();
        int binaryLength = header.getInt();
        if (magic != FILE_MAGIC || version != FILE_VERSION || binaryLength <= 0
            || allBytes.length != HEADER_BYTES + binaryLength) {
            deleteQuietly(file);
            return 0;
        }

        int program = GL20C.glCreateProgram();
        if (program == 0) {
            return 0;
        }
        ByteBuffer nativePayload = MemoryUtil.memAlloc(binaryLength);
        boolean returnedProgram = false;
        try {
            nativePayload.put(allBytes, HEADER_BYTES, binaryLength).flip();
            GL41C.glProgramParameteri(program, GL41C.GL_PROGRAM_BINARY_RETRIEVABLE_HINT, GL11C.GL_TRUE);
            drainGlErrors();
            GL41C.glProgramBinary(program, binaryFormat, nativePayload);
            drainGlErrors();
            if (GL20C.glGetProgrami(program, GL20C.GL_LINK_STATUS) == GL11C.GL_TRUE) {
                returnedProgram = true;
                return program;
            }
            deleteQuietly(file);
            return 0;
        } finally {
            MemoryUtil.memFree(nativePayload);
            if (!returnedProgram) {
                GL20C.glDeleteProgram(program);
            }
        }
    }

    private static void drainGlErrors() {
        while (GL11C.glGetError() != GL11C.GL_NO_ERROR) {
            // Clear errors around glProgramBinary rejection.
        }
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
        }
    }

    /**
     * Extracts and persists the binary representation of a linked program via {@code glGetProgramBinary}.
     *
     * @return {@code true} if written to disk, {@code false} if binary retrieval is unsupported or failed.
     */
    public boolean save(String cacheKey, int program) throws IOException {
        if (program == 0 || GL11C.glGetInteger(GL41C.GL_NUM_PROGRAM_BINARY_FORMATS) <= 0) {
            return false;
        }
        if (GL20C.glGetProgrami(program, GL20C.GL_LINK_STATUS) != GL11C.GL_TRUE) {
            return false;
        }
        int binaryLength = GL20C.glGetProgrami(program, GL41C.GL_PROGRAM_BINARY_LENGTH);
        if (binaryLength <= 0) {
            return false;
        }

        ByteBuffer binaryBuf = MemoryUtil.memAlloc(binaryLength);
        IntBuffer actualLenBuf = MemoryUtil.memAllocInt(1);
        IntBuffer formatBuf = MemoryUtil.memAllocInt(1);
        try {
            GL41C.glGetProgramBinary(program, actualLenBuf, formatBuf, binaryBuf);
            int actualLen = actualLenBuf.get(0);
            int binaryFormat = formatBuf.get(0);
            if (actualLen <= 0 || actualLen > binaryLength) {
                return false;
            }

            byte[] outBytes = new byte[HEADER_BYTES + actualLen];
            ByteBuffer outHeader = ByteBuffer.wrap(outBytes, 0, HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
            outHeader.putInt(FILE_MAGIC);
            outHeader.putInt(FILE_VERSION);
            outHeader.putInt(binaryFormat);
            outHeader.putInt(actualLen);
            binaryBuf.position(0).limit(actualLen);
            binaryBuf.get(outBytes, HEADER_BYTES, actualLen);

            Files.createDirectories(cacheDirectory);
            Path targetFile = cacheFileForKey(cacheKey);
            Path tempFile = cacheDirectory.resolve(
                cacheKey + "." + ProcessHandle.current().pid() + "." + Thread.currentThread().threadId() + ".tmp"
            );
            try {
                Files.write(tempFile, outBytes);
                try {
                    Files.move(
                        tempFile,
                        targetFile,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                    );
                } catch (AtomicMoveNotSupportedException ignored) {
                    Files.move(tempFile, targetFile, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                deleteQuietly(tempFile);
            }
            return true;
        } finally {
            MemoryUtil.memFree(formatBuf);
            MemoryUtil.memFree(actualLenBuf);
            MemoryUtil.memFree(binaryBuf);
        }
    }

    private static void updateLengthPrefixed(MessageDigest md, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        updateInt(md, bytes.length);
        md.update(bytes);
    }

    private static void updateInt(MessageDigest md, int value) {
        md.update((byte) (value >>> 24));
        md.update((byte) (value >>> 16));
        md.update((byte) (value >>> 8));
        md.update((byte) value);
    }
}
