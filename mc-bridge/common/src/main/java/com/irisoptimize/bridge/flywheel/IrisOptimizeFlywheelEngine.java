package com.irisoptimize.bridge.flywheel;

import com.irisoptimize.pipeline.layer2.Layer2InstanceManager;
import dev.engine_room.flywheel.api.backend.Engine;
import dev.engine_room.flywheel.api.backend.RenderContext;
import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.instance.InstanceHandle;
import dev.engine_room.flywheel.api.instance.InstanceType;
import dev.engine_room.flywheel.api.instance.Instancer;
import dev.engine_room.flywheel.api.instance.InstancerProvider;
import dev.engine_room.flywheel.api.model.Mesh;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.api.task.Plan;
import dev.engine_room.flywheel.api.vertex.MutableVertexList;
import dev.engine_room.flywheel.api.visualization.VisualEmbedding;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.instance.ColoredLitInstance;
import dev.engine_room.flywheel.lib.instance.OrientedInstance;
import dev.engine_room.flywheel.lib.instance.PosedInstance;
import dev.engine_room.flywheel.lib.instance.TransformedInstance;
import dev.engine_room.flywheel.lib.task.SimplePlan;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.client.Camera;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.Vec3i;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3fc;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Flywheel {@code 1.0.7} {@link Engine} implementation pushing Flywheel instanced models and
 * {@link TransformedInstance}/{@link PosedInstance}/{@link OrientedInstance} poses into {@link Layer2InstanceManager}.
 */
public final class IrisOptimizeFlywheelEngine implements Engine {
    private final Supplier<Layer2InstanceManager> layer2Supplier;
    private final Map<Model, List<Layer2InstanceManager.BakedModelHandle>> modelCache = new HashMap<>();
    private final List<ManagedInstance<?>> instances = new ArrayList<>();
    private BlockPos renderOrigin = BlockPos.ZERO;
    private final Matrix4f scratchMat = new Matrix4f();
    private boolean deleted;

    public IrisOptimizeFlywheelEngine(Supplier<Layer2InstanceManager> layer2Supplier) {
        this.layer2Supplier = layer2Supplier;
    }

    @Override
    public VisualizationContext createVisualizationContext() {
        return new EngineVisualizationContext(null);
    }

    @Override
    public Plan<RenderContext> createFramePlan() {
        return SimplePlan.of(this::submitToLayer2);
    }

    @Override
    public Vec3i renderOrigin() {
        return renderOrigin;
    }

    @Override
    public boolean updateRenderOrigin(Camera camera) {
        Vec3 pos = camera.getPosition();
        int bx = SectionPos.blockToSectionCoord(pos.x) * 16;
        int by = SectionPos.blockToSectionCoord(pos.y) * 16;
        int bz = SectionPos.blockToSectionCoord(pos.z) * 16;
        if (bx != renderOrigin.getX() || by != renderOrigin.getY() || bz != renderOrigin.getZ()) {
            renderOrigin = new BlockPos(bx, by, bz);
            return true;
        }
        return false;
    }

    @Override
    public void lightSections(LongSet sections) {
    }

    @Override
    public void onLightUpdate(SectionPos sectionPos, LightLayer layer) {
    }

    @Override
    public void render(RenderContext context) {
        submitToLayer2(context);
    }

    @Override
    public void renderCrumbling(RenderContext context, List<CrumblingBlock> crumblingBlocks) {
    }

    @Override
    public void delete() {
        deleted = true;
        instances.clear();
        modelCache.clear();
    }

