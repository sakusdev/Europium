# SPEC.md (v2.2) — あいりすおぷてぃまいず！ (Next-Gen Modern OpenGL 4.6 GPU-Driven Renderer for Minecraft)

## 1. プロジェクト概要・目的
Iris / Oculus の構造的ボトルネック（OptiFine互換パイプライン、レガシーGLステート、CPU側のエンティティ/BER負荷、二重シャドウ描画、G-Buffer帯域・オーバードロー）を根本から解消する、**OpenGL 4.6 Core (AZDO) + 完全GPU-Driven** な次世代レンダラーを Sodium の上に構築する。

### ターゲット環境・コンテキスト要件
* **Minecraft:** 1.21.1
* **Java:** 21+
* **Mod Loader:** Fabric / NeoForge（マルチローダー構成、描画コアはローダー非依存）
* **必須前提Mod:** Sodium `0.6.13`（Phase 0 で `gradle.properties` に具体的パッチバージョンを固定）
* **ネイティブ連携:** Flywheel `1.0.7`（Create等の高速化）
* **グラフィックスAPI:** OpenGL 4.6 Core Profile
  * **2段階コンテキスト取得 & 安全フォールバック（起動クラッシュ防止）:**
    1. `GLFWMixin` にて `GLFW_CONTEXT_VERSION_MAJOR = 4`, `GLFW_CONTEXT_VERSION_MINOR = 6`, `GLFW_OPENGL_PROFILE = GLFW_OPENGL_CORE_PROFILE` をヒント設定して `glfwCreateWindow` を試行する。
    2. 戻り値が `NULL` の場合、GLFW エラーをクリアしてバニラ標準（`3.2 Core`）へヒントを戻し、`glfwCreateWindow` を即座にリトライする。この時点で内部状態を **`FALLBACK_SODIUM`** に固定し、本レンダラーの全 Mixin フックをバイパスする。
    3. 4.6 Core 取得成功時も、コンテキスト生成直後に必須機能（DSA, `ARB_buffer_storage`, `ARB_multi_draw_indirect`, `GL_PARAMETER_BUFFER`, Compute Shader, `ARB_clip_control`, `GL_KHR_debug`）および最小ハードウェアリミット（§7.2 規定：`GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS >= 8`, 各ステージ `SHADER_STORAGE_BLOCKS >= 8`, `GL_MAX_COMPUTE_TEXTURE_IMAGE_UNITS >= 16`, `GL_MAX_SHADER_STORAGE_BLOCK_SIZE >= 128 MB`）を検査し、未達なら同じく **`FALLBACK_SODIUM`** へ遷移して原因をログへ記録する。
  * **推奨／オプション拡張（ランタイム検出＆フォールバック必須）:**
    * `GL_KHR_shader_subgroup`（未対応時は Shared Memory による標準プリフィックスサムへフォールバック）
    * `GL_ARB_gpu_shader_int64`（未対応時は標準の `uvec2` 64bitエミュレーションを使用）
    * `GL_ARB_bindless_texture`（未対応時は解像度別 `GL_TEXTURE_2D_ARRAY` ＋ パス単位バインド分割へフォールバック）
    * `GL_EXT_mesh_shader` (AMD/Mesa) および `GL_NV_mesh_shader` (NVIDIA)（**2経路対応のオプション高速パス**。主経路は全GPU共通の Compute Compaction + MDI）
    * `GL_NV_gpu_shader5` / `GL_AMD_gpu_shader_half_float`（FP16演算加速。共通ヘッダ `fp16_types.glsl` の `#ifdef USE_FP16` による単一ソース型エイリアスで切替）

### 非互換 Mod ポリシー
* **ハード競合（起動時 `breaks` / `incompatible` 宣言）:** Iris, Oculus, OptiFine, VulkanMod, Nvidium など描画パイプライン自体を置換する Mod。
* **ソフト共存（機能自動オフ）:** Distant Horizons 等が検出された場合は本レンダラー側の Voxel Clipmaps（§8）を自動無効化して共存する。

### 非目標（スコープ外）
* **OptiFineシェーダーパックの無改造・完全自動互換は行わない。**
* クリーンな **GLSL 460 Core + 宣言的 Render Graph (`pipeline.json`)** 規格を定義する。リファレンス実装は独自PBRシェーダーおよび明確なオープンソースライセンス（MIT / GPL等）を持つシェーダーの移植で検証する。

---

## 2. アーキテクチャ原則（エージェント厳守事項）

1. **MC/Sodium層とGLコア層の完全分離**
   * `core-gl` および `pipeline` モジュールは **Minecraft / Sodium / Loader / Flywheel のクラスを一切 import しない**（純粋な Java 21 + LWJGL のみ）。
   * `mc-bridge` 内の Mixin は「MCのデータをネイティブメモリへ流し込む薄いアダプター」に徹する。
2. **整数セクション原点＋カメラ相対座標（Integer Section-Origin Camera-Relative Rendering）**
   * 大座標（例: $X = 1{,}000{,}000$ 以降）でのFP32精度劣化・ジッターを防ぎつつ、カメラ移動毎の静的ジオメトリ再構築を完全に排除するため、**座標空間を静的データと動的データで厳格に分離**する。
   * **静的データ（Layer 1a/1b/1c, Layer 2 静的インスタンス, ボクセルマスク, Sparse Light Pool）はセクション局所座標のまま保持し、カメラ移動時に一切書き換えない。**
   * **Layer 3 動的データ（毎フレーム書き込むエンティティ・BER・パーティクル・動的 `PoseTransform`）のみ**、CPU側で `double` 減算を行いカメラ原点相対のFP32座標として格納する。
   * GPU側では `SectionTableBuffer`（`SectionGrid` + `SectionInfo { ivec3 origin; uint lightEntry; }`）と `FrameUBO`（`ivec3 camBlock`, `vec3 camFrac`, `vec3 camDeltaToPrev`）を用い、以下の式で厳密にカメラ相対化する（$|\Delta| < 2^{24}$ でFP32誤差ゼロ）：
     ```glsl
     vec3 rel = vec3(sec.origin - u_Frame.camBlock) - u_Frame.camFrac + localPos;
     vec3 prevRel = rel + u_Frame.camDeltaToPrev; // 静的ジオメトリのリプロジェクション
     ```
3. **ゼロ・アロケーション（Off-heap DOD）**
   * 毎フレームの描画ループ内で `Matrix4f`, `Vector3f`, `PoseStack` 等のJavaオブジェクトを `new` しない。
   * LWJGL の `MemoryUtil` を用いた Off-heap 配列（SoA）を直接操作する。
4. **Uniform更新の最小化（UBO主導）**
   * 毎フレームの大量 `glUniform*` 呼び出しを禁止する。フレーム・描画パラメータは `FrameUBO` / `SSBO`（トリプルバッファリングされたリングバッファ）経由で渡す。
   * ただし OpenGL に Push Constants が存在しないため、Hi-Zミップレベル・Compaction先頭オフセット・V-Bufferレイヤー基底など **Dispatch/Draw単位の極小定数（1〜4 `uint`）に限り、`glBindBufferRange` または限定的な `glProgramUniform1ui` を許可する。**
5. **OpenGLドライバの罠の完全回避（ノンブロッキング設計）**
   * **Shared Context 禁止:** ドライバ内部の暗黙グローバルロックを回避するため、ワーカースレッドでは **OpenGL関数を一切呼ばない**。
   * **`GL_MAP_COHERENT_BIT` 禁止:** CPUの Write-Combining (WC) キャッシュ最適化を維持するため、Persistent Mapped Buffer は `GL_MAP_PERSISTENT_BIT | GL_MAP_WRITE_BIT | GL_MAP_FLUSH_EXPLICIT_BIT` で確保する。
   * **WCメモリ読み取り禁止:** Persistent Mapped Buffer は書き込み専用として扱い、ハッシュ計算や検証のためにCPUから読み戻さない。
   * **Flushタイミングの一本化:** 各フレームのCPU書き込みフェーズ完了直後（Pass 1 Frame Prologue でのDMA・描画発行直前）に、そのフレームで書き込んだ全範囲を一括で `glFlushMappedNamedBufferRange` する（バッファごとにフレーム1回）。
6. **CPU最適化と現実的なJVM互換**
   * ビットマスク生成・Greedy Meshing・ハッシュ計算の**標準実装は純粋なJava 64bit SWAR（`long` ビット並列演算）**とする。`jdk.incubator.vector` (Vector API) は `--add-modules` が付与されている実行環境のみを動的検出して有効化するオプション加速とする。
   * Java FFM API (Project Panama) によるネイティブ呼び出し最適化は Java 22+ 向けの将来オプションとし、Java 21 標準では厳密な **GLステートトラッカー** によるJNI削減を基本とする。
   * 全シェーダープログラムは `glGetProgramBinary` でドライババージョン付きハッシュでディスクキャッシュする。
