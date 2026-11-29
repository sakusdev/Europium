# Phase 0 Technical Spike — 「あいりすおぷてぃまいず！」

> **目的:** `SPEC.md` (v2.2 / M7) に基づき、実バイナリおよび実ソース（`jar tf` / `javap -p -s -c -v` / `-sources.jar`）から MC `1.21.1`・Sodium `0.6.13`・Flywheel `1.0.7` の公開/非公開境界、正確な FQCN、メソッド記述子、可視性、スレッドコンテキスト、Fabric / NeoForge 差分、および Mixin 境界契約を確定する。

---

## 1. 調査対象アーティファクト・ピン留めバージョン一覧

`gradle.properties` のピン留めバージョンと 1:1 対応する実取得アーティファクト（すべて MC `1.21.1` 向け）を検証した。

| 対象 | Maven Coordinate / URL | `-sources.jar` | 実バイトコードマッピング・備考 |
| :--- | :--- | :--- | :--- |
| **Sodium (Fabric)** | `maven.modrinth:sodium:mc1.21.1-0.6.13-fabric` (`https://api.modrinth.com/maven/...`) | 非公開 (HTTP 404) | `net.caffeinemc.mods.sodium.*` 独自シンボルは非難読化、MC参照は Intermediary (`net/minecraft/class_*`)。`javap -p -s -c -v` で解析。 |
| **Sodium (NeoForge)** | `maven.modrinth:sodium:mc1.21.1-0.6.13-neoforge` (`https://api.modrinth.com/maven/...`) | 非公開 (HTTP 404) | `net.caffeinemc.mods.sodium.*` + MC Mojmap (`net/minecraft/*`)。`javap -p -s -c -v` で解析。 |
| **Flywheel Common Mojmap API** | `dev.engine_room.flywheel:flywheel-common-mojmap-api-1.21.1:1.0.7` (`https://maven.createmod.net/`) | **公開 (HTTP 200)** | **`dev.engine_room.flywheel.api.*` と `dev.engine_room.flywheel.lib.*`（ローダー固有の `api.event.*` / `lib.model.baked.*` 除く）を Mojmap で同梱。** `:mc-bridge:common` の `compileOnly` に利用可能（`@gradle-scaffold` へ通知済み）。 |
| **Flywheel Fabric API / Impl** | `dev.engine_room.flywheel:flywheel-fabric-api-1.21.1:1.0.7` / `flywheel-fabric-1.21.1:1.0.7` | **公開 (HTTP 200)** | Fabric 用 `api.event.*`（`ReloadLevelRendererCallback`, `EndClientResourceReloadCallback`）および `impl`/`backend`（Intermediary）。 |
| **Flywheel NeoForge API / Impl** | `dev.engine_room.flywheel:flywheel-neoforge-api-1.21.1:1.0.7` / `flywheel-neoforge-1.21.1:1.0.7` | **公開 (HTTP 200)** | NeoForge 用 `api.event.*`（`ReloadLevelRendererEvent`, `EndClientResourceReloadEvent`）および `impl`/`backend`（Mojmap）。 |
| **Minecraft 1.21.1 (Mojmap)** | `net.minecraft:minecraft-merged:1.21.1-loom.mappings.1_21_1...` | — | `Window`, `LevelRenderer`, `TextureAtlas`, `AbstractTexture`, `TextureManager` を `javap -p -s -c` で解析。 |

> **バージョン宣言確認:**
> - `sodium` Fabric `fabric.mod.json`: `"version": "0.6.13+mc1.21.1"`, `"provides": ["indium"]`, `"breaks"` に `vulkanmod`, `optifabric`, `iris: "<1.8.7"` 等。
> - `sodium` NeoForge `META-INF/neoforge.mods.toml`: `version = "0.6.13+mc1.21.1"`, `neoforge = "[21.1.82,)"`, `provides = ["indium"]`。
> - `flywheel` `1.0.7` は Fabric (`"sodium": "<0.6.0-beta.2"` breaks) / NeoForge (`sodium "[0.6.0-beta.2,)"` optional) ともに Sodium 0.6.x 対応。

---

## 2. Sodium `0.6.13` チャンクメッシング検証（ワーカースレッド / ZERO GL Calls）

### 2.1 検証済みクラス・フィールド・メソッドシグネチャ一覧

*(Minecraft 型は Mojmap 表記。Fabric バイナリでは対応する Intermediary 名へ Loom が自動リマップする)*

