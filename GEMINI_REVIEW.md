# GTNH RTX Remix (`codex/renderer-next`) 交叉代码审查报告

审查基准提交：`3ecc39590e8fed3ccb0d26d5b463d4c918b209a7` (`codex/renderer-next`)  
审查范围：`RendererScene`、`RendererFrameCoordinator`、`ChunkManager`、`TerrainSectionMeshes`、`RemixMeshStore`、`RemixMaterialStore`、`RemixTextureStore`、`RemixEntitySubmitter`、`RemixSession`、`TerrainScene`、`TerrainAtlas`、`TerrainComposite`、`GeometryDepthMask`、`CeleritasTranslucentCapture`、`StainedGlassFaces`、`StainedGlassPaneFaces`、`WorldRendererMixin`、`TessellatorColorHandoff`、`WorldEntityCapture`。

---

## 高优先级问题（功能缺陷 / 错误回退 / 视觉错误）

### [R-01] `disableWater=true` 时物理玻璃在特定条件下被静默跳过
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/client/RemixSession.java` L615-L618
- **代码**：
  ```java
  if (tessellatorColor == null && !game.gameSettings.anaglyph
          && !lateRasterCheckpointFailed && (chestCaptureReady || entityCaptureReady || waterAllowed(game))) {
      if (worldFrame.deferOpaqueCapture(() -> checkpointLateRaster(game))) return;
  }
  ```
- **触发条件**：开启 `-Drtxremix.gtnh.primaryScene=true -Drtxremix.gtnh.physicalGlass=true -Drtxremix.gtnh.disableWater=true`，且箱子/实体捕获不可用（例如 `entityCaptureFailed` 或关闭实体捕获路径且无箱子捕获）。
- **风险**：条件表达式遗漏了 `glassAllowed(game)`，导致 `deferOpaqueCapture` 不会执行，`worldFrame.hasLateOpaqueCapture()` 为 `false`，进而 `captureDeferredTranslucency` 直接跳过，物理玻璃完全失效且无任何日志警告。
- **修复建议**：将条件改为 `(chestCaptureReady || entityCaptureReady || waterAllowed(game) || glassAllowed(game))`。
- **复现方法**：构造 `RemixSession` / JVM 场景使 `waterAllowed=false, chestCaptureReady=false, entityCaptureReady=false, glassAllowed=true`，观察 `afterEntities` 未进入 `deferOpaqueCapture`。

### [R-02] 玻璃与水共享单点失败闸门：任一上传失败会连带关闭另一方
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/terrain/TerrainScene.java` L125-L129, L202-L218
- **代码**：
  ```java
  public boolean collectTranslucentGeometry(List<TerrainSection.Build> builds, List<DepthGeometry> water,
          List<DepthGeometry> glass, List<DepthGeometry> fallback) {
      return !waterUploadFailed && !glassUploadFailed
              && chunks.collectTranslucentGeometry(builds, water::add, glass::add, fallback::add);
  }
  ```
- **触发条件**：运行期间任一区块的水面网格上传失败 (`waterUploadFailed = true`) 或玻璃网格上传失败 (`glassUploadFailed = true`)。
- **风险**：
  1. 即使 `physicalGlass=false` 时水失败、或玻璃上传失败时水完全正常，`!waterUploadFailed && !glassUploadFailed` 会让 `collectTranslucentGeometry` 永久返回 `false`，把水面和玻璃**一起**踢回宿主渲染。
  2. 更隐蔽的是：若 `glassUploadFailed` 在运行中途变为 `true`，`TerrainScene.upload()` (L211) 会跳过 `uploadLayer(..., GLASS)`，既不上传玻璃网格，也没把那些玻璃四边形放进 `translucentFallback`，导致后续区块的深度遮罩缺失该玻璃区域。
