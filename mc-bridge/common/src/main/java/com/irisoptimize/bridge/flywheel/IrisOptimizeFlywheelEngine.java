package com.irisoptimize.bridge.flywheel;

import com.irisoptimize.bridge.render.IrisOptimizeWorldRenderer;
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
import org.joml.Vector3f;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Flywheel {@code 1.0.7} {@link Engine} implementation pushing Flywheel instanced models and Create
 * {@code RotatingInstance}/{@code ScrollInstance}/{@code ActorInstance} + standard Flywheel poses
 * into {@link Layer2InstanceManager} zero-allocation off-heap buffers.
 */
public final class IrisOptimizeFlywheelEngine implements Engine, IrisOptimizeWorldRenderer.FlywheelFlushHook {
    private static final ClassValue<CustomAccessor> CUSTOM_ACCESSORS = new ClassValue<>() {
        @Override
        protected CustomAccessor computeValue(Class<?> type) {
            return CustomAccessor.inspect(type);
        }
    };

    private final Supplier<Layer2InstanceManager> layer2Supplier;
    private final Map<Model, List<Layer2InstanceManager.BakedModelHandle>> modelCache = new HashMap<>();
    private final List<ManagedInstance<?>> instances = new ArrayList<>(512);
    private final Object instanceLock = new Object();

    private BlockPos renderOrigin = BlockPos.ZERO;
    private Layer2InstanceManager lastMgr;
    private final Matrix4f scratchMat = new Matrix4f();
    private final Quaternionf scratchQuatInv = new Quaternionf();
    private final Vector3f scratchAxis = new Vector3f();
    private volatile boolean deleted;
    private volatile boolean topologyDirty = true;
    private volatile boolean anyInstanceChanged;

    public IrisOptimizeFlywheelEngine(Supplier<Layer2InstanceManager> layer2Supplier) {
        this.layer2Supplier = layer2Supplier;
        IrisOptimizeWorldRenderer.getInstance().setActiveFlywheelHook(this);
    }

    @Override
    public VisualizationContext createVisualizationContext() {
        return new EngineVisualizationContext(null);
    }

    @Override
    public Plan<RenderContext> createFramePlan() {
        return SimplePlan.of(this::onFramePlanReady);
    }

    private void onFramePlanReady(RenderContext ctx) {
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
            topologyDirty = true;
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
        // Rendered inside MvpRenderPipeline Pass 8 via flushToLayer2 before opaque terrain pass triggers Pass 8.
    }

    @Override
    public void renderCrumbling(RenderContext context, List<CrumblingBlock> crumblingBlocks) {
    }

    @Override
    public void delete() {
        deleted = true;
        IrisOptimizeWorldRenderer.getInstance().clearActiveFlywheelHook(this);
        synchronized (instanceLock) {
            instances.clear();
        }
        modelCache.clear();
        topologyDirty = true;
        anyInstanceChanged = false;
    }

    @Override
    public void flushToLayer2(double camX, double camY, double camZ) {
        if (deleted) {
            return;
        }
        Layer2InstanceManager mgr = layer2Supplier.get();
        if (mgr == null) {
            return;
        }
        mgr.setOriginOffset(
            (float) (renderOrigin.getX() - camX),
            (float) (renderOrigin.getY() - camY),
            (float) (renderOrigin.getZ() - camZ)
        );
        if (mgr != lastMgr) {
            modelCache.clear();
            lastMgr = mgr;
            topologyDirty = true;
        }
        if (!topologyDirty && !anyInstanceChanged) {
            return;
        }

        if (!topologyDirty && anyInstanceChanged) {
            anyInstanceChanged = false;
            synchronized (instanceLock) {
                for (int i = 0, n = instances.size(); i < n; i++) {
                    ManagedInstance<?> managed = instances.get(i);
                    if (!managed.dirty) {
                        continue;
                    }
                    if (managed.deleted || !managed.visible) {
                        topologyDirty = true;
                        break;
                    }
                    List<Layer2InstanceManager.BakedModelHandle> meshes = ensureUploadedModel(mgr, managed.model);
                    if (meshes.isEmpty()) {
                        managed.dirty = false;
                        continue;
                    }
                    if (!syncManagedInstance(managed, mgr, meshes, false)) {
                        break;
                    }
                }
            }
            if (!topologyDirty) {
                return;
            }
        }

        mgr.beginDynamicInstancesReset();
        synchronized (instanceLock) {
            topologyDirty = false;
            anyInstanceChanged = false;
            int i = 0;
            while (i < instances.size()) {
                ManagedInstance<?> managed = instances.get(i);
                if (managed.deleted) {
                    int last = instances.size() - 1;
                    if (i != last) {
                        instances.set(i, instances.get(last));
                    }
                    instances.remove(last);
                    continue;
                }
                i++;
                if (!managed.visible) {
                    continue;
                }
                List<Layer2InstanceManager.BakedModelHandle> meshes = ensureUploadedModel(mgr, managed.model);
                if (meshes.isEmpty()) {
                    managed.dirty = false;
                    continue;
                }
                syncManagedInstance(managed, mgr, meshes, true);
            }
        }
    }