| クラス (FQCN) | 親クラス / 実装 | 主要フィールド・メソッド・ディスクリプタ・可視性 |
| :--- | :--- | :--- |
| `net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderMeshingTask` | `extends ChunkBuilderTask<ChunkBuildOutput>` | `private final ChunkRenderContext renderContext;` (`L.../ChunkRenderContext;`)<br>`public ChunkBuilderMeshingTask(RenderSection, int, Vector3dc, ChunkRenderContext)` `(L.../RenderSection;ILorg/joml/Vector3dc;L.../ChunkRenderContext;)V`<br>`public ChunkBuildOutput execute(ChunkBuildContext, CancellationToken)` `(L.../ChunkBuildContext;L.../CancellationToken;)L.../ChunkBuildOutput;`<br>`public int getEffort()` `()I` (`10`) |
| `net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildContext` | `Object` | `public final ChunkBuildBuffers buffers;` (`L.../ChunkBuildBuffers;`)<br>`public final BlockRenderCache cache;` (`L.../BlockRenderCache;`)<br>`public ChunkBuildContext(ClientLevel, ChunkVertexType)` `(Lnet/minecraft/client/multiplayer/ClientLevel;L.../ChunkVertexType;)V`<br>`public void cleanup()` `()V` |
| `net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput` | `extends ChunkSortOutput` (`extends BuilderTaskOutput`) | `public final BuiltSectionInfo info;` (`L.../BuiltSectionInfo;`)<br>`public final TranslucentData translucentData;` (`L.../TranslucentData;`)<br>`public final Map<TerrainRenderPass, BuiltSectionMeshParts> meshes;` (`Ljava/util/Map;`)<br>`public ChunkBuildOutput(RenderSection, int, TranslucentData, BuiltSectionInfo, Map<TerrainRenderPass, BuiltSectionMeshParts>)`<br>`public BuiltSectionMeshParts getMesh(TerrainRenderPass)` `(L.../TerrainRenderPass;)L.../BuiltSectionMeshParts;`<br>`public void destroy()` `()V` |
| `net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildBuffers` | `Object` | `private final Reference2ReferenceOpenHashMap<TerrainRenderPass, BakedChunkModelBuilder> builders;`<br>`private final ChunkVertexType vertexType;`<br>`public void init(BuiltSectionInfo.Builder, int)` `(L.../BuiltSectionInfo$Builder;I)V`<br>`public ChunkModelBuilder get(Material)` / `public ChunkModelBuilder get(TerrainRenderPass)`<br>`public BuiltSectionMeshParts createMesh(TerrainRenderPass, boolean)` `(L.../TerrainRenderPass;Z)L.../BuiltSectionMeshParts;`<br>`public void destroy()` `()V` |
| `net.caffeinemc.mods.sodium.client.render.chunk.data.BuiltSectionMeshParts` | `Object` | `private final int[] vertexCounts;` (`[I`) — `ModelQuadFacing.COUNT` (=7) 長<br>`private final NativeBuffer buffer;` (`L.../NativeBuffer;`)<br>`public NativeBuffer getVertexData()` `()L.../NativeBuffer;`<br>`public int[] getVertexCounts()` `()[I` |
| `net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer` | `extends AbstractBlockRenderContext` | `private ChunkBuildBuffers buffers;`<br>`private final ChunkVertexEncoder.Vertex[] vertices;` (`[L.../ChunkVertexEncoder$Vertex;`)<br>`private final Vector3f posOffset;`<br>`public void prepare(ChunkBuildBuffers, LevelSlice, TranslucentGeometryCollector)`<br>`public void release()` `()V`<br>`public void renderModel(BakedModel, BlockState, BlockPos, BlockPos)` `(L.../BakedModel;L.../BlockState;L.../BlockPos;L.../BlockPos;)V`<br>`protected void processQuad(MutableQuadViewImpl)` `(L.../MutableQuadViewImpl;)V`<br>`private void bufferQuad(MutableQuadViewImpl, float[], Material)` `(L.../MutableQuadViewImpl;[FL.../Material;)V` |
| `net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.FluidRenderer` | `public abstract class` | `public abstract void render(LevelSlice, BlockState, FluidState, BlockPos, BlockPos, TranslucentGeometryCollector, ChunkBuildBuffers)` `(L.../LevelSlice;L.../BlockState;L.../FluidState;L.../BlockPos;L.../BlockPos;L.../TranslucentGeometryCollector;L.../ChunkBuildBuffers;)V` |
| `net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.DefaultFluidRenderer` | `Object` | `public void render(LevelSlice, BlockState, FluidState, BlockPos, BlockPos, TranslucentGeometryCollector, ChunkModelBuilder, Material, ColorProvider<FluidState>, TextureAtlasSprite[])`<br>`private void updateQuad(...)` / `private void writeQuad(...)` |
| `net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass` | `Object` | `private final RenderType renderType;`, `private final boolean isTranslucent;`, `private final boolean fragmentDiscard;`<br>`public boolean isTranslucent()` `()Z`, `public boolean supportsFragmentDiscard()` `()Z`, `public void startDrawing()` `()V`, `public void endDrawing()` `()V` |
| `net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses` | `Object` | `public static final TerrainRenderPass SOLID;` (`RenderType.solid()`, translucent=false, discard=false)<br>`public static final TerrainRenderPass CUTOUT;` (`RenderType.cutoutMipped()`, translucent=false, discard=true)<br>`public static final TerrainRenderPass TRANSLUCENT;` (`RenderType.translucent()`, translucent=true, discard=false)<br>`public static final TerrainRenderPass[] ALL;` (`[SOLID, CUTOUT, TRANSLUCENT]`) |
| `net.caffeinemc.mods.sodium.client.render.chunk.terrain.material.DefaultMaterials` | `Object` | `SOLID`, `CUTOUT`, `CUTOUT_MIPPED` (どちらも `CUTOUT` pass), `TRANSLUCENT`, `TRIPWIRE` (`TRANSLUCENT` pass)<br>`public static Material forBlockState(BlockState)` / `forFluidState(FluidState)` / `forRenderLayer(RenderType)` |
| `net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.impl.CompactChunkVertex` | `implements ChunkVertexType` | `STRIDE = 20` bytes/vertex。`normalizePosition(x) = (x + 8.0f) / 32.0f` (範囲 `[-8, 24)` を 20-bit 量子化、`1/32768` 精度)。`ChunkMeshFormats.COMPACT` として固定使用。 |

### 2.2 呼び出し・スレッドコンテキスト実測結果

1. **`ChunkBuilder` ワーカープール (`net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkBuilder`)**:
   - スレッド名 `"Chunk Render Task Executor #<id>"` (`ChunkBuilder$WorkerRunnable`) が専有の `ChunkBuildContext`（`buffers` + `cache`）を持ち、`ChunkBuilderMeshingTask.execute(context, cancellation)` を実行する。
   - **重要発見（メインスレッド横取りパス）:** `ChunkBuilder.tryStealTask(ChunkJob)` はメインスレッド上の `ChunkJobCollector.awaitCompletion(ChunkBuilder)`（ブロック待機、例: プレイヤー近傍/即時チャンク更新）から呼ばれ、`localContext` を使って **`ChunkBuilderMeshingTask.execute` をメインスレッドでも実行する**。したがって、メッシング中のフックはスレッドローカル/タスクローカルな状態（`ChunkBuildContext` や `execute()` 内ローカル生成オブジェクト）に閉じ込め、**かつワーカー上では GL 関数を一切呼ばない**設計が必須。
