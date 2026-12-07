package org.sakus.europium.pipeline.graph;

import java.util.List;
import java.util.Objects;

/**
 * Specification of a transient GPU resource managed by {@link TransientResourcePool} (SPEC §6).
 */
public record TransientResourceSpec(
    String name,
    int width,
    int height,
    int internalFormat,
    ResourceKind kind,
    int levels,
    List<AttachmentSpec> attachments
) {
    public enum ResourceKind {
        TEXTURE_2D,
        FBO
    }

    public record AttachmentSpec(
        int attachmentPoint,
        String textureResourceName,
        int level
    ) {
        public AttachmentSpec {
            Objects.requireNonNull(textureResourceName, "textureResourceName");
            if (textureResourceName.isBlank()) {
                throw new IllegalArgumentException("textureResourceName must not be blank");
            }
            if (level < 0) {
                throw new IllegalArgumentException("level must be >= 0, got " + level);
            }
        }

        public AttachmentSpec(int attachmentPoint, String textureResourceName) {
            this(attachmentPoint, textureResourceName, 0);
        }
    }

    public TransientResourceSpec {
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("Resource name must not be blank");
        }
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException(
                "Transient resource '" + name + "' dimensions must be > 0, got " + width + "x" + height
            );
        }
        Objects.requireNonNull(kind, "kind");
        if (levels <= 0) {
            throw new IllegalArgumentException("levels must be > 0, got " + levels);
        }
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
        if (kind == ResourceKind.TEXTURE_2D && !attachments.isEmpty()) {
            throw new IllegalArgumentException("TEXTURE_2D resource '" + name + "' cannot declare FBO attachments");
        }
        if (kind == ResourceKind.FBO && attachments.isEmpty()) {
            throw new IllegalArgumentException("FBO resource '" + name + "' must declare at least one attachment");
        }
    }

    public TransientResourceSpec(
        String name,
        int width,
        int height,
        int internalFormat,
        ResourceKind kind
    ) {
        this(name, width, height, internalFormat, kind, 1, List.of());
    }

    public TransientResourceSpec(
        String name,
        int width,
        int height,
        int internalFormat,
        ResourceKind kind,
        List<AttachmentSpec> attachments
    ) {
        this(name, width, height, internalFormat, kind, 1, attachments);
    }

    public static TransientResourceSpec texture2D(String name, int width, int height, int internalFormat) {
        return new TransientResourceSpec(name, width, height, internalFormat, ResourceKind.TEXTURE_2D, 1, List.of());
    }

    public static TransientResourceSpec texture2D(
        String name,
        int width,
        int height,
        int internalFormat,
        int levels
    ) {
        return new TransientResourceSpec(name, width, height, internalFormat, ResourceKind.TEXTURE_2D, levels, List.of());
    }

    public static TransientResourceSpec fbo(
        String name,
        int width,
        int height,
        List<AttachmentSpec> attachments
    ) {
        return new TransientResourceSpec(name, width, height, 0, ResourceKind.FBO, 1, attachments);
    }
}