    private boolean syncManagedInstance(
        ManagedInstance<?> managed,
        Layer2InstanceManager mgr,
        List<Layer2InstanceManager.BakedModelHandle> meshes,
        boolean allocateNew
    ) {
        int lightPacked = (managed.instance instanceof ColoredLitInstance cl) ? cl.light : 0x00F000F0;
        boolean hasKinetic = false;
        float velRadPerTick = 0.0f;
        float phaseRad = 0.0f;

        if (managed.instance instanceof TransformedInstance ti) {
            setEmbeddingBase(managed);
            scratchMat.mul(ti.pose);
        } else if (managed.instance instanceof PosedInstance pi) {
            setEmbeddingBase(managed);
            scratchMat.mul(pi.pose);
        } else if (managed.instance instanceof OrientedInstance oi) {
            setEmbeddingBase(managed);
            scratchMat.translate(oi.posX, oi.posY, oi.posZ);
            scratchMat.translate(oi.pivotX, oi.pivotY, oi.pivotZ);
            scratchMat.rotate(oi.rotation);
            scratchMat.translate(-oi.pivotX, -oi.pivotY, -oi.pivotZ);
        } else {
            CustomAccessor acc = CUSTOM_ACCESSORS.get(managed.instance.getClass());
            if (acc == null || !acc.valid) {
                managed.dirty = false;
                return !allocateNew;
            }
            setEmbeddingBase(managed);
            float px = acc.getX(managed.instance);
            float py = acc.getY(managed.instance);
            float pz = acc.getZ(managed.instance);
            Quaternionf rot = acc.getRotation(managed.instance);
            if (acc.isActor) {
                lightPacked = acc.getActorLight(managed.instance);
            }

            if (acc.hasKinetic) {
                // Match Create rotating.vert exact math:
                // rotateByQuaternion(rotateByQuaternion(v - .5, rot), kineticRot) + pos + .5
                scratchMat.translate(px + 0.5f, py + 0.5f, pz + 0.5f);
                if (rot != null) {
                    scratchMat.rotate(rot);
                }
                scratchMat.translate(-0.5f, -0.5f, -0.5f);

                float ax = acc.getAxisX(managed.instance);
                float ay = acc.getAxisY(managed.instance);
                float az = acc.getAxisZ(managed.instance);
                float aLen = (float) Math.sqrt(ax * ax + ay * ay + az * az);
                if (aLen > 1e-4f) {
                    scratchAxis.set(ax / aLen, ay / aLen, az / aLen);
                    if (rot != null) {
                        rot.conjugate(scratchQuatInv);
                        scratchQuatInv.transform(scratchAxis);
                    }
                    float speedDegPerSec = acc.getSpeed(managed.instance);
                    float offsetDeg = acc.getOffset(managed.instance);
                    velRadPerTick = (float) Math.toRadians(speedDegPerSec * 0.05f);
                    phaseRad = (float) Math.toRadians(offsetDeg);
                    hasKinetic = true;
                }
            } else {
                scratchMat.translate(px, py, pz);
                if (rot != null) {
                    scratchMat.translate(0.5f, 0.5f, 0.5f);
                    scratchMat.rotate(rot);
                    scratchMat.translate(-0.5f, -0.5f, -0.5f);
                }
            }
        }

        if (allocateNew) {
            int poseId = mgr.allocatePoseTransform(
                scratchMat.m00(), scratchMat.m10(), scratchMat.m20(), scratchMat.m30(),
                scratchMat.m01(), scratchMat.m11(), scratchMat.m21(), scratchMat.m31(),
                scratchMat.m02(), scratchMat.m12(), scratchMat.m22(), scratchMat.m32()
            );
            int kineticId = -1;
            if (hasKinetic) {
                kineticId = mgr.addKineticInstanceVec(
                    poseId,
                    scratchAxis.x, scratchAxis.y, scratchAxis.z,
                    0,
                    velRadPerTick,
                    phaseRad,
                    0.5f, 0.5f, 0.5f,
                    Layer2InstanceManager.RAW_ATLAS_MATERIAL_ID,
                    0xFFFFFFFF,
                    lightPacked
                );
            }
            int kineticPlusOne = kineticId >= 0 ? (kineticId + 1) : 0;
            int firstInst = -1;
            for (int m = 0; m < meshes.size(); m++) {
                int idx = mgr.addInstance(
                    meshes.get(m),
                    poseId,
                    Layer2InstanceManager.RAW_ATLAS_MATERIAL_ID,
                    lightPacked,
                    kineticPlusOne
                );
                if (m == 0) {
                    firstInst = idx;
                }
            }
            managed.poseId = poseId;
            managed.kineticId = kineticId;
            managed.firstInstId = firstInst;
            managed.instCount = meshes.size();
            managed.dirty = false;
            return true;
        }

        if (managed.poseId < 0
            || managed.firstInstId < 0
            || managed.instCount != meshes.size()
            || hasKinetic != (managed.kineticId >= 0)) {
            topologyDirty = true;
            return false;
        }
        mgr.updatePoseTransform(
            managed.poseId,
            scratchMat.m00(), scratchMat.m10(), scratchMat.m20(), scratchMat.m30(),
            scratchMat.m01(), scratchMat.m11(), scratchMat.m21(), scratchMat.m31(),
            scratchMat.m02(), scratchMat.m12(), scratchMat.m22(), scratchMat.m32()
        );
        if (hasKinetic) {
            mgr.updateKineticInstanceVec(
                managed.kineticId,
                managed.poseId,
                scratchAxis.x, scratchAxis.y, scratchAxis.z,
                0,
                velRadPerTick,
                phaseRad,
                0.5f, 0.5f, 0.5f,
                Layer2InstanceManager.RAW_ATLAS_MATERIAL_ID,
                0xFFFFFFFF,
                lightPacked
            );
        }
        for (int m = 0; m < managed.instCount; m++) {
            mgr.updateInstanceLight(managed.firstInstId + m, lightPacked);
        }
        managed.dirty = false;
        return true;
    }