2. **`ChunkBuilderMeshingTask.execute` 内部フロー（バイトコードオフセット確認）**:
   - `buffers.init(infoBuilder, render.getSectionIndex())` → `cache.init(renderContext)` → `LevelSlice slice = cache.getWorldSlice()`
   - `blockRenderer.prepare(buffers, slice, collector)`
   - `16 × 16 × 16` ループ（`CancellationToken.isCancelled()` を Y ループ先頭でチェック）:
     * `RenderShape.MODEL` → `blockRenderer.renderModel(model, state, worldPos, localPos)`（内部で `processQuad` → `bufferQuad` → `ChunkMeshBufferBuilder.push`）
     * `!fluidState.isEmpty()` → `fluidRenderer.render(slice, state, fluidState, worldPos, localPos, collector, buffers)`
     * `state.hasBlockEntity()` → `BuiltSectionInfo.Builder.addBlockEntity(...)`
     * `state.isSolidRender(slice, worldPos)` → `VisGraph.setOpaque(worldPos)`
   - ループ後: `PlatformLevelRenderHooks.INSTANCE.runChunkMeshAppenders(...)`（Mod の追加チャンクジオメトリを `ChunkModelBuilder.asFallbackVertexConsumer` 経由で受領）
   - `blockRenderer.release()`
   - `DefaultTerrainRenderPasses.ALL`（`SOLID`, `CUTOUT`, `TRANSLUCENT`）を巡回し `buffers.createMesh(pass, needsDirectionMixing)` で `BuiltSectionMeshParts`（`NativeBuffer` + `int[7] vertexCounts`）を生成。
   - キャンセル時は各 `BuiltSectionMeshParts.getVertexData().free()` を呼んで `null` 返却。
   - `new ChunkBuildOutput(render, submitTime, translucentData, info, meshes)` を返却。

### 2.3 Layer 1a / 1b / 1c および Voxel Mask 抽出フック戦略（Zero GL Calls）

| 抽出対象 | フォーマット (SPEC v2.2) | 最適フック境界・生成方式 |
| :--- | :--- | :--- |
| **`SolidMask` / `ApproxMask`** | `520B/section` (`uvec2` summary + `uvec2[64]` Morton bricks) | **`ChunkBuilderMeshingTask.execute`** の `16×16×16` 走査ループ（`L229` `slice.getBlockState` 付近、またはタスク先頭で `LevelSlice` から直接走査）に `@Inject`。`BlockState.isSolidRender` / `canOcclude` / `CollisionShape` 判定（C6: full opaque cube vs leaves/slabs>=50%）を **純粋 Java 64-bit SWAR** で構築し、CPU オフヒープ一時バッファへ出力。 |
| **Layer 1a (`PackedAxisQuad`, 12B)** | `posAndSize`, `materialAndUV`, `sectionAndMeta` (20-bit `chunkSectionID`) | フルブロックの軸並行面判定と Greedy Meshing は **`ChunkBuilderMeshingTask.execute`** 内で `LevelSlice` から直接 SWAR 実行するか、もしくは **`BlockRenderer.bufferQuad`**（`allowDowngrade` 後・`ChunkMeshBufferBuilder.push` 直前）で軸並行フルブロック面と非フルブロック面を振り分けるハイブリッド構成にする。Mod のカスタム `BakedModel`（`FabricBakedModel.emitBlockQuads` / NeoForge `ModelData`）も漏らさないため、`BlockRenderer.bufferQuad` + `ChunkVertexConsumer.potentiallyEndVertex`（Mod ChunkMeshAppender 用）での捕捉を標準とし、単純立方体ブロックのみ Greedy パスへ流すのが最も安全。 |
| **Layer 1b (`SubVoxelQuad`, 32B)** | C1 準拠 `w0..w7`（`p0` `[-8, 24)` / `e1,e2` `±16` `1/2048` 精度、20-bit `chunkSectionID`、アフィン UV、法線非格納） | **`BlockRenderer.bufferQuad`**（`ChunkMeshBufferBuilder.push(vertices, materialBits)` を `@Redirect` / `@Inject` でインターセプト、または `ChunkBuildContext` 拡張インタフェースに専用 CPU ビルドバッファを持たせる）。`vertices[0..3]` のローカル座標範囲は Sodium 自身が `[-8, 24)` で正規化している（`CompactChunkVertex.normalizePosition`）ため C1 の `[-8, 24)`・`1/2048` 固定小数点と完全に一致する。非平行四辺形は 2 クワッド分割し、24 クワッド超ブロック（同一 `BlockPos` 内）は Layer 2 メッシュレット候補へ分離する。 |
| **Layer 1c (`TranslucentQuad`, 32B)** | M1 準拠（水・溶岩の 4 隅 8-bit 高さ・2D 流速ベクトル + ガラス/氷透過クワッド） | 透過ブロックは `BlockRenderer.bufferQuad`（`pass == DefaultTerrainRenderPasses.TRANSLUCENT`）から、流体は **`DefaultFluidRenderer.writeQuad`**（および `updateQuad` での 4 隅高さ `c1..c4` と `fluidState.getFlow` の 2D 流速 `flowX/flowZ`）から捕捉する。NeoForge/Fabric のカスタム `FluidRenderer`（例: Create 液体）は `FluidRenderer.render` が `ChunkBuildBuffers.get(material)` を経由するため `ChunkVertexConsumer` / `ChunkMeshBufferBuilder` 側でも透過クワッドとしてフォールバック捕捉可能。 |
| **Staging 受け渡し契約** | Off-heap CPU バッファ → Lock-free Staging Copy | `ChunkBuildOutput` を Duck-interface（`IrisOptSectionPayloadHolder`）で拡張し、ワーカー上で構築した CPU オフヒープ配列（Layer 1a/1b/1c + `ClusterMeta` + `SolidMask` + `ApproxMask`）を `ChunkBuildOutput` に保持させる。**ワーカーでは OpenGL 呼び出し・WC メモリ読み取りを一切行わない。** `FALLBACK_SODIUM` 時はフックを早期 `return` し、`meshes` を Sodium 標準のまま生成させる（Active 時は Sodium 側の `meshes` 生成自体をスキップしメモリ重複を防ぐ選択も可能だが、Phase 1 MVP では安全確認後に段階無効化する）。 |

> **キャンセル・メモリ解放契約:** `ChunkBuilderMeshingTask.execute` のキャンセル分岐（bytecode 664–686）および `ChunkBuildOutput.destroy()`（`RenderSectionManager.uploadChunks()` / `destroy()` で必ず呼ばれる）で、拡張 CPU オフヒープバッファも確実に解放（`MemoryUtil.memFree` またはスレッドプール再利用）し、リークをゼロにする。

---

## 3. Sodium `0.6.13` レンダリング・セクションライフサイクル検証

### 3.1 検証済みクラス・シグネチャ一覧

