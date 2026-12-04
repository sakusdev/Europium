package com.irisoptimize.bridge.ui;

import com.irisoptimize.bridge.IrisOptimizeBootstrap;
import com.irisoptimize.bridge.config.IrisOptimizeConfig;
import com.irisoptimize.bridge.render.IrisOptimizeWorldRenderer;
import com.irisoptimize.pipeline.mvp.MvpRenderPipeline;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * In-game Shaderpack selector and IrisOptimize renderer settings screen.
 * Accessible via Options -> "IrisOptimize..." or the configured hotkey (default: {@code O}).
 */
public final class IrisOptimizeSettingsScreen extends Screen {
    private static final float[] LEAF_DISTANCE_PRESETS = {0.0f, 8.0f, 16.0f, 24.0f, 32.0f, 48.0f};

    private final Screen parent;
    private ShaderPackList packList;
    private Button applyButton;
    private Button fusedResolveButton;
    private Button hiZButton;
    private Button leafDistButton;
    private Button stochasticButton;
    private Button hybridShadowsButton;
    private Button clusteredLightsButton;
    private Button translucentPassButton;
    private Button layer2EntitiesButton;
    private Button gpuParticlesButton;
    private Button atmosphereCloudsButton;
    private Button taauDrsButton;
    private Button voxelClipmapsButton;
    private Button profileLogButton;
    private String statusLine = "";