    private void setEmbeddingBase(ManagedInstance<?> managed) {
        scratchMat.identity();
        if (managed.embeddingOrigin != null) {
            scratchMat.translate(
                managed.embeddingOrigin.getX() - renderOrigin.getX(),
                managed.embeddingOrigin.getY() - renderOrigin.getY(),
                managed.embeddingOrigin.getZ() - renderOrigin.getZ()
            );
        } else if (managed.embeddingMatrix != null) {
            scratchMat.set(managed.embeddingMatrix);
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
            if (mesh.indexCount() == (vc / 4) * 6 && vc >= 4 && (vc % 4) == 0) {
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
            } else {
                int triVertCount = (vc / 3) * 3;
                if (triVertCount >= 3) {
                    float[] raw = new float[triVertCount * 8];
                    ArrayVertexSink sink = new ArrayVertexSink(triVertCount, raw);
                    mesh.write(sink);
                    handles.add(mgr.registerBakedTriangles(raw, triVertCount));
                }
            }
        }
        modelCache.put(model, handles);
        return handles;
    }

    private static void copyVert(float[] src, int sIdx, float[] dst, int dIdx) {
        System.arraycopy(src, sIdx * 8, dst, dIdx * 8, 8);
    }

    private static final class CustomAccessor {
        final boolean valid;
        final boolean hasKinetic;
        final boolean isActor;
        final MethodHandle getX, getY, getZ;
        final MethodHandle getRotation;
        final MethodHandle getAxisX, getAxisY, getAxisZ;
        final MethodHandle getSpeed, getOffset;
        final MethodHandle getBlockLight, getSkyLight;