7. **SSBOバインディング上限・サイズ上限 & レイアウト検証**
   * OpenGL 4.6 Core 最小保証（1ステージあたり SSBO バインディング `8`、コンピュートテクスチャユニット `16`、`GL_MAX_SHADER_STORAGE_BLOCK_SIZE >= 128 MB`）を厳守し、§7.2 の**パスローカル・バインディング（`binding = 0..7`）**によって全シェーダーステージが上限を超えないことを保証する。
   * `128 MB` 超の論理バッファは複数バケットへ自動分割できる抽象化を設ける。
   * 全UBO/SSBO構造体の `std140` / `std430` レイアウト（バイトサイズ・オフセット）をJUnitテストで自動検証する。

---

## 3. モジュール構成

```text
/
├── core-gl/          # MC非依存: コンテキスト検証, DSAラッパー, StateTracker, Explicit-Flush RingBuffer,
│                     #           StagingDMA転送器, GPUフリーリストアロケータ, RenderGraph(DAG + プール再利用),
│                     #           ShaderCompiler + BinaryCache, Timestampプロファイラ
├── pipeline/         # MC非依存: 32bit V-Buffer, GPU Compaction, TileClassification, ソフトウェアVRS,
│                     #           2-Pass SPD Hi-Zカリング, MotionVector, 2階層Voxel DDA(Solid/Approx),
│                     #           Sparse Light Pool, Clustered Shading, 水面SSR/OIT, GPUパーティクル,
│                     #           TAAU + DRS, Dirty-GUI合成, Voxel Clipmaps
├── mc-bridge/        # MC依存:   GLFW 4.6 2段階フォールバックMixin, Sodium 0.6.13 Mixins,
│                     #           Layer1a(Greedy)/1b(SubVoxel)/1c(Translucent)メッシャー,
│                     #           解像度別TextureArray + アニメ/BC圧縮, Biome2Dカラーマップ,
│                     #           Flywheel 1.0.7統合アダプター, 静的ハイポリ自動Instancing,
│                     #           関節オフロードMobレンダラー, VertexConsumer横取り + BER定期検証キャッシュ,
│                     #           MSDF看板/ネームタグ, バニラ特殊描画 & Mod互換フック
├── shader-spec/      # 標準リファレンスPBRシェーダー (GLSL 460 Core, lighting_common.glsl, fp16_types.glsl,
│                     #           pipeline.json) & スキーマ定義
└── tools/            # 自動ベンチマークハーネス, ヘッドレスGLシェーダー検証, C4静的リント, 移植支援スクリプト
```

---

## 4. リソース・メモリ管理・VRAM予算仕様

### 4.1 深度・カラー・32bit V-Buffer規格
* **32bit Visibility Buffer (`GL_R32UI`):**
  * 全ジオメトリ（Layer 1〜3）を **最大128プリミティブのクラスター** へ統一し、1ピクセル32bitに収める。
    * Layer 1a / 1b / 1c（クワッド描画）: 1クラスター上限 **128クワッド**。
    * Layer 2 / 3（任意三角形メッシュ）: 1クラスター上限 **128三角形**。
  * **Compaction ペイロード ＝ 32bit V-Buffer ワード直格納（`gl_VertexID >> 2` / `gl_PrimitiveID` 禁止）:**
    * `CompactedPrimBuffer`（`uint[]`）には V-Buffer へ書き込む **32bit ワードそのもの** を格納する：
      `[31..8] visibleClusterIdx (24bit, 最大 16,777,216) | [7..1] localPrimID (7bit, 0..127) | [0] flag (1bit)`
    * Vertex Pulling 時は、Layer 1 クワッド（1クワッド6頂点、コーナー順 `kCornerLUT[gl_VertexID % 6] = (0,1,2),(2,1,3)`）が `CompactedPrimBuffer[u_LayerBase + (gl_VertexID / 6)]` を引き、Layer 2/3 三角形が `CompactedPrimBuffer[u_LayerBase + (gl_VertexID / 3)]` を引く。
    * 頂点シェーダーは取得した `uint prim` を **`flat out uint vVis = prim;`** としてフラグメントシェーダーへそのまま渡し、`R32UI` へ書き込む（`gl_VertexID >> 2` や `gl_PrimitiveID` による7bitオーバーフローや6頂点インデックス不整合を構造上根絶）。
* **Reversed-Z:** `glClipControl(GL_LOWER_LEFT, GL_ZERO_TO_ONE)` + `GL_DEPTH_COMPONENT32F`（Near=`1.0`, Far=`0.0`, Clear=`0.0`, DepthFunc=`GL_GREATER` / `GL_GEQUAL`）。
* **HDRカラーバッファ:** `GL_R11F_G11F_B10F` (32bit/px)。モーションベクターは `GL_RG16F` (32bit/px)。法線圧縮は 16bit Octahedral Encoding（Pass 6/8間・VRS等の補助利用、Layer 1b 頂点データ内には格納せず `normalize(cross(e1, e2))` で都度算出）。

### 4.2 解像度バケット別テクスチャ配列 ＋ 賢いBC圧縮 ＋ アニメゼロ転送
* **解像度混在・上限・非正方形への対応:**
  * `GL_TEXTURE_2D_ARRAY` は単一にせず、解像度バケット（`16x16`, `32x32`, `64x64`, `128x128`, `256x256+` の5バケット）ごとに分離する。
  * `GL_MAX_ARRAY_TEXTURE_LAYERS`（最低2048）超過時はバケット配列を自動追加し、`MaterialTable` 側で `(bucketID, layerIndex)` として引く。
  * 非正方形テクスチャや極端な特殊サイズのModテクスチャは専用のフォールバックアトラス（またはBindless）へ格納する。
  * Compute シェーダーでのサンプリング時は、非定数サンプラ配列添字の禁止（§6 Pass 4/6・§9）と `GL_MAX_COMPUTE_TEXTURE_IMAGE_UNITS`（最小16）上限を厳守する。
* **ドット絵保護＋選択的BC圧縮:**
  * `16x16` / `32x32` 以下の低解像度テクスチャはドット絵のアーティファクト防止と省VRAMのため **非圧縮 `GL_SRGB8_ALPHA8`** で保持する。
  * **`64x64` 以上の高解像度パックおよびPBRマップ** は、ロード時にCompute Shaderで **BC7 (Albedo) / BC5 (Normal) / BC4 (Roughness/AO)** へリアルタイム圧縮する（設定で全解像度切替可）。
* **アニメーションテクスチャのCPU転送ゼロ化:**
  * `.mcmeta` の全アニメフレームをロード時に連続レイヤーとして事前格納し、`MaterialTable` に `(baseLayer, frameCount, frameTime)` を持たせる。シェーダー側で `u_Frame.currTick` / `partialTick` から現在レイヤーを算出（フレーム補間対応）し、毎フレームのテクスチャアップロードを完全廃止する。

### 4.3 Sparse Light Pool & 2Dバイオームマップ（VRAM予算管理）
* **Sparse Light Pool（均一セクション無割当・全ロードセクション統一管理）:**
  * ワールド全体の密な3Dテクスチャ（描画距離32で約400MB）は採用しない。
  * **ロードされた全 16×16×16 セクション** が `SectionTableBuffer` 内の `SectionInfo.lightEntry (uint)` を持つ：
    * `bit31 == 1`: `bits[30..0]` が `SparseLightPoolBuffer` 内の **4 KB ページインデックス**（4096ブロック × 1 byte `[skyLight:4][blockLight:4]`）を指す。
    * `bit31 == 0`: **均一ライトエントリ**。`bits[7..0] = [skyLight:4][blockLight:4]` を直接保持し、**4 KB ページは一切割り当てない**（全空セクション・均一暗闇・完全露出空をVRAM 0で表現）。
  * 均一 $\leftrightarrow$ 非均一の遷移時には **O(1) フリースタック** で4 KB ページを即座に確保・解放する。
  * `maxLightPages` の既定値は **`24,576` ページ（約 96 MB）**。プール枯渇時はカメラから最も遠いセクションのページを退避（evict）してセクション平均値の均一ライトエントリ（`bit31 = 0`）へ縮退する。
  * Resolve（Pass 6）および Forward（Pass 8 `lighting_common.glsl`）は `SectionGrid` $\to$ `SectionInfo.lightEntry` 経由で **8-tap 手動トライリニア補間** を行う（各タップで `bit31` を判定）。
  * 光源更新時は該当セクションの4 KB ページ内の対象バイト（または均一/ページ遷移）のみをStaging DMA経由で更新し、**チャンクメッシュ再構築コストをゼロ**にする。
* **2Dバイオームカラーマップ:**
  * ワールドXZのバイオーム色（草・葉・水）をチャンク単位の軽量2Dテクスチャプール（1チャンク = 16×16 px、描画距離32でも **数MB**）で保持し、Resolve時に座標からバイリニア補間フェッチする。これにより **バイオーム境界を跨いだ完全Greedy Meshing** と滑らかな色ブレンドを両立する。