- **修复建议**：将 `waterUploadFailed` 与 `glassUploadFailed` 解耦：当仅 `glassUploadFailed` 时，把 `GLASS` 组四边形降级放入 `translucentFallback` 并在 `RemixSession.glassAllowed` 中返回 `false`，保持水面正常运行；反之亦然。
- **复现方法**：单元测试中模拟一次 `DrawGroup.GLASS` 上传抛异常，随后调用 `collectTranslucentGeometry` 验证水面依然应可正常收集。

### [R-03] 玻璃合成片段着色器缺少大气透视且对折射/斜角像素过于严格
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/client/TerrainComposite.java` L267-L276
- **代码**：
  ```glsl
  if (hasGlass && physical.g > 0.5) {
      float background = texture(opaqueDepth, uv).r;
      if (!depthMatches(traced, nearest, 0.0)
              && !(surface(background) && depthMatches(traced, background, 0.0))
              && !(background >= 1.0 && traced >= 1.0)) discard;
      color = vec4(texture(remixColor, tracedUv).rgb, 1.0);
  }
  ```
- **触发条件**：
  1. 室外远景查看玻璃窗/玻璃建筑（有大气雾密度 `aerialDensity > 0`）。
  2. 以斜视角观察完整染色玻璃块或多层玻璃，主光线经 IOR=1.50 折射偏移后击中深度不同于屏幕直线上 `opaqueDepth(uv)` 的背景物体（例如近处柱子或远处墙面）。
- **风险**：
  1. L273 未调用 `applyAerialPerspective(...)`，而同块内水 (L275) 与不透明地形 (L252/L353) 均应用了大气透视，导致远处玻璃在雾中发亮突兀。
  2. L270-L271 使用 `slope = 0.0` 且仅允许 `traced` 匹配 `nearest` 或屏幕同像素 `background` 深度。当 RTX Remix 在 `remixDepth` 输出折射后的首命中深度、或斜面上存在 DLSS/NRD 亚像素抖动时，像素会直接 `discard`，在玻璃中心出现斑驳的“原版半透明贴片漏出”。
- **修复建议**：
  1. 对玻璃输出应用 `applyAerialPerspective(..., viewDepth(nearest))`。
  2. 玻璃像素的深度验证改用类似水面的下界检查：`surface(traced) && viewDepth(traced) >= viewDepth(nearest) - depthTolerance(viewDepth(nearest))`（或放宽折射背景容差并考虑 `depthSlope`），避免真实折射反而触发回退。
- **复现方法**：在 `rtx-transparency-room.schematic` 中斜看厚染色玻璃块背后错落的柱子/金属板，对比 `traced` 深度与 `opaqueDepth(uv)` 差异。

### [R-04] `StainedGlassFaces.separateMedia` 在上传阶段读取实时 `World`，存在跨帧竞态且遗漏跨介质界面
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/terrain/TerrainScene.java` L331、`StainedGlassFaces.java` L17-L20
- **触发条件**：
  1. 区块在帧 $N$ 捕获并进入待上传/异步队列（`asyncTerrain=true` 时可能延迟数帧上传），期间相邻玻璃被破坏或替换。
  2. 染色玻璃块与水、冰、无色玻璃或工业玻璃直接相邻。
- **风险**：
  1. `TerrainScene.prepareSurface` 在上传时回查 `game.theWorld.getBlock(...)`，读到的是新世界状态而非捕获快照时的邻接状态，可能漏移或误移共享面。
  2. `StainedGlassFaces` 仅检查 `world.getBlock(...) == Blocks.stained_glass`，对“染色玻璃↔水”“染色玻璃↔冰”等不同介质界面不做分离，导致共面 Z-fighting 与介质进出顺序错误。
- **修复建议**：迁移至 `com.nvidia.rtxremix.core.TranslucentMediaBoundary.separateMedia(...)`，覆盖所有物理透明介质，并在捕获时对边界介质编码做轻量快照（或至少在渲染线程捕获阶段采集区块 + 1 格边界的介质 ID）。