        private CustomAccessor(
            boolean valid,
            boolean hasKinetic,
            boolean isActor,
            MethodHandle getX,
            MethodHandle getY,
            MethodHandle getZ,
            MethodHandle getRotation,
            MethodHandle getAxisX,
            MethodHandle getAxisY,
            MethodHandle getAxisZ,
            MethodHandle getSpeed,
            MethodHandle getOffset,
            MethodHandle getBlockLight,
            MethodHandle getSkyLight
        ) {
            this.valid = valid;
            this.hasKinetic = hasKinetic;
            this.isActor = isActor;
            this.getX = getX;
            this.getY = getY;
            this.getZ = getZ;
            this.getRotation = getRotation;
            this.getAxisX = getAxisX;
            this.getAxisY = getAxisY;
            this.getAxisZ = getAxisZ;
            this.getSpeed = getSpeed;
            this.getOffset = getOffset;
            this.getBlockLight = getBlockLight;
            this.getSkyLight = getSkyLight;
        }

        static CustomAccessor inspect(Class<?> cls) {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            MethodHandle gx = findGetter(lookup, cls, "x", float.class);
            MethodHandle gy = findGetter(lookup, cls, "y", float.class);
            MethodHandle gz = findGetter(lookup, cls, "z", float.class);
            if (gx == null || gy == null || gz == null) {
                return new CustomAccessor(false, false, false, null, null, null, null, null, null, null, null, null, null, null);
            }
            MethodHandle gRot = findGetter(lookup, cls, "rotation", Quaternionf.class);
            MethodHandle gAx = findGetter(lookup, cls, "rotationAxisX", byte.class);
            MethodHandle gAy = findGetter(lookup, cls, "rotationAxisY", byte.class);
            MethodHandle gAz = findGetter(lookup, cls, "rotationAxisZ", byte.class);
            MethodHandle gSpd = findGetter(lookup, cls, "rotationalSpeed", float.class);
            if (gSpd == null) {
                gSpd = findGetter(lookup, cls, "speed", float.class);
            }
            MethodHandle gOff = findGetter(lookup, cls, "rotationOffset", float.class);
            MethodHandle gBlk = findGetter(lookup, cls, "blockLight", byte.class);
            MethodHandle gSky = findGetter(lookup, cls, "skyLight", byte.class);
            boolean kinetic = (gAx != null && gAy != null && gAz != null && gSpd != null);
            boolean actor = (gBlk != null && gSky != null);
            return new CustomAccessor(true, kinetic, actor, gx, gy, gz, gRot, gAx, gAy, gAz, gSpd, gOff, gBlk, gSky);
        }

        private static MethodHandle findGetter(MethodHandles.Lookup lookup, Class<?> cls, String name, Class<?> type) {
            try {
                return lookup.findGetter(cls, name, type);
            } catch (Throwable ignored) {
                return null;
            }
        }

