package org.sakus.europium.bridge.meshing;

/**
 * Duck interface implemented by {@code AbstractBlockRenderContextMixin} to expose the active quad's
 * {@code !hasShade} state without referencing Fabric API types in {@code :mc-bridge:common}.
 */
public interface EuropiumShadeHolder {
    boolean europium$consumeLastQuadNoShade();
}