### [R-05] `CeleritasTranslucentCapture` 仅核对 `getIcon(1, meta)`，对多面不同贴图的资源包/工业玻璃会整块回退
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/terrain/CeleritasTranslucentCapture.java` L47-L50
- **代码**：
  ```java
  cubes[meta] = new GlassSprite(TerrainScene.Layer.STAINED_GLASS,
          SpriteBounds.of(Blocks.stained_glass.getIcon(1, meta)), null);
  ```
- **触发条件**：用户安装为玻璃顶面/侧面分配不同贴图的资源包，或后续将具有顶/底/侧独立贴图的工业玻璃接入该路径。
- **风险**：侧面 UV 落在该 `SpriteBounds` 之外，触发 `incompleteGlass.set(owner)`，整个方块的 6 个面全部被踢回 `TRANSLUCENT_FALLBACK`。
- **修复建议**：对完整方块采集 `side = 0..5` 去重后的 `SpriteBounds[]` 列表进行匹配；仅当某个面的 UV 不匹配任何已知面贴图（如 CTM 连接纹理或模组覆盖层）时才标记 `incompleteGlass`。

---

## 中优先级问题（架构瓶颈 / 同步开销 / 资源包与光照完整性）

### [R-06] `TerrainAtlas.stainedGlassMaterial()` 未绑定自发光贴图
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/terrain/TerrainAtlas.java` L122-L129
- **触发条件**：资源包通过 LabPBR `_s` 为玻璃提供自发光像素，或未来接入 GTNH 自发光玻璃（如 Infinity/Quark/Hawking/AE2 荧光石英玻璃）。
- **风险**：与 `createMaterial()` (L160) 及 NVIDIA 上游 `BlockTextureManager.java:613-616` 不同，`stainedGlassMaterial()` 未绑定 `pbr.emission()`，自发光信息丢失。
- **修复建议**：接入 `TranslucentMaterialProfile.toMaterialInfo(...)`，按 profile 的 `sampleAtlasEmission` 决定是否绑定 `pbr.emission()`。

### [R-07] `primaryScene` 模式下每帧两次完整 RTX 提交及多张全屏帧缓冲复制
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/client/RemixSession.java` L303, L706、`TerrainComposite.java` L518-L519, L541-L542, L572-L573, L714-L719
- **触发条件**：启用 `-Drtxremix.gtnh.primaryScene=true`（加 `physicalGlass` / `captureFirstPerson`）。
- **风险**：
  1. 单个游戏帧内先执行 `renderPrimaryTerrain` 提交一次 RTX 场景（不透明底图），再在 `beforeRenderLast` 提交第二次 RTX 场景（含实体+水面+玻璃）。两次 `api.submit()` 会让光追器、DLSS 运动矢量与 Ray Reconstruction 时域累积把同一游戏帧视作两帧处理，可能造成时域鬼影、闪烁或半帧率天花板（正如 `ARCHITECTURE.md` L77 提示，需 RTX 5070 重点验证）。
  2. 同一帧内最多触发 7~9 次全分辨率 `glCopyTextureSubImage2D`（`beforeLateColor/Depth`、`beforeWaterColor/Depth`、`afterWaterColor/Depth`、`beforeHandColor/Depth`、`rasterColor`）。在 2560×1440 分辨率下，每帧额外带宽拷贝约 130–170 MB。
- **修复建议**：后续在实机确认覆盖率后，推进单次主场景提交（用统一世界深度替代首轮底图提交），并将无变化阶段的颜色/深度复制合并为按需快照（例如仅在检测到实际有透明区块绘制时才拷贝 `beforeWaterColor`）。

### [R-08] `TessellatorColorHandoff` 每帧存在同步 GPU 回读停顿
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/client/TessellatorColorHandoff.java` L150-L163, L188-L193
- **触发条件**：启用 `-Drtxremix.gtnh.tessellatorRtxColor=true`（非 `primaryScene` 模式）且每帧存在候选 Tessellator 批次。
- **风险**：`glGetNamedBufferSubData(counts, 0, result)` 与 `glGetQueryObjectui(queries[i], GL_QUERY_RESULT)` 在主渲染线程强制等待 GPU 计算着色器与遮挡查询完成，造成完整 CPU-GPU 管线气泡；同时每个候选批次执行 3 次全屏纹理复制。
- **修复建议**：该路径仅作为实验开关保留（默认关闭，且与 `primaryScene` 互斥）。若未来需保留，建议以统一主场景接管替代同步回读验证。