        float getX(Object inst) {
            try { return (float) getX.invoke(inst); } catch (Throwable t) { return 0.0f; }
        }
        float getY(Object inst) {
            try { return (float) getY.invoke(inst); } catch (Throwable t) { return 0.0f; }
        }
        float getZ(Object inst) {
            try { return (float) getZ.invoke(inst); } catch (Throwable t) { return 0.0f; }
        }
        Quaternionf getRotation(Object inst) {
            if (getRotation == null) return null;
            try { return (Quaternionf) getRotation.invoke(inst); } catch (Throwable t) { return null; }
        }
        float getAxisX(Object inst) {
            try { return (float) (byte) getAxisX.invoke(inst); } catch (Throwable t) { return 0.0f; }
        }
        float getAxisY(Object inst) {
            try { return (float) (byte) getAxisY.invoke(inst); } catch (Throwable t) { return 1.0f; }
        }
        float getAxisZ(Object inst) {
            try { return (float) (byte) getAxisZ.invoke(inst); } catch (Throwable t) { return 0.0f; }
        }
        float getSpeed(Object inst) {
            try { return (float) getSpeed.invoke(inst); } catch (Throwable t) { return 0.0f; }
        }
        float getOffset(Object inst) {
            if (getOffset == null) return 0.0f;
            try { return (float) getOffset.invoke(inst); } catch (Throwable t) { return 0.0f; }
        }
        int getActorLight(Object inst) {
            try {
                int bl = ((byte) getBlockLight.invoke(inst)) & 0xF;
                int sl = ((byte) getSkyLight.invoke(inst)) & 0xF;
                return (sl << 20) | (bl << 4);
            } catch (Throwable t) {
                return 0x00F000F0;
            }
        }
    }

    private final class EngineVisualizationContext implements VisualEmbedding {
        private final Matrix4f localEmbedding;
        private Vec3i embeddingOrigin;

        EngineVisualizationContext(Vec3i originOffset) {
            if (originOffset != null) {
                this.embeddingOrigin = originOffset;
                this.localEmbedding = null;
            } else {
                this.embeddingOrigin = null;
                this.localEmbedding = null;
            }
        }

        @Override
        public InstancerProvider instancerProvider() {
            return new InstancerProvider() {
                @Override
                public <I extends Instance> Instancer<I> instancer(InstanceType<I> type, Model model, int bias) {
                    return new EngineInstancer<>(type, model, embeddingOrigin, localEmbedding);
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
            this.embeddingOrigin = null;
            if (this.localEmbedding != null) {
                this.localEmbedding.set(pose);
            }
        }

        @Override
        public void delete() {
        }
    }

    private final class EngineInstancer<I extends Instance> implements Instancer<I> {
        private final InstanceType<I> type;
        private final Model model;
        private final Vec3i embeddingOrigin;
        private final Matrix4fc embedding;

        EngineInstancer(InstanceType<I> type, Model model, Vec3i embeddingOrigin, Matrix4fc embedding) {
            this.type = type;
            this.model = model;
            this.embeddingOrigin = embeddingOrigin;
            this.embedding = embedding;
        }

        @Override
        public I createInstance() {
            ManagedInstance<I> managed = new ManagedInstance<>(IrisOptimizeFlywheelEngine.this, model, embeddingOrigin, embedding);
            I inst = type.create(managed);
            managed.instance = inst;
            synchronized (instanceLock) {
                instances.add(managed);
                topologyDirty = true;
            }
            return inst;
        }

        @Override
        public void stealInstance(I instance) {
            if (instance != null && instance.handle() instanceof ManagedInstance<?> old) {
                @SuppressWarnings("unchecked")
                ManagedInstance<I> cast = (ManagedInstance<I>) old;
                cast.deleted = false;
                cast.dirty = true;
                topologyDirty = true;
            }
        }
    }

    private static final class ManagedInstance<I extends Instance> implements InstanceHandle {
        final IrisOptimizeFlywheelEngine owner;
        final Model model;
        final Vec3i embeddingOrigin;
        final Matrix4fc embeddingMatrix;
        I instance;
        boolean visible = true;
        boolean deleted;
        volatile boolean dirty = true;
        int poseId = -1;
        int kineticId = -1;
        int firstInstId = -1;
        int instCount;

        ManagedInstance(
            IrisOptimizeFlywheelEngine owner,
            Model model,
            Vec3i embeddingOrigin,
            Matrix4fc embeddingMatrix
        ) {
            this.owner = owner;
            this.model = model;
            this.embeddingOrigin = embeddingOrigin;
            this.embeddingMatrix = embeddingMatrix;
        }

        @Override
        public void setChanged() {
            this.dirty = true;
            owner.anyInstanceChanged = true;
        }

        @Override
        public void setDeleted() {
            this.deleted = true;
            owner.topologyDirty = true;
        }

        @Override
        public void setVisible(boolean visible) {
            if (this.visible != visible) {
                this.visible = visible;
                owner.topologyDirty = true;
            }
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