| クラス (FQCN) | 主要フィールド・メソッド・ディスクリプタ・役割 |
| :--- | :--- |
| `net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager` | `private final ChunkBuilder builder;`<br>`private final RenderRegionManager regions;`<br>`private final Long2ReferenceMap<RenderSection> sectionByPosition;`<br>`private final ConcurrentLinkedDeque<ChunkJobResult<? extends BuilderTaskOutput>> buildResults;`<br>`private final ChunkRenderer chunkRenderer;` (`DefaultChunkRenderer` 実装)<br>`public void onSectionAdded(int, int, int)` `(III)V` — セクション生成・`hasOnlyAir()` 判定<br>`public void onSectionRemoved(int, int, int)` `(III)V` — `sectionByPosition.remove`・`section.delete()`<br>`public void uploadChunks()` `()V` — メインスレッドで `collectChunkBuildResults()` → `processChunkBuildResults()` → `output.destroy()`<br>`private boolean processChunkBuildResults(ArrayList<BuilderTaskOutput>)` `(Ljava/util/ArrayList;)Z` — フィルタ後 `regions.uploadResults` と `updateSectionInfo` を実行<br>`public void renderLayer(ChunkRenderMatrices, TerrainRenderPass, double, double, double)` `(L.../ChunkRenderMatrices;L.../TerrainRenderPass;DDD)V`<br>`public void destroy()` `()V` — ワールドアンロード / リロード時の全破棄 |
| `net.caffeinemc.mods.sodium.client.render.chunk.RenderSection` | `private final RenderRegion region;`, `private final int sectionIndex;` (`0..255`), `chunkX`, `chunkY`, `chunkZ`, `private boolean built;`, `private boolean disposed;`<br>`public SectionPos getPosition()` `()Lnet/minecraft/core/SectionPos;`<br>`public int getOriginX/Y/Z()` `()I`, `public int getChunkX/Y/Z()` `()I`<br>`public boolean setInfo(BuiltSectionInfo)` `(L.../BuiltSectionInfo;)Z`<br>`public void delete()` `()V` |
| `net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion` | `REGION_WIDTH = 8`, `REGION_HEIGHT = 4`, `REGION_LENGTH = 8`, `REGION_SIZE = 256`（`8×4×8` セクション） |
| `net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegionManager` | `public void uploadResults(CommandList, Collection<BuilderTaskOutput>)` `(L.../CommandList;Ljava/util/Collection;)V` — `ChunkBuildOutput` の `BuiltSectionMeshParts` を `GlBufferArena` へアップロード<br>`public void delete(CommandList)` `(L.../CommandList;)V` |
| `net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer` | `extends ShaderChunkRenderer`<br>`public void render(ChunkRenderMatrices, CommandList, ChunkRenderListIterable, TerrainRenderPass, CameraTransform)` `(L.../ChunkRenderMatrices;L.../CommandList;L.../ChunkRenderListIterable;L.../TerrainRenderPass;L.../CameraTransform;)V`<br>6方向 + `UNASSIGNED` の `MultiDrawBatch` で `multiDrawElementsBaseVertex` を発行。 |
| `net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer` | `implements ChunkRenderer`<br>`protected void begin(TerrainRenderPass)` `(L.../TerrainRenderPass;)V` / `protected void end(TerrainRenderPass)` `(L.../TerrainRenderPass;)V` |
| `net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer` | `public void setLevel(ClientLevel)` / `private void loadLevel(ClientLevel)` / `private void unloadLevel()`<br>`public void setupTerrain(Camera, Viewport, boolean, boolean)`<br>`public void drawChunkLayer(RenderType, ChunkRenderMatrices, double, double, double)` (`RenderType.solid()` で `SOLID` + `CUTOUT` を連続描画、`RenderType.translucent()` で `TRANSLUCENT` を描画)<br>`public void renderBlockEntities(...)` |

### 3.2 `SectionTableBuffer`（20-bit `chunkSectionID`）ライフサイクルと Mixin 境界契約

1. **セクション登録 (`onSectionAdded(int x, int y, int z)` @ `RETURN`)**:
   - `sectionByPosition.get(SectionPos.asLong(x, y, z))` で取得した `RenderSection`（または `RenderSection` に `@Unique int irisOpt$sectionId` を保持）に対し、CPU 側アロケータから 20-bit `chunkSectionID`（`1..1_048_575`, `0` = 未ロード予約）を割り当てる。
   - `SectionGrid`（2のべき乗リング 3D 配列）へ `sectionID` を書き込み、`SectionInfo { ivec3 origin = (x*16, y*16, z*16); uint lightEntry; }` を初期化する（C3 準拠: 空セクションを含む全ロード済みセクションへ uniform light または Sparse Page を割り当て、**「非空セクションのみ」制限は設けない**）。
2. **セクション構築結果反映 (`RenderSectionManager.processChunkBuildResults(ArrayList<BuilderTaskOutput>)`)**:
   - **重要:** `filterChunkBuildResults(ArrayList)` により破棄済み（`isDisposed()`）または古い `submitTime` のタスクが除外された**後の** `List<BuilderTaskOutput>` に対して処理する。
   - `ACTIVE_GL46` 時:
     * `ChunkBuildOutput` に添付された CPU メッシュ（Layer 1a/1b/1c, `ClusterMeta`, `SolidMask`, `ApproxMask`）を `GpuFreeListAllocator` で確保したスロットへ配置し、本レンダラーの Persistent-Mapped `StagingRingBuffer` へ `memcpy`（GL呼び出しは Pass 1 Frame Prologue で `glFlushMappedNamedBufferRange` + `glCopyNamedBufferSubData` に一本化）。
     * `RenderRegionManager.uploadResults(...)` による Sodium 側 VBO/EBO アップロードは `ACTIVE_GL46` 時スキップ（`FALLBACK_SODIUM` 時は完全素通し）可能。ただし `updateSectionInfo(render, output.info)` は `globalBlockEntities` / `culledBlockEntities` / `animatedSprites` / `visibilityData` の維持のため必ず継続させる。
3. **セクション破棄 (`onSectionRemoved(int x, int y, int z)` @ `HEAD` かつ `RenderSectionManager.destroy()` @ `HEAD`)**:
   - `SectionGrid` の対応スロットを `0` に戻し、`chunkSectionID`・`GpuFreeListAllocator` 上の Layer 1a/1b/1c 領域・`SparseLightPool` ページ（`bit31 == 1` の場合 O(1) フリースタック返却）・Voxel Mask スロットをすべて解放する。