### 4.4 ロックレス非同期DMA転送 ＋ GPUフリーリストアロケータ
* **Staging Buffer 方式（Shared Context 不使用）:**
  * メインコンテキスト上で `GL_MAP_PERSISTENT_BIT | GL_MAP_WRITE_BIT | GL_MAP_FLUSH_EXPLICIT_BIT` の Staging RingBuffer を確保し、ポインタをワーカースレッド群へ公開。
  * ワーカースレッドは純粋にCPU側一時バッファで構築・ハッシュ計算した後、Stagingへ `memcpy` し、Lock-freeキューへ完了通知を積む（GL呼び出しゼロ）。
  * メインスレッドは Frame Prologue（Pass 1）で書き込み済み範囲を一括 `glFlushMappedNamedBufferRange` し、`glCopyNamedBufferSubData` で Device-Local SSBO へDMA転送。完了監視は `glFenceSync` (timeout=0)。
* **VRAM予算ガイドライン（描画距離32・標準パック目安）:**
  * V-Buffer + Depth + HDR + MotionVec + Hi-Z + OIT + TAAU History: ~120 MB (1440p)
  * Chunk Geometry + ClusterMeta + Compaction Buffer（Layer 1a/1b/1c含む）: ~256–512 MB
  * **Sparse Light Pool + 2階層Voxel Mask（`SolidMask` + `ApproxMask`）:** **デフォルト ~140 MB（最大 ~300 MB）**（内訳目安: `maxLightPages` 24,576 ≒ 96 MB + 520 B/sec × 2階層 + `SectionTableBuffer`）
  * Texture Arrays + PBR: ~128–384 MB

---

## 5. 3層ジオメトリパイプライン仕様

### Layer 1: 通常地形（Sodium 0.6.13 フック — 1a / 1b / 1c 3サブフォーマット）
すべての通常静的ブロックの行き先を明確に定義する（座標はすべて**セクション局所座標**）。

* **Layer 1a: 軸並行フルブロック面 (`PackedAxisQuad`, 12 bytes, `std430`)**
  * 地形の85〜90%を占める立方体ブロックの軸並行面専用。
  * **完全 Greedy Meshing:** AOはPass 5計算へ一本化し、バイオーム色は2Dカラーマップ参照、ランダム回転バリアントはResolve時のプロシージャル座標ハッシュ（`floor(worldBlockPos)`）で復元するため、**AO・色・回転の違いでGreedy Meshingが阻害されない**。
  * **6方向フェイスカリングバケット:** クラスターを6方向バケットに分類し、最大3方向をGPUカリング前にスキップ。
  * **オンGPU メッシュ＆ビットマスク生成（大量更新バースト対策）:** TNT連爆・Create掘削機等の短時間大量チャンク更新時、パレット配列をGPUへ投げてComputeで面カリング＆ボクセルマスク生成を行うバーストパスへ動的切替。
* **Layer 1b: 非フルブロック・任意形状静的ブロック (`SubVoxelQuad`, 32 bytes, `std430`)**
  * **ハーフブロック、階段、フェンス、松明、十字草、額縁等の 24 クワッド以下の静的モデル** を格納（24クワッド超の静的モデルは Layer 2 自動 Instancing へ分離）。
  * **32B 厳密レイアウト（8 × `uint32`）:**
    * `w0`: `[p0.x:16][p0.y:16]` / `w1`: `[p0.z:16][e1.x:16]` / `w2`: `[e1.y:16][e1.z:16]` / `w3`: `[e2.x:16][e2.y:16]`
    * `w4`: `[e2.z:16][materialID:16]`
    * `w5`: `[u0:10][v0:10][u1:10][tintType:2]`
    * `w6`: `[v1:10][u2:10][v2:10][reserved:2]`
    * `w7`: `[chunkSectionID:20][flags:12]`（`flags = [cutout:1][doubleSided:1][emissive:1][noShade:1][reserved:8]`）
  * **デコード規約:**
    * `p0`: 符号なし16bit固定小数点 `float(raw) / 2048.0 - 8.0`（範囲 `[-8, 24)` ブロック、精度 `1/2048` ブロック）。
    * `e1`, `e2`: 符号付き16bit固定小数点 `float(int16(raw)) / 2048.0`（範囲 `±16` ブロック）。
    * **法線:** 構造体に格納せず、Resolve / 陰影計算時に **`normalize(cross(e1, e2))`** で導出。
    * **アフィンUV:** 10bit正規化（`0..1`）から第4頂点UVを **`uv3 = uv1 + uv2 - uv0`** で復元。
    * **ティント種別 (`tintType`):** `0=none`, `1=grass`, `2=foliage`, `3=water/other`。
    * **頂点展開 & 非平行四辺形:** 1クワッドあたり6頂点 `(0,1,2), (2,1,3)`。非平行四辺形クワッドはメッシング時に2つの平行四辺形または縮退三角形（`e2 = 0` 等）へ分割する。
    * `chunkSectionID` は全層共通 **20bit**、1クラスター上限 **128クワッド**。
* **Layer 1c: 流体・透過静的ブロック (`TranslucentQuad`, 32 bytes, `std430`)**
  * 水・溶岩・ステンドグラス・氷などの透過静的ブロックは、不透明 V-Buffer（Pass 3）へは書き込まず、専用の **Layer 1c バッファ（`TranslucentQuad` / 32B）** へ格納する。
  * **32B 厳密レイアウト（8 × `uint32`）:**
    * `w0..w4`: `SubVoxelQuad` と同一の基底＋2辺＋材質レイアウト（`p0` 16bit符号なし `1/2048`、`e1/e2` 16bit符号付き `1/2048`、`materialID:16`）。
    * `w5`: `[h00:8][h10:8][h01:8][h11:8]` — **4隅の流体高さ**（各8bit正規化 `raw / 255.0`, `0..1`。傾斜水面を表現；非流体透過ブロック時は `0`）。
    * `w6`: `[flow2D:8][u0:6][v0:6][du:6][dv:6]` — **流速ベクトル（2D方向・強さ `flowX:4` signed `-7..+7`, `flowY:4` signed `-7..+7` 計8bit）** ＋ 量子化UV。
    * `w7`: `[chunkSectionID:20][flags:12]`（`flags = [isFluid:1][isWater:1][doubleSided:1][emissive:1][tintType:2][renderClass:2][reserved:4]`, `renderClass: 0=translucent_oit, 1=water_ssr, 2=lava, 3=reserved`）。
  * **カリング & 描画:** Pass 2a/2b の Hi-Z オクルージョンテストのみ適用して可視リストを生成し、Depth 書き込みは行わず Pass 8（水面専用パス / Weighted Blended OIT）で描画する。
* **カットアウト・葉っぱの最適化:**
  * 遠距離（例: 24m以遠）の葉っぱはソリッド化（不透明パスへ昇格しEarly-Z復活）。
  * 近距離のカットアウト／草・葉は Pass 3b（Alpha-Tested V-Bufferパス）または **Stochastic Alpha（ディザ抜き）＋ TAA** で処理。

### Layer 2: 静的ハイポリブロック & Flywheel 1.0.7（Create / Mek / 家具Mod）
* **静的ハイポリの自動分離＆Instancing:** ポリゴン数が閾値（24クワッド）を超える静的モデル（家具Mod、Mekパイプ等）をチャンクから分離し、メッシュをGPUに1つだけ保持して **128三角形単位のMeshlet** へ事前分割（Normal Cone付与）。配置データのみを `PoseTransform` / Instance SSBO に詰めて描画。
* **Flywheel `1.0.7` 統合アダプターバックエンド:**
  * Flywheel 1.0 が既に持つインダイレクト／インスタンス管理と重複実装せず、`Backend` SPI 経由でインスタンスデータ・モデルバッファを本レンダラーの **32bit V-Buffer / 動的シャドウ / モーションベクター** パイプラインへ直接流し込む専用バックエンドを実装する。
  * 定速回転インスタンスは `KineticInstance`（64B, §7.3）により整数ティック差分から現在位相と前フレーム位相の差分をGPUで算出し、CPU側の毎フレーム行列更新を不要化する。
* **Contraption 統合（Create の列車・風車等）:**
  * ブロック集合を Layer 1a/1b/1c と同一のセクション/ローカルクワッド形式でメッシュ化し、1つの **`PoseTransform`（96B, 現在・前フレーム行列）** を割り当てて描画する。ローカル座標に `PoseTransform` を掛けるだけで V-Buffer・動的シャドウ・モーションベクターすべてに統一参加できる。

### Layer 3: 動的BER & エンティティ & バニラ特殊描画 & Mod互換
* **エンティティ関節アニメーション（`PoseStack`）のGPUオフロード:**
  * バニラおよび標準構造のMod Mobのパーツ頂点をGPUに静的キャッシュ。毎フレームCPUから送るのは、CPU側 `double` 減算でカメラ相対化した **`PoseTransform`（96B: 現在・前フレーム 3×4 行列）** のみとし、頂点変換とモーションベクター算出をGPUへオフロード。
* **`VertexConsumer` 横取り ＋ Bindless MDI（汎用フォールバック）:**
  * カスタム構造のMobや `BlockEntityRenderer` (BER) を `VertexConsumer` 層で横取りし、フレーム単位のリングSSBO（カメラ相対FP32）へ追記してBindless MDIで一括描画。
