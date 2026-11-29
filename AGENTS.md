# AGENTS.md — あいりすおぷてぃまいず！ Coding Agent Rules & Project Guardrails

## 1. Single Source of Truth
* [`SPEC.md`](SPEC.md) **(v2.2)** is the authoritative specification for architecture, data layouts, pipeline passes, binding tables, quality gates, and roadmap phases.
* Do NOT reintroduce superseded v2.0 designs (24-byte `SubVoxelQuad`, `1/4096` fixed-point, stored octahedral normals in `SubVoxelQuad`, `gl_VertexID >> 2`, `gl_PrimitiveID` for Layer 1, non-constant sampler array indexing, static world/camera subtraction on camera move, or non-empty-only Sparse Light Pool).
* Keep Mixin boundary contracts pinned to **Minecraft `1.21.1`**, **Java `21+`**, **Sodium `0.6.13`**, and **Flywheel `1.0.7`**.

## 2. Strict Module Separation
* `core-gl` and `pipeline` MUST remain pure **Java 21 + LWJGL** with **ZERO imports** from Minecraft (`net.minecraft.*`), Sodium (`net.caffeinemc.*`), Fabric/NeoForge loader APIs, or Flywheel.
* `mc-bridge` Mixins must act strictly as thin adapters pushing Minecraft/Sodium/Flywheel data into off-heap buffers and invoking `pipeline` / `core-gl`.
* Keep `lighting_common.glsl` (shared between Pass 6 Deferred Compute Resolve and Pass 8 Forward OIT/Water) and `fp16_types.glsl` (`#ifdef USE_FP16` type aliases) as single-source headers in `shader-spec`—never duplicate shader files for FP16 or forward lighting.

## 3. Zero-Allocation, Camera-Relative & Non-Blocking GL Discipline
* **Zero per-frame GC allocation:** NEVER allocate `Matrix4f`, `Vector3f`, `PoseStack`, arrays, or boxed objects inside the render loop. Operate directly on off-heap SoA buffers via LWJGL `MemoryUtil`.
* **Camera-relative separation:**
  * Static geometry (`Layer 1a/1b/1c`, Layer 2 static instances, voxel masks, Sparse Light Pool) MUST stay in section-local coordinates and NEVER be rewritten when the camera moves; relativize on the GPU via `SectionTableBuffer` (`SectionInfo.origin`) + `FrameUBO` (`camBlock`, `camFrac`, `camDeltaToPrev`).
  * Only Layer 3 dynamic per-frame data (`PoseTransform`, `VertexConsumer` vertices, particles) is relativized on CPU via `double` subtraction to camera-relative FP32.
* **Non-blocking OpenGL driver rules:**
  * **NO Shared Contexts** and **ZERO OpenGL calls on worker threads**.
  * **NO `GL_MAP_COHERENT_BIT`**: map persistent staging/ring buffers with `GL_MAP_PERSISTENT_BIT | GL_MAP_WRITE_BIT | GL_MAP_FLUSH_EXPLICIT_BIT`.
  * **NO CPU reads from Write-Combining (WC) mapped memory** (compute hashes/validation on non-WC temporary buffers).
  * **Single flush per buffer per frame**: flush modified ranges once in Pass 1 (Frame Prologue) via `glFlushMappedNamedBufferRange` before `glCopyNamedBufferSubData` DMA transfers.
  * Minimize `glUniform*`: pass frame constants via `FrameUBO` (`std140`, `binding = 0`) and limit `glProgramUniform1ui` / `glBindBufferRange` to 1–4 `uint` dispatch/draw offsets.

## 4. OpenGL 4.6 Core & Hardware Minimum Limits
* **2-stage GLFW fallback:** `GLFWMixin` requests `4.6 Core`; if `glfwCreateWindow` returns `NULL`, clear error, revert hints to `3.2 Core`, retry window creation, and lock state to `FALLBACK_SODIUM` (bypassing all renderer hooks). Also transition to `FALLBACK_SODIUM` if post-context checks fail.
* **Pass-local bindings (`binding = 0..7`):** Every pass must adhere to §7.2 pass-local binding tables so NO shader stage ever exceeds:
  * `GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS >= 8`
  * `GL_MAX_VERTEX_SHADER_STORAGE_BLOCKS >= 8`
  * `GL_MAX_FRAGMENT_SHADER_STORAGE_BLOCKS >= 8`
  * `GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS >= 8`
  * `GL_MAX_COMPUTE_TEXTURE_IMAGE_UNITS >= 16`
  * `GL_MAX_SHADER_STORAGE_BLOCK_SIZE >= 128 MB`
* **No non-constant sampler array indexing:** Never index `sampler2DArray u_Bucket[5]` with a runtime variable in GLSL 460 Core. Use specialized single-bucket variants (Pass 6a) or `switch (bucketID)` with constant integer literals (Pass 6b), respecting the 16-unit compute texture limit degradation order.
* **32-bit V-Buffer compaction invariant:** Write exact 32-bit V-Buffer words `[31..8] visibleClusterIdx | [7..1] localPrimID | [0] flag` in `CompactedPrimBuffer` and pull via `gl_VertexID / 6` (Layer 1) or `gl_VertexID / 3` (Layer 2/3) to `flat out uint vVis`. Never use `gl_VertexID >> 2` or `gl_PrimitiveID`.

## 5. Mandatory Quality Gates
Before considering any task complete, run and pass all Gradle verification gates:

```bash
./gradlew check validateShaders lintShaders checkModuleBoundaries
```

* `check`: Java/JUnit tests verifying `std140`/`std430` struct byte sizes & offsets (`FrameUBO` 288B, `SectionInfo` 16B, `PackedAxisQuad` 12B, `SubVoxelQuad` 32B, `TranslucentQuad` 32B, `ClusterMeta` 32B, `PoseTransform` 96B, `KineticInstance` 64B, `VoxelBrick` 520B), pass-local binding counts (`<= 8` SSBOs, `<= 16` compute texture/image units), Render Graph DAG/pool/barriers, Sparse Light Pool eviction, and `SolidMask ⊆ ApproxMask`.
* `validateShaders`: `glslangValidator -G --target-env opengl` with zero errors and zero warnings (plus headless GL driver compile checks for optional mesh-shader / FP16 extensions).
* `lintShaders`: Static GLSL check failing on any non-constant sampler array index and enforcing single-source `fp16_types.glsl` / `lighting_common.glsl`.
* `checkModuleBoundaries`: Fails if `core-gl` or `pipeline` imports any Minecraft, Sodium, Loader, or Flywheel package.
* Runtime verification must keep synchronous `GL_KHR_debug` enabled (fail on `HIGH`/`MEDIUM` errors) and verify `glQueryCounter(GL_TIMESTAMP)` budgets (SPD Hi-Z `<= 0.15 ms`, Pass 5b Shadow Map total `<= 1.0 ms` @1440p).