4. **Sodium チャンク描画バイパス契約**:
   - `DefaultChunkRenderer.render(...)`（または `RenderSectionManager.renderLayer(...)`）の `@Inject(method = "render", at = @At("HEAD"), cancellable = true)` で:
     * `if (RendererFallbackState.isFallbackSodium()) return;` → **`FALLBACK_SODIUM` 時は 100% 無干渉で Sodium 標準描画を実行。**
     * `ACTIVE_GL46` 時は `ci.cancel()` で Sodium の GLSL シェーダバインドと `multiDrawElementsBaseVertex` を完全バイパスし、Render Graph 側（Pass 3a/3b および Pass 8）で描画する。
     * 注意: Sodium の `LevelRendererMixin.renderSectionLayer` は `drawChunkLayer` 完了後に `PlatformLevelRenderHooks.getInstance().runChunkLayerEvents(...)` を呼んでいる（NeoForge `RenderLevelStageEvent` 等）。`LevelRendererMixin` ではなく `DefaultChunkRenderer.render` / `RenderSectionManager.renderLayer` 側でキャンセルすれば、他 Mod のチャンクレイヤーイベントの導線を壊さずに済む（または互換フック側で制御可能）。

---

## 4. GLFW コンテキストネゴシエーション (M4) & Minecraft フック (M5)

### 4.1 `com.mojang.blaze3d.platform.Window`（M4 2段階フォールバック）

`javap -p -s -c` で確認した `Window.<init>(WindowEventHandler, ScreenManager, DisplayData, String, String)V` の実際の処理順（バイトコードオフセット `181..296`）:

1. `GLFW.glfwDefaultWindowHints()`
2. `GLFW_CLIENT_API (139265) = GLFW_OPENGL_API (196609)`
3. `GLFW_CONTEXT_CREATION_API (139275) = GLFW_NATIVE_CONTEXT_API (221185)`
4. `GLFW_CONTEXT_VERSION_MAJOR (139266) = 3`
5. `GLFW_CONTEXT_VERSION_MINOR (139267) = 2`
6. `GLFW_OPENGL_PROFILE (139272) = GLFW_OPENGL_CORE_PROFILE (204801)`
7. `GLFW_OPENGL_FORWARD_COMPAT (139270) = 1`
8. `this.window = GLFW.glfwCreateWindow(width, height, title, monitor, 0L)`
9. `GLFW.glfwMakeContextCurrent(this.window)` → `GL.createCapabilities()`

#### Sodium との Mixin 衝突回避（実バイナリ検証で判明した重大事項）

Sodium `0.6.13` は既に `Window` へ 2 つの Mixin を適用している:
- `net.caffeinemc.mods.sodium.mixin.core.WindowMixin`: `@WrapOperation(method = "<init>", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwCreateWindow(IILjava/lang/CharSequence;JJ)J"), require = 0)`
- `net.caffeinemc.mods.sodium.mixin.workarounds.context_creation.WindowMixin`:
  * `@Redirect(method = "<init>", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwCreateWindow(IILjava/lang/CharSequence;JJ)J"), expect = 0, require = 0)`（Fabric/非アーリーウィンドウ用）
  * `@WrapOperation(method = "<init>", at = @At(value = "INVOKE", target = "Lnet/neoforged/fml/loading/ImmediateWindowHandler;setupMinecraftWindow(Ljava/util/function/IntSupplier;Ljava/util/function/IntSupplier;Ljava/util/function/Supplier;Ljava/util/function/LongSupplier;)J"), expect = 0, require = 0)`（NeoForge 用）
  * `@Inject(method = "<init>", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL;createCapabilities()Lorg/lwjgl/opengl/GLCapabilities;", shift = At.Shift.AFTER))`

**Mixin 境界契約 (M4):**
- **`@Redirect` は絶対に使わない**（Sodium の `@Redirect` と衝突し起動クラッシュするため）。必ず MixinExtras の **`@WrapOperation`** を使用する。
- **`GLFW.glfwCreateWindow` ラップ手順 (Fabric / EarlyWindow 無効環境)**:
  1. `GLFW.glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4); GLFW.glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 6); GLFW.glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE); GLFW.glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);`
  2. `long handle = original.call(width, height, title, monitor, share);`
  3. `if (handle == 0L)`:
     * `GLFW.glfwGetError(null)` で保留エラーをクリアし、ログ記録。
     * `GLFW.glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3); GLFW.glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 2); GLFW.glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE); GLFW.glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);`
     * `RendererFallbackState.lockFallbackSodium("glfwCreateWindow failed for OpenGL 4.6 Core");`
     * `handle = original.call(width, height, title, monitor, share);`
  4. `return handle;`
- **コンテキスト生成後検証 (`@Inject` at `GL.createCapabilities()` `At.Shift.AFTER`)**:
  * 既に `FALLBACK_SODIUM` でない場合、`GL11.glGetInteger(GL30.GL_MAJOR_VERSION/GL_MINOR_VERSION)`、必須機能（DSA / `GL_ARB_buffer_storage` / `GL_ARB_multi_draw_indirect` / `GL_ARB_indirect_parameters` (`GL_PARAMETER_BUFFER`) / Compute Shader / `GL_ARB_clip_control`）、および `GlCapabilityLimits`（`GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS >= 8`, `GL_MAX_VERTEX/FRAGMENT/COMPUTE_SHADER_STORAGE_BLOCKS >= 8`, `GL_MAX_COMPUTE_TEXTURE_IMAGE_UNITS >= 16`, `GL_MAX_SHADER_STORAGE_BLOCK_SIZE >= 128 MB`）を検証し、1つでも未達なら `RendererFallbackState.lockFallbackSodium(...)` へ遷移する。
- **NeoForge `ImmediateWindowHandler` リスクと緩和策**:
  * NeoForge では `fml.toml` の `earlyWindowControl = true`（既定）時、Mod の Mixin 読み込み前に `ImmediateWindowHandler` が GLFW ウィンドウを先行生成し、`Window.<init>` は `setupMinecraftWindow` 経由で既存ハンドルを受け取る。ドライバが既定で 4.6 Compatibility/Core 互換コンテキストを返せば上記 `GL.createCapabilities()` 後の検証を通過して `ACTIVE_GL46` になるが、macOS や厳格な Mesa/EGL 環境で 3.2 Core に固定された場合は `GL_MAJOR_VERSION < 4 || GL_MINOR_VERSION < 6` として自動検出し安全に `FALLBACK_SODIUM` へフォールバックする。さらに 4.6 強制が必要な環境向けには NeoForge 側の `earlyWindowControl = false` 案内、または Phase 1+ で FML `GraphicsBackend` / `ImmediateWindowProvider` 連携を検討する。