* **BER自動キャッシュ（安全検証付き）:**
  * CPU側一時バッファ（非WCメモリ）上で出力頂点のSWARハッシュを計算し、変化のないBERをGPUキャッシュして `render()` をスキップする。
  * **外部状態変化の検知漏れ対策:** ①ブロック更新/パケット通知での即時Dirty化、②**ラウンドロビン定期再検証**（例: 60フレーム周期で1フレームあたり最大N個だけ `render()` を再実行してハッシュ差分検査）、③常時動的BERのホワイトリスト／ブラックリスト設定を併用。
* **MSDF 看板・ネームタグ:** 全看板・ネームタグを MSDF + MDI で一括描画。
* **バニラ / Mod `RenderType` パイプライン写像表:**

| RenderType 群 | 割り当てパス | 備考 |
| :--- | :--- | :--- |
| `solid` | Pass 3a (V-Buffer Opaque) | 完全不透明 |
| `cutout` / `cutout_mipped` | Pass 3b (V-Buffer Cutout) | Alpha Test / Stochastic Alpha |
| `translucent` / `tripwire` | Pass 8 (Weighted Blended OIT) | CPU ソートなし（`lighting_common.glsl` 使用） |
| `water` | Pass 8 (水面専用パス) | SSR・屈折・Beer-Lambert吸収 |
| `additive` / `lightning` / `beacon_beam` / `end_portal` | Pass 8 (Additive / Special Forward) | OIT 重み合成による破綻を防ぐため OIT 直後に分離描画 |
| `glint` / `entity_glint` | マテリアルフラグ統合 | UV スクロール加算として Resolve / Forward 内で合成 |
| `outline` (発光輪郭) | Pass 8 終端ポストパス | 専用バッファから輪郭抽出して合成 |
| Mod 独自 `ShaderInstance` | Mod Compatibility Forward パス | 横取りせず Pass 8 終端または Pass 9 互換フックで安全実行 |

* **バニラ必須描画 & Mod独自GL互換フック:**
  * 一人称手持ちアイテム（専用Depthレンジ描画）、ブロック破壊クラックオーバーレイ、選択枠、天候（雨・雪）、エンドポータル／ビーコンビームをRender Graphの専用パスとして明示実装。
  * ミニマップやワールド内オーバーレイなど **独自GL描画を行う他Mod向け** に、Render Graphの終端（Tonemapping後・GUI合成前）へ「Vanilla/Mod Compatibility Injection Point」を設け、GLステートを安全に退避・復元して受け入れる。
* **HUD / GUI / F3画面のDirtyキャッシュ化:**
  * GUI全体を専用FBOにキャッシュし、UI要素に変化があったフレームのみ再描画して最終画面に1クワッド合成。

---

## 6. フレーム実行パイプライン（Frame Prologue + Render Graph DAG）

Render Graph は `pipeline.json` からDAGを構築し、不要パスカリング、**同フォーマット/サイズの一時テクスチャ・FBOプール再利用**（OpenGLの制約に即したメモリ管理）、`glMemoryBarrier` の最小挿入を自動化する。

### Pass 1 (Frame Prologue): Frame Setup, Staging Flush & Dynamic Resolution (CPU → GPU)
* **実行位置:** Pass 1 は Render Graph DAG の実行前に走る **Frame Prologue** と位置づけ、DAG 起点（Pass 2a 開始前）で必ず完了させる。
1. 前フレームの **`glQueryCounter(GL_TIMESTAMP)`** 差分結果からGPUフレーム時間を取得し、**DRS（動的解像度スケーリング: `0.70`〜`1.00`）** を決定。
2. 整数カメラブロック座標 `camBlock`、小数部 `camFrac`、前フレーム差分 `camDeltaToPrev`、カメラ原点行列（`currViewProj`, `prevViewProj`, `invCurrViewProj`）、ジッター、太陽方向、`currTick` / `partialTick`、DRSスケールを `FrameUBO` へ書き込み。
3. 本フレームで書き込んだ全Staging/RingBuffer範囲を一括 `glFlushMappedNamedBufferRange` し、`glCopyNamedBufferSubData` でDevice-Local SSBOへDMA転送（`glFenceSync` 監視）。

### Pass 2a & Pass 3a: 本格 2-Pass Hi-Z Culling（第1パス：前フレーム可視分）
* **Pass 2a (Cull Pass 1 & GPU Compaction — Compute):**
  * `SectionTableBuffer` と `FrameUBO` を用い、セクション局所 `ClusterMeta.aabbMin` / `aabbExtentPack`（`1/32` ブロック単位・10bit上限約31.97ブロックへ切り上げ）を前フレーム相対位置へ変換して `prevViewProj` にリプロジェクションし、前フレームのHi-Zピラミッド（UV空間 `[0,1]`）でオクルージョンテスト。Normal Cone / 6方向バケットカリングも同時実行。
  * 生存クラスターを `VisibleClusterBuffer` の `[0, N1)` 領域へ、フラスタム内遮蔽クラスターを `DisoccludedCandidatesBuffer` へ仕分ける（Layer 1c の可視クラスターも Hi-Z テストのみ実施して抽出）。`2^24`（16,777,216）超過時は超過分を破棄し `GL_KHR_debug` 通知＋統計カウンタへ記録。
  * **GPU Compaction（1クラスター = 1ワークグループ / サイズ 128）:**
    * 生存クラスターごとに `KHR_shader_subgroup` または Shared Memory プリフィックスサムで生存プリミティブ数を集計し、ワークグループ代表で `outBase` を `atomicAdd` 予約する。
    * `CompactedPrimBuffer`（`uint[]`）へ **32bit V-Buffer ワード `[31..8] visibleClusterIdx | [7..1] localPrimID | [0] flag`** を直接出力し、レイヤー別 `IndirectCommandBuffer` / `IndirectCountBuffer`（`GL_PARAMETER_BUFFER`）を生成（Front-to-BackソートでEarly-Z最大化）。
* **Pass 3a (V-Buffer Opaque Pass 1 — Graphics):**
  * `VisibleClusterBuffer[0, N1)` の完全不透明ジオメトリを Vertex Pulling（Layer 1: `CompactedPrimBuffer[u_LayerBase + (gl_VertexID / 6)]` + `kCornerLUT[gl_VertexID % 6]`, Layer 2/3: `gl_VertexID / 3`）で描画し、`flat out uint vVis = prim` をそのまま **32bit V-Buffer (`R32UI`)** ＋ Reversed-Z Depth へ出力（色・テクスチャフェッチ完全ゼロ）。

### Pass 2b & Pass 3b: 本格 2-Pass Hi-Z Culling（第2パス：欠落防止＋Cutout）
* **Pass 2b (SPD Hi-Z Rebuild & Cull Pass 2 — Compute):**
  * **SPD（Single-Pass Downsampler）Hi-Z:** Pass 3a で生成された今フレームDepthから Shared Memory を使い **1ディスパッチで 5〜6 ミップを一括生成**（目標 $\le 0.15\text{ ms}$ / 回）。
  * `DisoccludedCandidatesBuffer` を **今フレームの `currViewProj` ＋ 新Hi-Z** で再テストし、新規露出クラスターを `VisibleClusterBuffer` の **`[N1, N1 + N2)`** へ追記（Pass 2a と同一バッファ・同一アトミックカウンタを共有、`2^24` 上限ガード共通）。同様に GPU Compaction を実行。
* **Pass 3b (Disoccluded Opaque & Cutout V-Buffer Pass — Graphics):**
  * `VisibleClusterBuffer[N1, N1 + N2)` の不透明ジオメトリを追加描画（ポップイン・欠落ゼロ）。
  * 続いて近距離の葉っぱ・草などの **Cutout（Alpha-Tested / Stochastic Alpha）** ジオメトリを描画（最小限のUV展開＋BC7/RGBA8アルファフェッチ＋`discard`、ライティング計算なし）。
  * **条件付き 2回目 Hi-Z スキップ:** `VisiblePass2` 不透明数および Cutout 数がともに `0` の場合、パス終端の次フレーム用 SPD Hi-Z 再構築をスキップする。

### Pass 4: Motion Vector Generation, Tile Classification & Software VRS (Compute)
1. **モーションベクター生成 (`GL_RG16F`):**
   * 静的ジオメトリは Depth から再構築した `rel` に `u_Frame.camDeltaToPrev` を加算して `prevRel` を得て `prevViewProj` へ投影し、動的ジオメトリ（Contraption / `KineticInstance` / Layer 3）は `PoseTransform.prevRow0..2` / `prevAngularVel` から正確なスクリーンスペース速度ベクトルを算出。
2. **8×8 Tile Classification:**
   * V-Bufferを走査し、各タイルのマテリアル種別（Layer 1a/1b 地形のみ / Layer 2-3 混在）と **5bit `bucketMask`（使用中の解像度バケット集合）** を判定する。
   * **単一バケットタイル** は `switch` 不要のバケット特化シェーダーバリアント用リストへ、**複数バケットタイル** は `switch (bucketID)` バリアント用リストへ振り分け、`glDispatchComputeIndirect` 引数を生成する。
3. **ソフトウェアVRS判定:** モーションベクターの大きさと隣接Depth/Normalの平坦度から、2×2ピクセルで1回シェーディング可能なタイルをマーク。