    private void submitToLayer2(RenderContext ctx) {
        if (deleted) {
            return;
        }
        Layer2InstanceManager mgr = layer2Supplier.get();
        if (mgr == null || instances.isEmpty()) {
            return;
        }
        Vec3 cam = ctx.camera().getPosition();
        float ox = (float) (renderOrigin.getX() - cam.x);
        float oy = (float) (renderOrigin.getY() - cam.y);
        float oz = (float) (renderOrigin.getZ() - cam.z);

        for (int i = 0; i < instances.size(); i++) {
            ManagedInstance<?> managed = instances.get(i);
            if (!managed.visible || managed.deleted) {
                continue;
            }
            List<Layer2InstanceManager.BakedModelHandle> meshes = ensureUploadedModel(mgr, managed.model);
            if (meshes.isEmpty()) {
                continue;
            }
            extractPoseMatrix(managed, scratchMat);
            int poseId = mgr.allocatePoseTransform(
                scratchMat.m00(), scratchMat.m10(), scratchMat.m20(), scratchMat.m30() + ox,
                scratchMat.m01(), scratchMat.m11(), scratchMat.m21(), scratchMat.m31() + oy,
                scratchMat.m02(), scratchMat.m12(), scratchMat.m22(), scratchMat.m32() + oz
            );
            int lightPacked = (managed.instance instanceof ColoredLitInstance cl) ? cl.light : 0x00F000F0;
            for (int m = 0; m < meshes.size(); m++) {
                mgr.addInstance(meshes.get(m), poseId, 0, lightPacked, 0);
            }
        }
    }

    private void extractPoseMatrix(ManagedInstance<?> managed, Matrix4f out) {
        out.identity();
        if (managed.embeddingMatrix != null) {
            out.set(managed.embeddingMatrix);
        }
        if (managed.instance instanceof TransformedInstance ti) {
            out.mul(ti.pose);
        } else if (managed.instance instanceof PosedInstance pi) {
            out.mul(pi.pose);
        } else if (managed.instance instanceof OrientedInstance oi) {
            out.translate(oi.posX, oi.posY, oi.posZ);
            Quaternionf q = oi.rotation;
            out.translate(oi.pivotX, oi.pivotY, oi.pivotZ);
            out.rotate(q);
            out.translate(-oi.pivotX, -oi.pivotY, -oi.pivotZ);
        }
    }

    private List<Layer2InstanceManager.BakedModelHandle> ensureUploadedModel(Layer2InstanceManager mgr, Model model) {
        List<Layer2InstanceManager.BakedModelHandle> existing = modelCache.get(model);
        if (existing != null) {
            return existing;
        }
        List<Model.ConfiguredMesh> meshes = model.meshes();
        List<Layer2InstanceManager.BakedModelHandle> handles = new ArrayList<>(meshes.size());
        for (Model.ConfiguredMesh cm : meshes) {
            Mesh mesh = cm.mesh();
            int vc = mesh.vertexCount();
            if (vc < 3) {
                continue;
            }
            int triVertCount = (vc / 3) * 3;
            if (mesh.indexCount() > 0 && vc >= 4) {
                int quads = vc / 4;
                float[] raw = new float[vc * 8];
                ArrayVertexSink sink = new ArrayVertexSink(vc, raw);
                mesh.write(sink);
                float[] tris = new float[quads * 6 * 8];
                for (int q = 0; q < quads; q++) {
                    int b = q * 4;
                    int tb = q * 6;
                    copyVert(raw, b, tris, tb);
                    copyVert(raw, b + 1, tris, tb + 1);
                    copyVert(raw, b + 2, tris, tb + 2);
                    copyVert(raw, b, tris, tb + 3);
                    copyVert(raw, b + 2, tris, tb + 4);
                    copyVert(raw, b + 3, tris, tb + 5);
                }
                handles.add(mgr.registerBakedTriangles(tris, quads * 6));
            } else if (triVertCount >= 3) {
                float[] raw = new float[triVertCount * 8];
                ArrayVertexSink sink = new ArrayVertexSink(triVertCount, raw);
                mesh.write(sink);
                handles.add(mgr.registerBakedTriangles(raw, triVertCount));
            }
        }
        modelCache.put(model, handles);
        return handles;
    }

    private static void copyVert(float[] src, int sIdx, float[] dst, int dIdx) {
        System.arraycopy(src, sIdx * 8, dst, dIdx * 8, 8);
    }

    private final class EngineVisualizationContext implements VisualEmbedding {
        private final Matrix4f localEmbedding;

        EngineVisualizationContext(Vec3i originOffset) {
            if (originOffset != null) {
                this.localEmbedding = new Matrix4f().translation(
                    originOffset.getX() - renderOrigin.getX(),
                    originOffset.getY() - renderOrigin.getY(),
                    originOffset.getZ() - renderOrigin.getZ()
                );
            } else {
                this.localEmbedding = null;
            }
        }