### 4.2 `net.minecraft.client.renderer.LevelRenderer` と Sodium の競合回避

`LevelRenderer` 実バイトコードおよび Sodium `LevelRendererMixin` の検査結果:

| メソッド (Mojmap) | ディスクリプタ | Sodium `0.6.13` の扱い | 本レンダラーのフック方針 |
| :--- | :--- | :--- | :--- |
| `renderLevel` | `(Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/GameRenderer;Lnet/minecraft/client/renderer/LightTexture;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V` | `@Inject` at `FIELD LevelRenderer;globalBlockEntities:Ljava/util/Set; BEFORE`（BlockEntity描画） | 重要な境界ラベル（バイトコード `L2906..L3951`）:<br>- `light_updates` (`LevelLightEngine.runLightUpdates()I`) 完了後: Frame Prologue / Flywheel `onStartLevelRender`<br>- `terrain` (`renderSectionLayer` `solid` → `cutoutMipped` → `cutout`)<br>- `entities` → `blockentities` → `destroyProgress` → `outline`<br>- `translucent` → `string` (`tripwire`) → `particles` → `clouds` → `weather` |
| `renderSectionLayer` | `(Lnet/minecraft/client/renderer/RenderType;DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V` | **`@Overwrite`**（`SodiumWorldRenderer.drawChunkLayer` + `PlatformLevelRenderHooks.runChunkLayerEvents` を呼ぶ） | **`@Overwrite` のため `LevelRenderer.renderSectionLayer` への `@Inject` は原則避ける。** 代わりに `SodiumWorldRenderer.drawChunkLayer` / `RenderSectionManager.renderLayer` / `DefaultChunkRenderer.render` をフックし、Render Graph の Pass 実行タイミング（`solid` 開始時に Pass 2a/3a/2b/3b/4/5/6、`translucent` 時に Pass 8 等）を統合制御する。 |
| `allChanged` | `()V` | `@Redirect` + `@Inject(RETURN)` (`SodiumWorldRenderer.reload()`) | リソースパック/描画距離変更時のリセット連動は `SodiumWorldRenderer.reload()` / `setLevel()` と同期させる。 |

### 4.3 `TextureAtlas.LOCATION_BLOCKS` OpenGL ID 抽出（M5 Phase 1 MVP 暫定経路）

`javap -p -s` 検証結果:
- `net.minecraft.client.renderer.texture.TextureAtlas`:
  * `public static final net.minecraft.resources.ResourceLocation LOCATION_BLOCKS;` (`Lnet/minecraft/resources/ResourceLocation;`)
  * `extends net.minecraft.client.renderer.texture.AbstractTexture`
- `net.minecraft.client.renderer.texture.AbstractTexture`:
  * `protected int id;` (`I`)
  * `public int getId()` `()I`（未割り当て時 `NOT_ASSIGNED = -1`、未生成なら `TextureUtil.generateTextureId()` を返す実装）
- `net.minecraft.client.renderer.texture.TextureManager`:
  * `public AbstractTexture getTexture(ResourceLocation)` `(Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/client/renderer/texture/AbstractTexture;`

**Phase 1 MVP 暫定取得パス（Render Thread 専用）:**
```java
AbstractTexture blockAtlas = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
int glTextureId = blockAtlas.getId(); // Pass 6a resolve_mvp.comp の binding へ渡す
```
> 取得した `glTextureId`（純粋 `int`）のみを `:pipeline` / `:core-gl` 側へ渡し、MC 型をコア層へ一切漏洩させない。

---

## 5. Flywheel `1.0.7` `Backend` SPI 検証 & Layer 2 / M3 統合設計

### 5.1 公開 `api` / `lib` vs 非公開 `impl` / `backend` の厳格な境界

`flywheel-common-mojmap-api-1.21.1:1.0.7`（`api` + `lib`）および `flywheel-fabric/neoforge-1.21.1:1.0.7`（`impl` + `backend`）のソース検査結果:

| パッケージ | アノテーション / 公開区分 | 外部 Backend 実装側の利用可否 |
| :--- | :--- | :--- |
| `dev.engine_room.flywheel.api.backend.*` (`Backend`, `Engine`, `RenderContext`, `BackendManager`) | `@BackendImplemented`（Backend 実装者が実装可。呼び出し側は非拡張） | **実装対象 SPI**（`Backend`, `Engine` を実装） |
| `dev.engine_room.flywheel.api.instance.*` (`InstancerProvider`, `Instancer`, `Instance`, `InstanceType`, `InstanceHandle`, `InstanceWriter`) | `InstancerProvider`, `Instancer`, `InstanceHandle` に `@BackendImplemented` | **実装/消費対象 SPI** |
| `dev.engine_room.flywheel.api.visualization.*` (`VisualizationManager`, `VisualManager`, `VisualizationContext`, `VisualEmbedding`) | `VisualizationManager` / `VisualManager` / `RenderDispatcher` は **`@ApiStatus.NonExtendable`**、`VisualizationContext` / `VisualEmbedding` は **`@BackendImplemented`** | `VisualizationContext`, `VisualEmbedding` を実装、`VisualizationManager` は読取のみ |
| `dev.engine_room.flywheel.api.registry.IdRegistry<T>` / `api.layout.*` / `api.task.TaskExecutor` | **`@ApiStatus.NonExtendable`** | 利用可（拡張禁止） |
| `dev.engine_room.flywheel.api.internal.*` / `dev.engine_room.flywheel.lib.internal.*` | **`@ApiStatus.Internal`** | **使用禁止** |
| `dev.engine_room.flywheel.lib.*` (`SimpleBackend`, `TransformedInstance`, `PosedInstance`, `OrientedInstance`, `ShadowInstance`, `InstanceTypes`, `QuadMesh`, `SimpleQuadMesh`, etc.) | 公開ヘルパーライブラリ | **利用可**（`SimpleBackend.builder()` で `Backend` 登録、`InstanceTypes` 参照） |
| `dev.engine_room.flywheel.impl.*` / `dev.engine_room.flywheel.backend.*` | 内部実装（API JAR に含まれない） | **絶対依存禁止**（コンパイル対象に含めない） |

### 5.2 主要 SPI シグネチャと実態確認（`RotatingInstance` 非存在の確認含む）