### Pass 5: ハイブリッド影（Pass 5a 2階層Voxel DDA + Pass 5b 動的/非フルブロックSM）& Clustered Lighting
* **Pass 5a (2階層 1bit Voxel DDA ＆ Clustered Light Culling — Compute):**
  * **ハイブリッド影の2マスク分離（`SolidMask ⊆ ApproxMask`）:**
    1. **`SolidMask`（`VoxelBrickSummaryBuffer` / `VoxelBrickDataBuffer`, 520B/sec）:** 不透明フルキューブのみ `1`、その他はすべて `0`。
    2. **`ApproxMask`（`VoxelApproxBuffer`, 520B/sec）:** 不透明フルキューブ = `1`、葉 = `1`、ハーフ/階段等の占有率 $\ge 50\%$ ブロック = `1`、薄型形状・透過ブロック = `0`。
    * いずれも 16×16×16 セクションを粗いマスク `uvec2` (8B) ＋ 64個の4×4×4 Morton Order Brick `uvec2[64]` (512B) で表現。
  * **距離ブレンド統合式:** カメラ/ヒット点距離 $d$ に対して $w = \text{smoothstep}(48.0, 64.0, d)$ とし、以下で近〜遠距離を滑らかに接続する：
    ```glsl
    float visNear = min(DDA(SolidMask), ShadowMap);
    float visFar  = DDA(ApproxMask);
    float vis     = mix(visNear, visFar, w);
    ```
  * **Clustered Shading:** 視錐台3Dグリッド（`16 × 9 × 24`）で動的光源IDリストを `LightClusterBuffer` へ構築。
* **Pass 5b (近〜中距離 非フルブロック・動的 Shadow Map — Graphics):**
  * 描画対象を **非フルブロック（Layer 1b / Layer 2）・葉（不透明または固定密度ディザ `leafShadowDensity`）・動的オブジェクト（Layer 3）のみに限定**（**フルキューブ地形は一切描画しない**）。
  * **静的SMキャッシュ＋動的SM分離:** 静的非フルブロック/葉 SM レイヤーはキャッシュ保持し、①太陽角変化 $\ge 0.25^\circ$、②射程内セクション更新、③カメラのテクセルスナップ・スクロール時のみ再描画。動的 SM レイヤーのみ毎フレーム描画。
  * **ターゲットGPU予算:** SM パス合計 **$\le 1.0\text{ ms}$ @1440p（ミドルレンジGPU）**。極小ディテールは Screen-Space Contact Shadows で補完。

### Pass 6: Visibility Resolve & Material Shading (Compute Indirect)
* **非定数サンプラ配列インデックスの厳禁（GLSL 460 Core 準拠）:**
  * `sampler2DArray u_Bucket[5]` に対する動的/非定数添字 `u_Bucket[bucketID]` は未定義動作のため禁止。
  * **Pass 6a（単一バケット地形タイル）:** Pass 4 の `bucketMask` で単一バケットに確定したタイルは、`switch` を一切含まないバケット特化シェーダーバリアントを `glDispatchComputeIndirect` で実行（8 SSBOs 1パス完結）。
  * **Pass 6b（複数バケット / Layer 2-3 混在タイル）:**
    * 複数バケットタイルは定数整数リテラル `case 0..4:` の **`switch (bucketID)`** を用いて解決する。
    * Layer 2/3 混在タイルは §7.2 の通り 2 サブステップ（`Pass 6b-decode`: 静的/動的ジオメトリを仮スクラッチへ展開、`Pass 6b-shade`: 共通シェーディング）で実行し、全ディスパッチで SSBO バインド数 $\le 8$ を維持する。
    * **テクスチャユニット上限（`GL_MAX_COMPUTE_TEXTURE_IMAGE_UNITS`, 最小保証 16）対策:** 起動時に上限を検査し、`activeBuckets * 3 + 補助テクスチャ > maxUnits` の場合は次の順で自動縮退する：(a) 未使用バケットを除外したシェーダー再生成、(b) `GL_ARB_bindless_texture` 利用可能時は Bindless 切替、(c) 複数バケットマスクのディスパッチをバケット部分集合（例: 0..2 と 3..4）へ分割し各ディスパッチのバインド数を $\le 16$ に収める。
* **共通ライティング & FP16:**
  * 太陽光（Pass 5 統合影）、Clustered Lights、Sparse Light（8-tap トライリニア補間）、フォグは共通ヘッダ **`lighting_common.glsl`** を呼び出して計算する。
  * FP16 演算は **`fp16_types.glsl`**（`#ifdef USE_FP16`）による単一ソース型エイリアスを使用。
  * Layer 1a は解析的ミップマップ＋`textureLod()`、Layer 1b/2/3 は軽量Barycentric微分を使用。出力は `R11G11B10F`。
* （§8 Voxel Clipmaps 有効時は、Pass 6 完了後の `Depth == 0.0` ピクセルに対して遠景レイマーチング合成を実行。）

### Pass 7: Sky LUT, 3D Volumetric Clouds & Fog
* **役割分離:** 旧「Water Reflections」は Pass 8 へ完全統合。
* **空の散乱（Sky / Aerial Perspective）:** 低解像度 2D LUT（例: $256 \times 128$）を**毎フレーム全更新**し、ゴーストを原理的にゼロにする。
* **3Dボリュメトリック雲・フォグ（4×4 チェッカーボード時間軸分散）:** 1フレームあたり 1/16 ピクセルのみ計算し、Pass 4 のモーションベクターで再投影する。履歴 UV が画面外または前後フレームの Depth 不連続を検知したピクセルは**履歴を棄却（disocclusion rejection）し、$3 \times 3$ 空間補間＋即時ブレンド重み `1.0` で更新**する。

### Pass 8: 水面専用パス, OIT, Additive/Special Forward, GPUパーティクル & バニラ特殊描画
1. **水面専用パス (`water`):**
   * Pass 6 出力 HDR（`R11G11B10F`）、Pass 3b 完了 Depth / Hi-Z、Layer 1c `TranslucentQuad`（4隅高さ・2D流速）を参照し、**SSR（Screen-Space Reflections）**（レイミス時は Pass 7 Sky LUT へフォールバック）、簡易屈折、水面〜海底 Depth 差による **Beer-Lambert 吸収** を計算して描画する。
2. **Weighted Blended OIT (`translucent` / `tripwire`):**
   * ガラス・ステンドグラス等を CPU ソートなしで 1 パス合成。ライティングには Pass 6 と同一の **`lighting_common.glsl`** を呼び出す。
3. **Additive / Special Forward (`additive` / `lightning` / `beacon_beam` / `end_portal`):**
   * OIT 重み合成による加算破綻を防ぐため、OIT 直後に分離描画する。
4. **GPUパーティクル & MSDF 看板/ネームタグ:**
   * 発生イベントのみSSBOに投げ、物理更新（2階層 `SolidMask` 衝突判定対応）と描画をGPUで完結。
5. **バニラ必須オーバーレイ & 輪郭・Mod Forward:**
   * 破壊クラック、ブロック選択枠、天候、一人称手持ちアイテム（専用Depthレンジ）を描画後、`outline` ポストパスと Mod 独自 `ShaderInstance` 用 Forward フックを実行する。

### Pass 9: TAAU, Post-Process, Mod互換フック & Dirty-GUI Composite
* モーションベクターとジッターを用い、DRS内部解像度からネイティブ解像度へ **TAAU** で復元。
* Bloom → Tonemapping → **Mod Compatibility Injection Point**（ミニマップ等）→ キャッシュ済み **HUD/GUI FBO** を1クワッド合成して出力。

---

## 7. GPUデータ構造・バインディング規約

### 7.1 論理 GPU バッファカタログ（全バッファ一覧）
各バッファは抽象ハンドラとして管理し、`GL_MAX_SHADER_STORAGE_BLOCK_SIZE >= 128 MB` を超える場合は複数バケットへ自動分割可能とする。