    public IrisOptimizeSettingsScreen(Screen parent) {
        super(Component.translatable("screen.irisoptimize.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        IrisOptimizeWorldRenderer renderer = IrisOptimizeWorldRenderer.getInstance();
        IrisOptimizeConfig cfg = renderer.getOrLoadConfig();
        String activeId = renderer.getActiveShaderPackId();

        int leftMargin = 16;
        int rightColWidth = Math.min(200, Math.max(150, this.width / 3));
        int listWidth = Math.max(180, this.width - rightColWidth - leftMargin * 3);
        int listTop = 36;
        int listBottom = this.height - 44;
        int listHeight = Math.max(80, listBottom - listTop);

        this.packList = new ShaderPackList(this.minecraft, listWidth, listHeight, listTop, 28);
        this.packList.setX(leftMargin);
        this.addRenderableWidget(this.packList);
        populatePackList(activeId);

        int rx = leftMargin * 2 + listWidth;
        int ry = listTop;
        int btnH = 20;
        int gap = 24;

        this.applyButton = addRenderableWidget(Button.builder(
            Component.translatable("screen.irisoptimize.apply"),
            btn -> applySelectedPack()
        ).bounds(rx, ry, rightColWidth, btnH).build());
        ry += gap;

        int halfW = (rightColWidth - 4) / 2;
        addRenderableWidget(Button.builder(
            Component.translatable("screen.irisoptimize.open_folder"),
            btn -> Util.getPlatform().openPath(renderer.getShaderPacksDirectory())
        ).bounds(rx, ry, halfW, btnH).build());

        addRenderableWidget(Button.builder(
            Component.translatable("screen.irisoptimize.refresh"),
            btn -> {
                populatePackList(renderer.getActiveShaderPackId());
                this.statusLine = "Refreshed shaderpacks list";
            }
        ).bounds(rx + halfW + 4, ry, rightColWidth - halfW - 4, btnH).build());
        ry += gap + 6;

        int colW = (rightColWidth - 4) / 2;
        int col2W = rightColWidth - colW - 4;
        int col2X = rx + colW + 4;
        int rowGap = 22;

        this.fusedResolveButton = addRenderableWidget(Button.builder(
            fusedResolveLabel(cfg.isFusedResolve()),
            btn -> {
                boolean next = !renderer.getOrLoadConfig().isFusedResolve();
                renderer.setFusedResolveEnabled(next);
                btn.setMessage(fusedResolveLabel(next));
            }
        ).bounds(rx, ry, colW, btnH).build());

        this.hiZButton = addRenderableWidget(Button.builder(
            hiZLabel(cfg.isHiZCulling()),
            btn -> {
                boolean next = !renderer.getOrLoadConfig().isHiZCulling();
                renderer.setHiZCullingEnabled(next);
                btn.setMessage(hiZLabel(next));
            }
        ).bounds(col2X, ry, col2W, btnH).build());
        ry += rowGap;

        this.leafDistButton = addRenderableWidget(Button.builder(
            leafDistanceLabel(cfg.leafSolidifyDistance()),
            btn -> {
                float next = nextLeafDistance(renderer.getOrLoadConfig().leafSolidifyDistance());
                renderer.setLeafSolidifyDistance(next);
                btn.setMessage(leafDistanceLabel(next));
            }
        ).bounds(rx, ry, colW, btnH).build());

        this.stochasticButton = addRenderableWidget(Button.builder(
            stochasticLabel(cfg.isStochasticAlpha()),
            btn -> {
                boolean next = !renderer.getOrLoadConfig().isStochasticAlpha();
                renderer.setStochasticAlphaEnabled(next);
                btn.setMessage(stochasticLabel(next));
            }
        ).bounds(col2X, ry, col2W, btnH).build());
        ry += rowGap;

        this.hybridShadowsButton = addRenderableWidget(Button.builder(
            toggleLabel("screen.irisoptimize.hybrid_shadows", cfg.isHybridShadows()),
            btn -> {
                boolean next = !renderer.getOrLoadConfig().isHybridShadows();
                renderer.setHybridShadowsEnabled(next);
                btn.setMessage(toggleLabel("screen.irisoptimize.hybrid_shadows", next));
            }
        ).bounds(rx, ry, colW, btnH).build());

        this.clusteredLightsButton = addRenderableWidget(Button.builder(
            toggleLabel("screen.irisoptimize.clustered_lights", cfg.isClusteredLights()),
            btn -> {
                boolean next = !renderer.getOrLoadConfig().isClusteredLights();
                renderer.setClusteredLightsEnabled(next);
                btn.setMessage(toggleLabel("screen.irisoptimize.clustered_lights", next));
            }
        ).bounds(col2X, ry, col2W, btnH).build());
        ry += rowGap;

        this.translucentPassButton = addRenderableWidget(Button.builder(
            toggleLabel("screen.irisoptimize.translucent_pass", cfg.isTranslucentPass()),
            btn -> {
                boolean next = !renderer.getOrLoadConfig().isTranslucentPass();
                renderer.setTranslucentPassEnabled(next);
                btn.setMessage(toggleLabel("screen.irisoptimize.translucent_pass", next));
            }
        ).bounds(rx, ry, colW, btnH).build());

        this.layer2EntitiesButton = addRenderableWidget(Button.builder(
            toggleLabel("screen.irisoptimize.layer2_entities", cfg.isLayer2Entities()),
            btn -> {
                boolean next = !renderer.getOrLoadConfig().isLayer2Entities();
                renderer.setLayer2EntitiesEnabled(next);
                btn.setMessage(toggleLabel("screen.irisoptimize.layer2_entities", next));
            }
        ).bounds(col2X, ry, col2W, btnH).build());
        ry += rowGap;

        this.gpuParticlesButton = addRenderableWidget(Button.builder(
            toggleLabel("screen.irisoptimize.gpu_particles", cfg.isGpuParticles()),
            btn -> {
                boolean next = !renderer.getOrLoadConfig().isGpuParticles();
                renderer.setGpuParticlesEnabled(next);
                btn.setMessage(toggleLabel("screen.irisoptimize.gpu_particles", next));
            }
        ).bounds(rx, ry, colW, btnH).build());

        this.atmosphereCloudsButton = addRenderableWidget(Button.builder(
            toggleLabel("screen.irisoptimize.atmosphere_clouds", cfg.isAtmosphereClouds()),
            btn -> {
                boolean next = !renderer.getOrLoadConfig().isAtmosphereClouds();
                renderer.setAtmosphereCloudsEnabled(next);
                btn.setMessage(toggleLabel("screen.irisoptimize.atmosphere_clouds", next));
            }
        ).bounds(col2X, ry, col2W, btnH).build());
        ry += rowGap;

        this.taauDrsButton = addRenderableWidget(Button.builder(
            toggleLabel("screen.irisoptimize.taau_drs", cfg.isTaauDrs()),
            btn -> {
                boolean next = !renderer.getOrLoadConfig().isTaauDrs();
                renderer.setTaauDrsEnabled(next);
                btn.setMessage(toggleLabel("screen.irisoptimize.taau_drs", next));
            }
        ).bounds(rx, ry, colW, btnH).build());

        this.voxelClipmapsButton = addRenderableWidget(Button.builder(
            toggleLabel("screen.irisoptimize.voxel_clipmaps", cfg.isVoxelClipmaps()),
            btn -> {
                boolean next = !renderer.getOrLoadConfig().isVoxelClipmaps();
                renderer.setVoxelClipmapsEnabled(next);
                btn.setMessage(toggleLabel("screen.irisoptimize.voxel_clipmaps", renderer.getOrLoadConfig().isVoxelClipmaps()));
            }
        ).bounds(col2X, ry, col2W, btnH).build());
        ry += rowGap;

        this.profileLogButton = addRenderableWidget(Button.builder(
            profileLogLabel(cfg.isProfileLog()),
            btn -> {
                boolean next = !renderer.getOrLoadConfig().isProfileLog();
                renderer.setProfileLogEnabled(next);
                btn.setMessage(profileLogLabel(next));
            }
        ).bounds(rx, ry, rightColWidth, btnH).build());

        addRenderableWidget(Button.builder(
            CommonComponents.GUI_DONE,
            btn -> onClose()
        ).bounds((this.width - 160) / 2, this.height - 28, 160, 20).build());

        updateSelectionState();
    }

    private void populatePackList(String activeId) {
        this.packList.clearAll();
        List<IrisOptimizeWorldRenderer.ShaderPackEntryInfo> entries =
            IrisOptimizeWorldRenderer.getInstance().listAvailableShaderPacks();
        ShaderPackEntry toSelect = null;
        for (IrisOptimizeWorldRenderer.ShaderPackEntryInfo info : entries) {
            ShaderPackEntry entry = new ShaderPackEntry(info);
            this.packList.addPackEntry(entry);
            if (info.id().equals(activeId)) {
                toSelect = entry;
            }
        }
        if (toSelect != null) {
            this.packList.setSelected(toSelect);
            this.packList.centerOnEntry(toSelect);
        }
    }

    private void updateSelectionState() {
        if (this.applyButton != null && this.packList != null) {
            this.applyButton.active = this.packList.getSelected() != null;
        }
    }

    private void applySelectedPack() {
        if (this.packList == null) {
            return;
        }
        ShaderPackEntry selected = this.packList.getSelected();
        if (selected == null) {
            return;
        }
        IrisOptimizeWorldRenderer.ShaderPackApplyResult res =
            IrisOptimizeWorldRenderer.getInstance().applyShaderPack(selected.info.id());
        this.statusLine = res.message() + " (" + res.elapsedMs() + " ms)";
        syncFeatureButtonsFromConfig();
    }

    private void syncFeatureButtonsFromConfig() {
        IrisOptimizeConfig cfg = IrisOptimizeWorldRenderer.getInstance().getOrLoadConfig();
        if (this.fusedResolveButton != null) {
            this.fusedResolveButton.setMessage(fusedResolveLabel(cfg.isFusedResolve()));
        }
        if (this.hiZButton != null) {
            this.hiZButton.setMessage(hiZLabel(cfg.isHiZCulling()));
        }
        if (this.leafDistButton != null) {
            this.leafDistButton.setMessage(leafDistanceLabel(cfg.leafSolidifyDistance()));
        }
        if (this.stochasticButton != null) {
            this.stochasticButton.setMessage(stochasticLabel(cfg.isStochasticAlpha()));
        }
        if (this.hybridShadowsButton != null) {
            this.hybridShadowsButton.setMessage(toggleLabel("screen.irisoptimize.hybrid_shadows", cfg.isHybridShadows()));
        }
        if (this.clusteredLightsButton != null) {
            this.clusteredLightsButton.setMessage(toggleLabel("screen.irisoptimize.clustered_lights", cfg.isClusteredLights()));
        }
        if (this.translucentPassButton != null) {
            this.translucentPassButton.setMessage(toggleLabel("screen.irisoptimize.translucent_pass", cfg.isTranslucentPass()));
        }
        if (this.layer2EntitiesButton != null) {
            this.layer2EntitiesButton.setMessage(toggleLabel("screen.irisoptimize.layer2_entities", cfg.isLayer2Entities()));
        }
        if (this.gpuParticlesButton != null) {
            this.gpuParticlesButton.setMessage(toggleLabel("screen.irisoptimize.gpu_particles", cfg.isGpuParticles()));
        }
        if (this.atmosphereCloudsButton != null) {
            this.atmosphereCloudsButton.setMessage(toggleLabel("screen.irisoptimize.atmosphere_clouds", cfg.isAtmosphereClouds()));
        }
        if (this.taauDrsButton != null) {
            this.taauDrsButton.setMessage(toggleLabel("screen.irisoptimize.taau_drs", cfg.isTaauDrs()));
        }
        if (this.voxelClipmapsButton != null) {
            this.voxelClipmapsButton.setMessage(toggleLabel("screen.irisoptimize.voxel_clipmaps", cfg.isVoxelClipmaps()));
        }
        if (this.profileLogButton != null) {
            this.profileLogButton.setMessage(profileLogLabel(cfg.isProfileLog()));
        }
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        super.render(guiGraphics, mouseX, mouseY, partialTick);
        guiGraphics.drawCenteredString(this.font, this.title, this.width / 2, 10, 0xFFFFFF);

        IrisOptimizeWorldRenderer renderer = IrisOptimizeWorldRenderer.getInstance();
        MvpRenderPipeline activePipe = renderer.activePipeline();
        String mode = IrisOptimizeBootstrap.getFallbackState().name();
        String activeId = renderer.getActiveShaderPackId();
        String info = "Mode: " + mode + " | Active: " + activeId;
        if (activePipe != null) {
            info += " | FP16=" + (activePipe.isFp16Enabled() ? "ON" : "OFF");
            info += activePipe.isFusedResolveActive() ? " | Fused" : " | SplitHDR";
        }
        guiGraphics.drawCenteredString(this.font, info, this.width / 2, 22, 0xA0D8FF);

        if (!statusLine.isEmpty()) {
            guiGraphics.drawString(this.font, statusLine, 16, this.height - 39, 0x90FF90);
        }
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.setScreen(this.parent);
        }
    }

    private static Component fusedResolveLabel(boolean enabled) {
        return Component.translatable("screen.irisoptimize.fused_resolve", enabled ? "ON" : "OFF");
    }

    private static Component hiZLabel(boolean enabled) {
        return Component.translatable("screen.irisoptimize.hiz_culling", enabled ? "ON" : "OFF");
    }

    private static Component leafDistanceLabel(float meters) {
        String val = meters <= 0.0f ? "OFF" : ((int) meters) + "m";
        return Component.translatable("screen.irisoptimize.leaf_solidify", val);
    }

    private static Component stochasticLabel(boolean enabled) {
        return Component.translatable("screen.irisoptimize.stochastic_alpha", enabled ? "ON" : "OFF");
    }

    private static Component profileLogLabel(boolean enabled) {
        return Component.translatable("screen.irisoptimize.profile_log", enabled ? "ON" : "OFF");
    }

    private static Component toggleLabel(String key, boolean enabled) {
        return Component.translatable(key, enabled ? "ON" : "OFF");
    }

    private static float nextLeafDistance(float current) {
        for (int i = 0; i < LEAF_DISTANCE_PRESETS.length; i++) {
            if (current < LEAF_DISTANCE_PRESETS[i] - 0.5f) {
                return LEAF_DISTANCE_PRESETS[i];
            }
            if (Math.abs(current - LEAF_DISTANCE_PRESETS[i]) < 0.5f) {
                return LEAF_DISTANCE_PRESETS[(i + 1) % LEAF_DISTANCE_PRESETS.length];
            }
        }
        return LEAF_DISTANCE_PRESETS[0];
    }

    private final class ShaderPackList extends ObjectSelectionList<ShaderPackEntry> {
        ShaderPackList(Minecraft mc, int width, int height, int y, int itemHeight) {
            super(mc, width, height, y, itemHeight);
        }

        void clearAll() {
            this.clearEntries();
        }

        void addPackEntry(ShaderPackEntry entry) {
            this.addEntry(entry);
        }

        void centerOnEntry(ShaderPackEntry entry) {
            this.centerScrollOn(entry);
        }

        @Override
        public int getRowWidth() {
            return Math.max(120, this.width - 20);
        }
    }

    private final class ShaderPackEntry extends ObjectSelectionList.Entry<ShaderPackEntry> {
        private final IrisOptimizeWorldRenderer.ShaderPackEntryInfo info;
        private long lastClickMs;

        ShaderPackEntry(IrisOptimizeWorldRenderer.ShaderPackEntryInfo info) {
            this.info = info;
        }

        @Override
        public void render(
            GuiGraphics guiGraphics,
            int index,
            int top,
            int left,
            int width,
            int height,
            int mouseX,
            int mouseY,
            boolean hovered,
            float partialTick
        ) {
            boolean isActive = info.id().equals(IrisOptimizeWorldRenderer.getInstance().getActiveShaderPackId());
            String prefix = isActive ? "* " : "";
            String tag = info.external() ? " [External]" : " [Built-in]";
            int titleColor = isActive ? 0x60FF80 : 0xFFFFFF;
            guiGraphics.drawString(
                IrisOptimizeSettingsScreen.this.font,
                prefix + info.displayName() + tag,
                left + 4,
                top + 2,
                titleColor
            );
            String sub = info.author().isEmpty() ? info.id() : info.author() + " (" + info.license() + ")";
            guiGraphics.drawString(
                IrisOptimizeSettingsScreen.this.font,
                sub,
                left + 4,
                top + 13,
                0xA0A0A0
            );
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (button == 0) {
                IrisOptimizeSettingsScreen.this.packList.setSelected(this);
                IrisOptimizeSettingsScreen.this.updateSelectionState();
                long now = Util.getMillis();
                if (now - this.lastClickMs < 300L) {
                    IrisOptimizeSettingsScreen.this.applySelectedPack();
                }
                this.lastClickMs = now;
                return true;
            }
            return false;
        }

        @Override
        public Component getNarration() {
            return Component.literal(info.displayName());
        }
    }
}