| 型 (FQCN) | 主要メンバ / シグネチャ |
| :--- | :--- |
| `dev.engine_room.flywheel.api.backend.Backend` | `IdRegistry<Backend> REGISTRY = FlwApiLink.INSTANCE.createIdRegistry();`<br>`Engine createEngine(LevelAccessor level);`<br>`int priority();`<br>`boolean isSupported();` |
| `dev.engine_room.flywheel.api.backend.BackendManager` | `static Backend currentBackend()`, `static boolean isBackendOn()`, `static Backend offBackend()`, `static Backend defaultBackend()` |
| `dev.engine_room.flywheel.lib.backend.SimpleBackend` | `SimpleBackend.builder().engineFactory(Function<LevelAccessor, Engine>).priority(int / IntSupplier).supported(BooleanSupplier).register(ResourceLocation id)` → `Backend.REGISTRY.registerAndGet(id, ...)` を呼ぶ。 |
| `dev.engine_room.flywheel.api.backend.Engine` | `VisualizationContext createVisualizationContext();`<br>`Plan<RenderContext> createFramePlan();`<br>`Vec3i renderOrigin();`<br>`boolean updateRenderOrigin(Camera camera);`<br>`void lightSections(LongSet sections);`<br>`void onLightUpdate(SectionPos sectionPos, LightLayer layer);`<br>`void render(RenderContext context);`（`afterEntities` タイミングでレンダーランナーから呼ばれる）<br>`void renderCrumbling(RenderContext context, List<CrumblingBlock> crumblingBlocks);`<br>`void delete();` |
| `dev.engine_room.flywheel.api.instance.InstancerProvider` | `<I extends Instance> Instancer<I> instancer(InstanceType<I> type, Model model, int bias);` |
| `dev.engine_room.flywheel.api.instance.Instancer<I>` | `I createInstance();` / `void stealInstance(@Nullable I instance);` |
| `dev.engine_room.flywheel.api.instance.Instance` | `InstanceType<?> type();` / `InstanceHandle handle();` (`setChanged`, `setDeleted`, `setVisible`, `isVisible`) |
| `dev.engine_room.flywheel.api.instance.InstanceType<I>` | `I create(InstanceHandle handle);`, `Layout layout();`, `InstanceWriter<I> writer();`, `ResourceLocation vertexShader();`, `ResourceLocation cullShader();` |
| `dev.engine_room.flywheel.api.visual.Visual` | `void update(float partialTick);`, `void delete();`（詳細版: `BlockEntityVisual`, `EntityVisual`, `DynamicVisual`, `TickableVisual`, `LightUpdatedVisual`, `ShaderLightVisual`） |
| `dev.engine_room.flywheel.lib.instance.InstanceTypes` | 同梱 4 種のみ:<br>1. `TRANSFORMED` (`TransformedInstance`: `color`, `overlay`, `light`, `Matrix4f pose`)<br>2. `POSED` (`PosedInstance`: `color`, `overlay`, `light`, `Matrix4f pose`, `Matrix3f normal`)<br>3. `ORIENTED` (`OrientedInstance`: `color`, `overlay`, `light`, `vec3 position`, `vec3 pivot`, `quat rotation`)<br>4. `SHADOW` (`ShadowInstance`) |

> **重大発見:** Flywheel `1.0.7` の `api` および `lib` には **`RotatingInstance` は存在しない**（Flywheel 0.6.x 時代のクラスであり、1.0 では Create 側で独自 `InstanceType` として定義されるか `TransformedInstance` / `OrientedInstance` を使用する設計に変更されている）。

### 5.3 登録タイミングの Fabric vs NeoForge 差分

Flywheel `1.0.7` の `Backend` レジストリは Minecraft の `ResourceKey<Registry>` ではなく **Flywheel 独自の `IdRegistry<Backend>`** であり、**NeoForge の `RegisterEvent` は使わない**（ここを取り違えると登録されない）。

- **フリーズ地点（両ローダー共通）**:
  `dev.engine_room.flywheel.impl.mixin.MinecraftMixin` が `Minecraft.<init>` 内の `ReloadableResourceManager.createReload(...)` 呼び出し箇所で `FlwImpl.freezeRegistries()`（= `IdRegistryImpl.freezeAll()`）を実行し、`Backend.REGISTRY` を凍結する。凍結後の `register()` は `IllegalStateException` を投げる。
- **Fabric 側登録**:
  `fabric.mod.json` の `"client"` エントリポイント（`ClientModInitializer.onInitializeClient()`）内で `SimpleBackend.builder()...register(id)` を実行する。`FlywheelFabric.onInitializeClient()` により `FlwImpl.init()` が走った直後（または同フェーズ）で `Minecraft.<init>` の `createReload` より前に登録される。リロード時は `ReloadLevelRendererCallback.EVENT` / `EndClientResourceReloadCallback.EVENT` で `chooseBackend()` が走る。
- **NeoForge 側登録**:
  `@Mod(value = MOD_ID, dist = Dist.CLIENT)` のコンストラクタ内（または `IEventBus modEventBus` 上の早期イベント、**ただし `createReload` より前に完了する Mod コンストラクタ / `FMLClientSetupEvent` が確実**）で `SimpleBackend.builder()...register(id)` を呼ぶ。リロード時は `ReloadLevelRendererEvent` / `EndClientResourceReloadEvent` で `chooseBackend()` が走る。
- **`priority()` とフォールバック**:
  Flywheel 組み込み `Backends.INDIRECT` の優先度は通常 `1000`（Intel は `1`）、`Backends.INSTANCING` は `500`。本レンダラーのネイティブ Backend は `isSupported()` に `RendererFallbackState.isActiveGl46()` を設定し、`priority()` を `2000` にすることで、`ACTIVE_GL46` 時のみ自動選択（かつ `FALLBACK_SODIUM` 時は即座に `false` を返して Flywheel 標準の `indirect`/`instancing` へ安全フォールバック）できる。
- **Sodium BlockEntity カリング連携**:
  Flywheel の `SodiumCompat` は `BlockEntityRenderHandler.instance().addRenderPredicate(...)` により視覚化済み BlockEntity の二重描画を自動スキップするため、本 Backend 側で追加の BlockEntity 除外 Mixin を書く必要はない。

### 5.4 `PoseTransform` (96B) / `KineticInstance` (64B) / Contraption (M3) への写像