| 論理バッファ名 | 種別 | サイズ / 単位 | 用途・内容 |
| :--- | :--- | :--- | :--- |
| `FrameUBO` | UBO (`binding=0`, `std140`) | 288 B | `currViewProj`, `prevViewProj`, `invCurrViewProj`, `camBlock`, `camFrac`, `camDeltaToPrev`, `sunDir`, `jitter`, `currTick`, `partialTick`, `drsScale` |
| `SectionTableBuffer` | SSBO (`std430`) | Grid + 16 B/sec | `SectionGrid`（2の冪リング3D格子 `uint sectionID[]`, `0`=未ロード）＋ `SectionInfo[]`（`ivec3 origin`, `uint lightEntry`） |
| `AxisQuadBuffer` | SSBO (`std430`) | 12 B/quad | Layer 1a `PackedAxisQuad[]`（セクション局所） |
| `SubVoxelQuadBuffer` | SSBO (`std430`) | 32 B/quad | Layer 1b `SubVoxelQuad[]`（セクション局所） |
| `TranslucentQuadBuffer` | SSBO (`std430`) | 32 B/quad | Layer 1c `TranslucentQuad[]`（セクション局所） |
| `MeshletGeoBuffer` | SSBO (`std430`) | 可変 (128tri単位) | Layer 2 静的ハイポリ Meshlet 頂点/インデックス/メタデータ |
| `DynamicVertexBuffer` | SSBO (`std430`) | リングバッファ | Layer 3 エンティティ / 汎用 BER 横取り頂点（カメラ相対FP32） |
| `ClusterMetaBuffer` | SSBO (`std430`) | 32 B/cluster | 全層共通 `ClusterMeta[]`（セクション局所 `aabbMin`、`1/32` 単位 `aabbExtentPack`） |
| `VisibleClusterBuffer` | SSBO (`std430`) | 最大 $2^{24}$ 件 | Pass 2a `[0, N1)` ＋ Pass 2b `[N1, N1+N2)` 生存クラスター表＋共有アトミックカウンタ |
| `DisoccludedCandidatesBuffer` | SSBO (`std430`) | 可変 | Pass 2a で遮蔽判定されたフラスタム内候補クラスターID列（Pass 2b 入力） |
| `CompactedPrimBuffer` | SSBO (`std430`) | 4 B/prim (`uint`) | GPU Compaction 出力の 32bit V-Buffer ワード列 `[31..8] visCluster | [7..1] primID | [0] flag` |
| `PoseTransformBuffer` | SSBO (`std430`) | 96 B/pose | 汎用動的インスタンス・Contraption・関節パーツ姿勢 `PoseTransform[]` |
| `KineticInstanceBuffer` | SSBO (`std430`) | 64 B/inst | Flywheel 定速回転インスタンス `KineticInstance[]` |
| `VoxelBrickSummaryBuffer` | SSBO (`std430`) | 8 B/sec | `SolidMask` 粗い 4×4×4 非空ブリックマスク (`uvec2`) |
| `VoxelBrickDataBuffer` | SSBO (`std430`) | 512 B/sec | `SolidMask` 詳細 4×4×4 ボクセルマスク (`uvec2[64]`, フルキューブのみ `1`) |
| `VoxelApproxBuffer` | SSBO (`std430`) | 520 B/sec | `ApproxMask`（`uvec2` summary 8B + `uvec2[64]` data 512B; フル＋葉＋$\ge 50\%$非フル） |
| `SparseLightPoolBuffer` | SSBO (`std430`) | 4 KB/page | Paged 光源プール（既定 `maxLightPages = 24,576` ≒ 96 MB） |
| `MaterialTableBuffer` | SSBO (`std430`) | 構造体配列 | `(bucketID, baseLayer, frameCount, frameTime, pbrFlags, alphaCutoff)` |
| `LightClusterBuffer` | SSBO (`std430`) | ヘッダ+配列 | 動的光源配列＋Clustered Shading グリッド (`16×9×24`)・光源インデックスリスト |
| `TileListBuffer` | SSBO (`std430`) | タイル配列 | Pass 4 が生成する単一バケット/複数バケット/Layer2-3混在タイル座標リスト＋VRSフラグ |
| `IndirectCommandBuffer` | SSBO / Indirect | コマンド配列 | `DrawArrays/ElementsIndirectCommand` ＋ `DispatchIndirectCommand` |
| `IndirectCountBuffer` | `GL_PARAMETER_BUFFER` / SSBO | カウンタ配列 | `glMultiDraw*IndirectCount` 用 GPU 生成ドロー数カウンタ |
| `ParticleBuffer` | SSBO (`std430`) | パーティクル配列 | Pass 8 GPUパーティクル状態＆生成リング |

### 7.2 パスローカル・バインディング規約 & 起動時最小リミット検証
OpenGL 4.6 Core 最小保証（1ステージ SSBO $\le 8$、コンピュートテクスチャ/イメージ $\le 16$）を全パスで厳守するため、グローバル固定バインディングを廃止し **パスごとに `binding = 0..7` へ割り当てる**（`FrameUBO` は全パス共通 `UBO binding = 0`）。

* **起動時必須リミット検証（M4 ステップ3）:**
  * `GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS >= 8`
  * `GL_MAX_VERTEX_SHADER_STORAGE_BLOCKS >= 8`
  * `GL_MAX_FRAGMENT_SHADER_STORAGE_BLOCKS >= 8`
  * `GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS >= 8`
  * `GL_MAX_COMPUTE_TEXTURE_IMAGE_UNITS >= 16`
  * `GL_MAX_SHADER_STORAGE_BLOCK_SIZE >= 134,217,728` (128 MB)
  * 上記のいずれか1つでも未達の場合、即座に **`FALLBACK_SODIUM`** へ遷移しログに未達項目を記録する。

#### パス別 SSBO バインディング表（`0..7`）＆ Compute テクスチャ/イメージ使用数
| パス | SSBO `0` | SSBO `1` | SSBO `2` | SSBO `3` | SSBO `4` | SSBO `5` | SSBO `6` | SSBO `7` | Compute Tex/Img数 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **Pass 2a (Static)** | `SectionTable` | `ClusterMeta` | `VisibleCluster` | `DisoccludedCand` | `CompactedPrim` | `IndirectCmd` | `IndirectCount` | — (7本) | `1` (Prev Hi-Z) $\le 16$ |
| **Pass 2a (Dyn/Kin)** | `SectionTable` | `ClusterMeta` | `VisibleCluster` | `PoseTransform` | `KineticInstance` | `CompactedPrim` | `IndirectCmd` | `IndirectCount` (8本) | `1` (Prev Hi-Z) $\le 16$ |
| **Pass 2b-1 (SPD Hi-Z)** | `SpdCounter` | — | — | — | — | — | — | — (1本) | `7` (Depth + 6 Mips) $\le 16$ |
| **Pass 2b-2 (Cull 2)** | `SectionTable` | `ClusterMeta` | `DisoccludedCand` | `VisibleCluster` | `CompactedPrim` | `IndirectCmd` | `IndirectCount` | — (7本) | `1` (Curr Hi-Z) $\le 16$ |
| **Pass 3a (L1/L2)** | `SectionTable` | `VisibleCluster` | `CompactedPrim` | `AxisQuad` | `SubVoxelQuad` | `MeshletGeo` | `PoseTransform` | `KineticInstance` (8本) | N/A (Graphics; `IndirectCount`=`GL_PARAMETER_BUFFER`) |
| **Pass 3a (L3)** | `VisibleCluster` | `CompactedPrim` | `DynamicVertex` | `PoseTransform` | — | — | — | — (4本) | N/A (Graphics) |
| **Pass 3b (Cutout L1)** | `SectionTable` | `VisibleCluster` | `CompactedPrim` | `AxisQuad` | `SubVoxelQuad` | `PoseTransform` | `MaterialTable` | — (7本) | N/A (Graphics + Alpha Tex) |
| **Pass 3b (Cutout L2/3)** | `SectionTable` | `VisibleCluster` | `CompactedPrim` | `MeshletGeo`/`DynVtx` | `PoseTransform` | `KineticInstance` | `MaterialTable` | — (7本) | N/A (Graphics + Alpha Tex) |
| **Pass 4 (MV/Tile/VRS)** | `SectionTable` | `VisibleCluster` | `ClusterMeta` | `PoseTransform` | `KineticInstance` | `MaterialTable` | `TileList` | `IndirectCmd` (8本) | `4` (VBuf, Depth, MV out, VRS out) $\le 16$ |
| **Pass 5a-1 (LightCull)** | `LightCluster` | — | — | — | — | — | — | — (1本) | `1` (Depth) $\le 16$ |
| **Pass 5a-2 (VoxelDDA)** | `SectionTable` | `VoxelBrickSummary` | `VoxelBrickData` | `VoxelApprox` | — | — | — | — (4本) | `4` (Depth, VBuf, SM, Out) $\le 16$ |
| **Pass 5b (ShadowMap)** | `SectionTable` | `VisibleCluster` | `CompactedPrim` | `SubVoxelQuad`/`Meshlet`/`Dyn` | `PoseTransform` | `KineticInstance` | `MaterialTable` | — (7本) | N/A (Graphics SM) |
| **Pass 6a (Single-Bucket L1)** | `SectionTable` | `VisibleCluster` | `AxisQuad` | `SubVoxelQuad` | `SparseLightPool` | `MaterialTable` | `LightCluster` | `TileList` (8本) | `9` (1 Bucket×3 + Biome + VBuf + Depth + ShadowAO + SkyLUT + HDR out) $\le 16$ |
| **Pass 6b (Multi-Bucket L1)** | `SectionTable` | `VisibleCluster` | `AxisQuad` | `SubVoxelQuad` | `SparseLightPool` | `MaterialTable` | `LightCluster` | `TileList` (8本) | $\le 16$ (C4 縮退/Bindless/分割ディスパッチ保証) |
| **Pass 6b-decode (L2/3)** | `SectionTable` | `VisibleCluster` | `AxisQuad` | `SubVoxelQuad` | `MeshletGeo` | `PoseTransform` | `KineticInstance` | `TileList` (8本; L3時は `DynVtx` 入替) | `2` (VBuf + Scratch out) $\le 16$ |
| **Pass 6b-shade (L2/3)** | `SectionTable` | `SparseLightPool` | `MaterialTable` | `LightCluster` | `TileList` | — | — | — (5本) | $\le 16$ (C4 保証 + Scratch in + HDR out) |
| **Pass 8a (Water/OIT/Fwd)** | `SectionTable` | `VisibleCluster` | `CompactedPrim` | `TranslucentQuad`/`Dyn` | `SparseLightPool` | `MaterialTable` | `LightCluster` | `PoseTransform` (8本) | N/A (Graphics + HDR/Depth/SkyLUT/Buckets) |
| **Pass 8b (Particles)** | `SectionTable` | `VoxelBrickSummary` | `VoxelBrickData` | `ParticleBuffer` | — | — | — | — (4本) | `2` (Depth, Normal) $\le 16$ |