### [R-09] `StainedGlassPaneFaces` 使用精确浮点相等判断边缘坐标
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/terrain/StainedGlassPaneFaces.java` L35-L40
- **代码**：
  ```java
  boolean narrowX = minX == x + LOWER_EDGE && maxX == x + UPPER_EDGE;
  boolean narrowZ = minZ == z + LOWER_EDGE && maxZ == z + UPPER_EDGE;
  ```
- **风险评估**：经本次在 `TranslucentGeometryPipelineTest` 对 `FORGE`、`VANILLA_LIKE`、`COMPACT` 三种格式全部 16 种水平连接拓扑自动化验证，`7/16 = 0.4375` 与 `9/16 = 0.5625` 均为 $2^{-4}$ 精确二进制小数，Celeritas COMPACT（1/65536 步进）也能精确还原，**原版玻璃板当前不触发故障**。但若未来扩展到模组玻璃板或任何引入 `1e-5` 浮点微移（例如媒体分离后）的场景，`==` 会静默跳过盖面去重。
- **修复建议**：改用容差比较 `Math.abs(minX - (x + LOWER_EDGE)) <= 1e-4f`，并确保 `removeOverlappingCaps` 始终在 `separateMedia` 之前执行。

### [R-10] `tools/New-TransparencyTestRoom.py` 中 GTNH 强化玻璃元数据有误
- **文件与位置**：`tools/New-TransparencyTestRoom.py` L23, L86
- **问题**：第 23 行映射 `"reinforced": (240, "gregtech:gt.blockglass1")`，第 86 行放置默认 `meta=0`。经 GTNH 2.9.0 `gregtech-5.09.54.265.jar` 的 `BlockGlass1.class` 字节码确认：
  - `meta=0` 为 `GlassPHResistant`（耐化学腐蚀玻璃）
  - `meta=6` 为 `Spinmatron_Chamber_Grate`（非玻璃格栅）
  - `meta=10` 才是 `ReinforcedGlass`（强化玻璃）
- **修复建议**：在测试室或验证大厅中将强化玻璃标注为 `meta=10`（同时保留 `meta=0` 作为耐化学玻璃、`meta=6` 作为负向对照）。已在 `tools/New-TranslucentValidationSuite.py` 中完整补齐。

---

## 经审查确认表现良好的设计（无缺陷）

- **纹理/材质/网格依赖释放顺序**：`RendererScene` + `RemixMeshStore` + `RemixMaterialStore` + `RemixTextureStore` 严格执行“实例 → 网格 → 材质 → 纹理”引用计数与延迟退役（16 mesh/帧上限、128 MiB 背压），有效防止了原生悬空句柄与显存泄漏。
- **`RemixFrameState` 单在途帧约束**：提交或呈现报错时立即进入 `FAILED` 态，避免重复提交或重复信号量等待。
- **`CeleritasTranslucentCapture` 整块完整性回退**：通过 `1 + (x | y << 4 | z << 8)` 索引 `BitSet`，避免索引 0 越界，并在单面无法识别时整块回退，防止产生开口折射体积。
- **`TerrainReloadBarrier` 与资源重载顺序**：图集重拼先结束在途帧、清理实体和地形资产，待 `loadRenderers()` 完成后再恢复捕获，消除了旧 UV 污染新图集的问题。