1. **モデル・メッシュ取り込み (`Model` → GPU Meshlet 128 triangles/cluster)**:
   - `InstancerProvider.instancer(type, model, bias)` 初回呼び出し時に `model.meshes()`（`List<ConfiguredMesh(Material, Mesh)>`）を走査し、`Mesh.write(MutableVertexList)` で CPU オフヒープ頂点配列へ展開、`IndexSequence` から三角形列を構築して **128 三角形単位の Meshlet + Normal Cone** へ事前分割し、Layer 2 用 Meshlet バッファへ登録する（`Material.transparency()` / `cutout()` / `texture()` から `MaterialTable` エントリを生成）。
2. **`TransformedInstance` / `PosedInstance` / `OrientedInstance` → `PoseTransform` (96B)**:
   - 毎フレームの `createFramePlan()`（Flywheel `FlwTaskExecutor` ワーカー上で並列実行可、GL 呼び出しゼロ）にて、各 `Instance` から現在の `3×4` アフィン行列（`currRow0..2`、セクション原点または `SectionInfo` 相対 / カメラ相対）を抽出し、前フレーム保持分を `prevRow0..2` へシフトして **96B `PoseTransform`** として Staging へ書き込む。
   - **任意 Mod カスタム `InstanceType<I>` 対応**: `InstanceType.writer().write(ptr, instance)` は Flywheel 独自の GLSL `layout()` + `vertexShader()` 向けバイナリを書き出すため、未知の `InstanceType` が来た場合は `Engine.render()` 内で Flywheel の `Layout` 反射 / 汎用フォールバック（または `OFF`/Draw バッチ互換パス）へ逃がす安全弁を設ける。
3. **`KineticInstance` (64B) マッピング (M3)**:
   - Flywheel 1.0.7 標準 API には `RotatingInstance` が無いため、`KineticInstance`（64B: `localPos`, `sectionID`, `rotAxis`, `angularVel`, `basePhase`, `baseTick`, `prevAngularVel`, `meshletBase`, `materialID`, `lightPacked`, `flags`）へ乗せる経路は 2 通り定義する:
     * (A) Create / Ponder 等の回転向け `InstanceType`（または互換ブリッジモジュール）を検出し、`rotAxis`・`angularVel`・`baseTick` 変更時の位相再基準化を直接供給する。
     * (B) `TransformedInstance` の回転軸・角速度が複数フレーム連続で一定（等速回転判定）なインスタンスを自動昇格させ、CPU 行列更新を省略しつつ GPU 側で整数ティック差分位相 `dt = float(u_Frame.currTick - baseTick) + u_Frame.partialTick` によりモーションベクター破綻をゼロにする。
4. **Contraption 統合 (`VisualEmbedding` + ローカルメッシュ, M3)**:
   - `VisualizationContext.createEmbedding(Vec3i renderOrigin)` が返す `VisualEmbedding` は `transforms(Matrix4fc pose, Matrix3fc normal)` で子ビジュアル全体の共通変換を保持する。
   - Contraption のブロック群は Layer 1a/1b と同一のローカルクワッド形式でメッシュ化し、環境ごとに **1 つの `PoseTransform`（現在・前フレーム `3×4` 行列）** を割り当てるだけで、V-Buffer・動的シャドウ・モーションベクターすべてへ統一参加できる。
5. **Render Graph との同期ポイント**:
   - `LevelRendererMixin`（Flywheel 側 `priority = 1001`）が `VisualizationManager.RenderDispatcher` の `onStartLevelRender` → `afterEntities` → `beforeCrumbling` を呼ぶ。
   - `ACTIVE_GL46` 時は `Engine.createFramePlan()` で CPU 側 Staging 書き込みだけを完結させ、`Engine.render(context)` 内では即時 GL ドローを発行せず（`Pass 3a/3b` や `Pass 8` の V-Buffer / OIT へ登録だけを行い）、Render Graph DAG の中で他ジオメトリと一括描画する。`renderCrumbling` は Pass 8 の破壊クラックオーバーレイパスへ合流させる。

---

## 6. 検出されたリスクと緩和策サマリー

| # | 検出リスク | 影響範囲 | 緩和策 |
| :--- | :--- | :--- | :--- |
| **R1** | Sodium `workarounds.context_creation.WindowMixin` が `GLFW.glfwCreateWindow` に `@Redirect` を使用 | M4 Mixin が `@Redirect` を使うと起動時 Mixin 衝突でクラッシュ | 本レンダラーは MixinExtras **`@WrapOperation`** のみを使用し、`@Redirect` を禁止する。 |
| **R2** | NeoForge の `ImmediateWindowHandler` が Mixin 適用前に GLFW ウィンドウを生成 | NeoForge + `earlyWindowControl = true` 環境で 4.6 ヒントが間に合わない可能性 | `GL.createCapabilities()` 直後のバージョン/能力検査で `4.6` または必須拡張/リミット未達時は即 `FALLBACK_SODIUM` へ遷移し安全起動を保証。4.6 強制環境では `earlyWindowControl = false` または FML early hook で対応。 |
| **R3** | Sodium `LevelRendererMixin.renderSectionLayer` が `@Overwrite` | `LevelRenderer.renderSectionLayer` への `@Inject` は他 Mod や Sodium 更新と壊れやすい | `DefaultChunkRenderer.render` / `RenderSectionManager.renderLayer` / `SodiumWorldRenderer.drawChunkLayer` をフックポイントに固定する。 |
| **R4** | `ChunkBuilder.tryStealTask` によるメインスレッドでの `ChunkBuilderMeshingTask.execute` 実行 | スレッド固定前提のバッファ設計だと競合・破損する | メッシング出力先は `ChunkBuildContext` / `ChunkBuildOutput` に紐づけ、GL 呼び出しと WC 読み取りを一切行わない。 |
| **R5** | Flywheel `1.0.7` に `RotatingInstance` が無く、`Backend.REGISTRY` が `RegisterEvent` 非使用 | 0.6.x 前提の実装はコンパイル不能／NeoForge で登録されない | `InstanceTypes.TRANSFORMED/POSED/ORIENTED` + `VisualEmbedding` を基底とし、Fabric `ClientModInitializer` / NeoForge `@Mod` 早期登録で `FlwImpl.freezeRegistries()` 前に登録する。 |
| **R6** | Sodium Fabric JAR は Intermediary、NeoForge JAR は Mojmap | `:mc-bridge:common` で直に MC クラス参照する際のマッピング整合 | `:mc-bridge:common` は Mojmap（+ `flywheel-common-mojmap-api-1.21.1:1.0.7`）でコンパイルし、`:mc-bridge:fabric` 側 Loom (`officialMojangMappings()`) で Intermediary へ自動リマップする。 |