### 7.3 主要構造体（GLSL `std140` / `std430` — 64bit非依存 `uvec2` 標準）

```glsl
// 32bit Visibility Buffer: GL_R32UI (CompactedPrimBuffer と同一フォーマット)
// bit [31..8] : VisibleClusterID (24bit, max 16,777,216)
// bit [7..1]  : LocalPrimitiveID (7bit, 0..127: Layer1=QuadID, Layer2/3=TriID)
// bit [0]     : Flag (1bit, Cutout/DoubleSided/Dynamic)

// FrameUBO (288 bytes, std140, UBO binding = 0)
layout(std140, binding = 0) uniform FrameUBO {
    mat4  currViewProj;        // カメラ原点 (64B)
    mat4  prevViewProj;        // 前フレームカメラ原点 (64B)
    mat4  invCurrViewProj;     // カメラ原点逆行列 (64B)
    ivec3 camBlock; int _pad0; // 整数カメラ座標 (16B)
    vec3  camFrac;  float _pad1; // カメラ小数座標 [0,1) (16B)
    vec3  camDeltaToPrev; float _pad2; // prevCam - currCam (double減算→FP32) (16B)
    vec4  sunDirAndIntensity;  // xyz=sunDir, w=intensity (16B)
    vec4  jitterAndRes;        // xy=jitter, zw=renderWidth/Height (16B)
    uint  currTick; float partialTick; float drsScale; uint frameIndex; // (16B)
} u_Frame;

// SectionTable: SectionInfo (16 bytes, std430)
struct SectionInfo {
    ivec3 origin;     // セクション最小角のワールド整数ブロック座標 (sectionCoord * 16)
    uint  lightEntry; // bit31=1: bits[30..0] SparseLightPool 4KBページIdx
                      // bit31=0: bits[7..0] 均一ライト [skyLight:4][blockLight:4]
};

// Layer 1a: 軸並行フルブロック面 (12 bytes, std430)
struct PackedAxisQuad {
    uint posAndSize;     // [x:4][y:4][z:4][w_minus1:4][h_minus1:4][faceDir:3][rotHashFlag:1][flags:8]
    uint materialAndUV;  // [materialID:16][uvOffsetPack:16]
    uint sectionAndMeta; // [chunkSectionID:20][subFlags:12]
};

// Layer 1b: 非フルブロック・任意形状静的ブロック (32 bytes, std430)
struct SubVoxelQuad {
    uint w0; // [p0.x:16][p0.y:16]  p0: unsigned 16bit (float(raw)/2048.0 - 8.0)
    uint w1; // [p0.z:16][e1.x:16]  e1,e2: signed 16bit (float(int16(raw))/2048.0)
    uint w2; // [e1.y:16][e1.z:16]  normal = normalize(cross(e1, e2)) (非格納)
    uint w3; // [e2.x:16][e2.y:16]
    uint w4; // [e2.z:16][materialID:16]
    uint w5; // [u0:10][v0:10][u1:10][tintType:2]  (tint: 0=none,1=grass,2=foliage,3=water/other)
    uint w6; // [v1:10][u2:10][v2:10][reserved:2]  (uv3 = uv1 + uv2 - uv0)
    uint w7; // [chunkSectionID:20][flags:12]      (flags: [cutout:1][doubleSided:1][emissive:1][noShade:1][reserved:8])
};

// Layer 1c: 流体・透過静的ブロック (32 bytes, std430)
struct TranslucentQuad {
    uint w0; // [p0.x:16][p0.y:16]  (SubVoxelQuad と同一座標デコード)
    uint w1; // [p0.z:16][e1.x:16]
    uint w2; // [e1.y:16][e1.z:16]
    uint w3; // [e2.x:16][e2.y:16]
    uint w4; // [e2.z:16][materialID:16]
    uint w5; // [h00:8][h10:8][h01:8][h11:8]  4隅正規化流体高さ (0..1, raw/255.0; 非流体時は0)
    uint w6; // [flow2D:8][u0:6][v0:6][du:6][dv:6] (flow2D: [flowX:4][flowY:4] signed)
    uint w7; // [chunkSectionID:20][flags:12] ([isFluid:1][isWater:1][doubleSided:1][emissive:1][tintType:2][renderClass:2][reserved:4])
};

// 全層共通 クラスターメタデータ (32 bytes, std430 — vec3アライメント厳守)
struct ClusterMeta {
    uint  layerAndFlags;   // [layerID:3][faceDir:3][primCount_minus1:7][flags:19]
    uint  primitiveOffset; // 各層バッファ内の先頭オフセット
    uint  instanceOrChunk; // SectionID (20bit) または PoseTransform / KineticInstance ID
    uint  normalConePack;  // Octahedral軸(16bit) + 頂角cos(8bit) + pad(8bit)
    float aabbMinX;        // セクション局所最小座標 (スカラーfloat×3で16B膨張を回避)
    float aabbMinY;
    float aabbMinZ;
    uint  aabbExtentPack;  // [dx:10][dy:10][dz:10][pad:2] (1/32ブロック単位, 上限約31.97ブロックへ切上げ)
};

// 汎用動的インスタンス・Contraption・関節パーツ姿勢 (96 bytes, std430)
struct PoseTransform {
    vec4 currRow0, currRow1, currRow2; // 48B (カメラ相対 3x4 行優先アフィン行列)
    vec4 prevRow0, prevRow1, prevRow2; // 48B (前フレームカメラ相対 → モーションベクター用)
};

// Flywheel 定速回転インスタンス (64 bytes, std430, 16Bアライン)
struct KineticInstance {
    vec3  localPos;       uint sectionID;     // 16B (セクション局所座標 + SectionTable ID)
    vec3  rotAxis;        float angularVel;   // 16B (rad/tick)
    float basePhase;      int   baseTick;     // 8B  (速度変更時の基準位相と基準ティック)
    float prevAngularVel; uint  meshletBase;  // 8B  (前フレーム角速度 + Meshlet先頭)
    uint  materialID;     uint  lightPacked;  // 8B
    uint  flags;          uint  _pad;         // 8B
};
// 位相計算:
// float dt = float(u_Frame.currTick - baseTick) + u_Frame.partialTick;
// float phase = mod(basePhase + angularVel * dt, 6.2831853);
// (angularVel 変化フレームに CPU 側で旧位相→basePhase、currTick→baseTick、旧速度→prevAngularVel を更新)

// 2階層 ボクセルビットマスク（SolidMask / ApproxMask 共通 520 bytes/section, std430）
// Summary: uvec2 (8B)      — bit i = Morton(bx,by,bz) ブリックが非空か
// Data   : uvec2[64] (512B) — 各4x4x4ブリック内の64bitマスク
```

---

## 8. 遠景拡張仕様（Voxel Clipmaps — Optional / Phase 5+）
クライアントはサーバー送信範囲外のチャンクを持たないため、Voxel Clipmaps のデータ源と合成仕様を以下と定義する（Distant Horizons 検出時は自動無効化）：
1. **ローカル永続LODキャッシュ（容量上限＆LRU必須）:**
   * 一度訪れたチャンク（24セクション）の 2階層ボクセルマスク＋代表色を zstd/RLE 圧縮保存する（**実測目安 4〜16 KB/チャンク**：平坦地・海洋で 1〜3 KB、複雑な建築・洞窟で 16 KB 前後）。
   * キャッシュ DB には **上限容量（既定 2 GB）と LRU 削除ポリシー** を必須実装する。
2. **シングルプレイ限定バックグラウンド生成:** 統合サーバー環境では未訪問の遠景チャンクをバイオーム／ハイトマップから低優先度スレッドで事前生成する。
3. **V-Buffer との合成方法:**
   * Pass 6 完了後、Reversed-Z 深度が **`Depth == 0.0`**（通常描画距離外または空）のピクセルのみを対象に Clipmap レイマーチングを実行する。
   * ヒット時は仮想 Reversed-Z 深度とライティング済み色を出力し、通常描画距離境界（**`[renderDist - 2, renderDist]` チャンク**）を距離ディザ／アルファフェードで滑らかに接続して継ぎ目と二重描画を防ぐ。

---

## 9. エージェント検証・品質ゲート（CIループ）

エージェントは各タスク完了時に必ず以下の自動チェックを通過させること（コマンド例: `./gradlew check validateShaders lintShaders checkModuleBoundaries`）。