        @Override
        public InstancerProvider instancerProvider() {
            return new InstancerProvider() {
                @Override
                public <I extends Instance> Instancer<I> instancer(InstanceType<I> type, Model model, int bias) {
                    return new EngineInstancer<>(type, model, localEmbedding);
                }
            };
        }

        @Override
        public Vec3i renderOrigin() {
            return renderOrigin;
        }

        @Override
        public VisualEmbedding createEmbedding(Vec3i embeddingOrigin) {
            return new EngineVisualizationContext(embeddingOrigin);
        }

        @Override
        public void transforms(Matrix4fc pose, Matrix3fc normal) {
            if (localEmbedding != null) {
                localEmbedding.set(pose);
            }
        }

        @Override
        public void delete() {
        }
    }

    private final class EngineInstancer<I extends Instance> implements Instancer<I> {
        private final InstanceType<I> type;
        private final Model model;
        private final Matrix4fc embedding;

        EngineInstancer(InstanceType<I> type, Model model, Matrix4fc embedding) {
            this.type = type;
            this.model = model;
            this.embedding = embedding;
        }

        @Override
        public I createInstance() {
            ManagedInstance<I> managed = new ManagedInstance<>(model, embedding);
            I inst = type.create(managed);
            managed.instance = inst;
            instances.add(managed);
            return inst;
        }

        @Override
        public void stealInstance(I instance) {
        }
    }

    private static final class ManagedInstance<I extends Instance> implements InstanceHandle {
        final Model model;
        final Matrix4fc embeddingMatrix;
        I instance;
        boolean visible = true;
        boolean deleted;

        ManagedInstance(Model model, Matrix4fc embeddingMatrix) {
            this.model = model;
            this.embeddingMatrix = embeddingMatrix;
        }

        @Override
        public void setChanged() {
        }

        @Override
        public void setDeleted() {
            this.deleted = true;
        }

        @Override
        public void setVisible(boolean visible) {
            this.visible = visible;
        }

        @Override
        public boolean isVisible() {
            return visible && !deleted;
        }
    }

    private static final class ArrayVertexSink implements MutableVertexList {
        private final int count;
        private final float[] data;

        ArrayVertexSink(int count, float[] data) {
            this.count = count;
            this.data = data;
        }

        @Override public int vertexCount() { return count; }
        @Override public void x(int i, float v) { data[i * 8] = v; }
        @Override public void y(int i, float v) { data[i * 8 + 1] = v; }
        @Override public void z(int i, float v) { data[i * 8 + 2] = v; }
        @Override public void u(int i, float v) { data[i * 8 + 3] = v; }
        @Override public void normalX(int i, float v) { data[i * 8 + 4] = v; }
        @Override public void normalY(int i, float v) { data[i * 8 + 5] = v; }
        @Override public void normalZ(int i, float v) { data[i * 8 + 6] = v; }
        @Override public void v(int i, float val) { data[i * 8 + 7] = val; }
        @Override public void r(int i, float v) {}
        @Override public void g(int i, float v) {}
        @Override public void b(int i, float v) {}
        @Override public void a(int i, float v) {}
        @Override public void overlay(int i, int v) {}
        @Override public void light(int i, int v) {}
        @Override public float x(int i) { return data[i * 8]; }
        @Override public float y(int i) { return data[i * 8 + 1]; }
        @Override public float z(int i) { return data[i * 8 + 2]; }
        @Override public float r(int i) { return 1.0f; }
        @Override public float g(int i) { return 1.0f; }
        @Override public float b(int i) { return 1.0f; }
        @Override public float a(int i) { return 1.0f; }
        @Override public float u(int i) { return data[i * 8 + 3]; }
        @Override public float v(int i) { return data[i * 8 + 7]; }
        @Override public int overlay(int i) { return 0; }
        @Override public int light(int i) { return 0xF000F0; }
        @Override public float normalX(int i) { return data[i * 8 + 4]; }
        @Override public float normalY(int i) { return data[i * 8 + 5]; }
        @Override public float normalZ(int i) { return data[i * 8 + 6]; }
    }
}