1. **GLSL静的検証 ＋ C4サンプラ配列静的リント ＋ 実機ドライバ検証:**
   * `validateShaders`: 全GLSL 460 Coreシェーダーに対して `glslangValidator -G --target-env opengl` を実行しエラー・警告ゼロを確認。
   * `lintShaders` (**C4**): サンプラ配列（例: `u_Bucket[...]`）に対する**非定数添字を検出した場合にビルドを失敗させる**静的GLSLリントを実行。
   * **M7 FP16 単一ソース規約:** FP16 対応パスが `fp16_types.glsl` の型エイリアスのみで記述され、シェーダーファイルが二重管理されていないことを検証。
   * `glslangValidator` 未対応のベンダー拡張パス（`EXT_mesh_shader` / `NV_mesh_shader` 等）はヘッドレスGLFWコンテキストによる実機コンパイルテストで検証。
2. **GL Debug厳格モード & C2オーバーフロー検証:**
   * 実行時に `GL_KHR_debug` を同期コールバックで有効化し、`HIGH` / `MEDIUM` エラーで即時フェイル。
   * `VisibleClusterBuffer` の $2^{24}$ 超過時に超過分が安全に破棄され、`GL_KHR_debug` 通知＋統計カウンタが動作することを検証。
3. **構造体レイアウト・パスバインディング・モジュール境界単体テスト:**
   * `checkModuleBoundaries`: `core-gl` および `pipeline` に MC / Sodium / Loader / Flywheel への import がゼロであることを自動検証。
   * `core-gl` の JUnit テストで全UBO/SSBO構造体（`FrameUBO` 288B, `SectionInfo` 16B, `PackedAxisQuad` 12B, `SubVoxelQuad` 32B, `TranslucentQuad` 32B, `ClusterMeta` 32B, `PoseTransform` 96B, `KineticInstance` 64B, `VoxelBrick` 520B）のバイトサイズ・オフセットが `std140` / `std430` と完全一致することを検証。
   * §7.2 全パスの SSBO バインド数（$\le 8$）および Compute テクスチャ/イメージユニット数（$\le 16$）の上限超過がないことを自動検証。
4. **Render Graph・アロケータ・C3/C6不変条件テスト:**
   * DAGトポロジカルソート、プール再利用、バリア挿入、Staging DMAリング、フリーリスト管理、Sparse Light Pool の O(1) フリースタックおよび `maxLightPages` 枯渇時の遠方退避、`SolidMask ⊆ ApproxMask` 不変条件を MC 非依存で JUnit テスト。
5. **Timestampプロファイリング＆自動画質・性能比較:**
   * 固定シード・固定カメラのテストワールドを自動起動し、**`glQueryCounter(GL_TIMESTAMP)`** でパス別GPU時間（SPD Hi-Z $\le 0.15\text{ ms}$/回、Pass 5b Shadow Map 合計 **$\le 1.0\text{ ms}$ @1440p**）・CPUフレームタイム・VRAM使用量を計測し、退行やゴースト／画面破損がないことを確認する。

---

## 10. 段階的実装ロードマップ（依存関係整合版）

### Phase 0: 技術スパイク & バージョン固定
* [ ] `gradle.properties` で **Sodium `0.6.13`** および **Flywheel `1.0.7`** のパッチバージョンを固定
* [ ] Sodium 内部クラス（`ChunkBuilderMeshingTask`, `DefaultChunkRenderer`, `RenderSectionManager`）と Flywheel `1.0.7` `Backend` SPI の公開範囲を実ソース検証し、Mixin 境界契約を確定

### Phase 1: MVP（最小動作パイプライン＆安全基盤）
* [ ] マルチモジュールGradle構築（`core-gl`, `pipeline`, `mc-bridge`, `shader-spec`, `tools`）＋ CIゲート整備
* [ ] GLFW 4.6 Core 2段階要求Mixin（`3.2 Core` リトライ ＋ `FALLBACK_SODIUM` ＋ §7.2 最小リミット検査）
* [ ] `core-gl` 骨格（DSAラッパー, StateTracker, Explicit-Flush RingBuffer, StagingDMA, ShaderCompiler + BinaryCache, `GL_KHR_debug`, Timestampプロファイラ）
* [ ] Frame Prologue（Pass 1）＋ 最小 Render Graph（DAG解決・プール再利用・バリア挿入）＋ Reversed-Z ＋ **`SectionTableBuffer` 整数セクション原点カメラ相対座標**
* [ ] Sodium `0.6.13` フック → Layer 1a (`12B`) / Layer 1b (`32B`) 統合 → GPU Compaction（32bit V-Buffer ワード出力）＋ 32bit V-Buffer (`R32UI`, Pass 3a不透明＋Pass 3b Cutout)
* [ ] **MVP 暫定 Resolve（M5）:** `TextureAtlas.LOCATION_BLOCKS` を単一 `sampler2D` としてバインドし、`resolve_mvp.comp`（`max(dot(N, sunDir), 0.0) * 0.6 + 0.4`）で V-Buffer 復元と座標系の正しさを単体検証

### Phase 2: ジオメトリ・帯域・本格2-Passカリング
* [ ] 解像度バケット別 `GL_TEXTURE_2D_ARRAY` ＋ 64px以上BC7/BC5/BC4圧縮 ＋ `.mcmeta` ゼロ転送アニメ ＋ **C4 `switch (bucketID)` & 16ユニット縮退**
* [ ] 2Dバイオームカラーマップ ＋ **Sparse Light Pool（`lightEntry` 均一/ページ二相管理, 既定 24,576 ページ, 8-tap トライリニア）**
* [ ] SWAR標準（＋Vector APIオプション）による **Layer 1a完全Greedy Meshing** ＋ 6方向バケット ＋ クラスター化
* [ ] **本格 2-Pass SPD Hi-Z GPUオクルージョンカリング**（前フレームリプロジェクション→Pass 3a→SPD Hi-Z→Pass 3b追加描画、`VisiblePass2`+Cutout==0時は2回目Hi-Zスキップ）＋ Front-to-Backソート
* [ ] GPUフリーリストアロケータ ＋ オンGPUバーストメッシャー ＋ 葉っぱの遠距離ソリッド化／Stochastic Alpha

### Phase 3: モーションベクター・V-Buffer高度化・ハイブリッド影＆ライティング
* [ ] **モーションベクター生成 (`GL_RG16F`)**（`camDeltaToPrev` 静的深度復元 ＋ 動的オブジェクト前フレーム行列）
* [ ] **Tile Classification (8×8, 5bit `bucketMask` 単一/複数バケット分離)** ＋ `glDispatchComputeIndirect` ＋ **ソフトウェアVRS**
* [ ] `R11G11B10F` / Octahedral Normal / `fp16_types.glsl` 単一ソースFP16演算の全面適用
* [ ] **ハイブリッド影（`SolidMask` + `ApproxMask` 2階層DDA距離ブレンド）** ＋ **非フルブロック/葉/動的 Shadow Map（$\le 1.0\text{ ms}$ @1440p）** ＋ Screen-Space Contact Shadows
* [ ] **Clustered Shading (`16×9×24`)** ＋ **`lighting_common.glsl`** 単一ソース化

### Phase 4: Modエコシステム完全制覇 & バニラ完全互換
* [ ] **Flywheel `1.0.7` 統合アダプターバックエンド**（`KineticInstance` 64B 整数ティック位相・速度変更時再基準化 ＋ Contraption `PoseTransform` 96B）
* [ ] 静的ハイポリ（$>24$ クワッド）のチャンク分離＆自動Instancing ＋ Meshlet / Normal Cone Culling（＋ `EXT_mesh_shader` / `NV_mesh_shader` 2経路オプション）
* [ ] エンティティ関節アニメーションのGPUオフロード（`PoseTransform` 96B）＋ `VertexConsumer` 横取り Bindless MDI ＋ **BER自動キャッシュ（非WCハッシュ＋ラウンドロビン定期再検証）**
* [ ] **Layer 1c (`TranslucentQuad` 32B)** ＋ **水面専用パス（SSR / 屈折 / Beer-Lambert吸収）** ＋ **Weighted Blended OIT (`lighting_common.glsl`)** ＋ **Additive/Special Forward 分離** ＋ **`RenderType` 写像統合**
* [ ] GPUパーティクル ＋ MSDF看板/ネームタグ ＋ バニラ特殊描画（一人称手持ち・破壊枠・天候・`outline`等）＋ Mod互換フック ＋ **HUD/GUI Dirtyキャッシュ**

### Phase 5: 時間軸処理・アップスケーリング・エコシステム・超遠景
* [ ] **256×128 毎フレーム全更新 Sky LUT** ＋ **1/16 時間軸分散 3Dボリュメトリック雲・フォグ（disocclusion 棄却付き）**
* [ ] **TAAU** ＋ **DRS（動的解像度スケーリング `0.70`〜`1.00`）**
* [ ] 外部シェーダーパックローダー（`pipeline.json` + GLSL 460）＆ リファレンスPBRシェーダー / OSSシェーダー移植ベンチマーク
* [ ] **Voxel Clipmaps**（4〜16 KB/チャンク圧縮、2 GB LRU キャッシュ DB、`Depth == 0.0` 合成＋`[renderDist-2, renderDist]` フェード、Distant Horizons 共存時自動オフ）
