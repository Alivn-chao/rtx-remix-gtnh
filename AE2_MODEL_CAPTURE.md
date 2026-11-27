# GTNH 2.9.0 AE2 模型采集专项审计报告 (`AE2_MODEL_CAPTURE.md`)

- **基准 Commit**：`fdb0716` (`codex/renderer-next`)
- **独立分支 / Worktree**：`gemini/ae2-capture-audit` (`G:\work\rtx-remix-gtnh-ae2-capture`)
- **核验对象（首批）**：GTNH 2.9.0 `appliedenergistics2-rv3-beta-1095-GTNH.jar` + `angelica-2.2.43.jar`
  1. **ME 智能线缆**：`appliedenergistics2:tile.BlockCableBus` + `appeng.parts.networking.PartCableSmart`
  2. **ME 接口（完整方块 + 面板部件）**：`appliedenergistics2:tile.BlockInterface`（`TileInterface`）与 `appeng.parts.misc.PartInterface`（挂载于 `BlockCableBus`）
- **原版绘制与实机验收约定**：完整保留原版/宿主渲染路径；全部游戏内光追视觉效果标记为**待 RTX 5070 实机验证**。

---

## 1. Forge 与 Angelica 实际渲染入口全链路追踪（字节码实证）

| 部件 | 方块注册名 / TileEntity | RenderType & Pass | 经由组件（`RenderBlocks` / `Tessellator` / `TESR` / 缓存模板 / 自定义 GL） | Forge 实际入口 | Angelica (Celeritas 2.5.14) 实际入口 |
| --- | --- | --- | --- | --- | --- |
| **完整方块 ME 接口** | `appliedenergistics2:tile.BlockInterface` / `TileInterface` | `WorldRender.renderID` (ISBRH)；`Pass 0` (`isOpaque=true`, `isFullSize=true`) | **`RenderBlocks` + `Tessellator`**（`RenderBlockInterface.renderInWorld` -> `preRenderInWorld` 设 `uvRotate*` -> `renderStandardBlock` 或堵料染色 `renderStandardBlockWithColorMultiplier`）。**无 TESR**（`RenderBlockInterface.<init>` 调 `super(false, 20.0)`）；**无缓存模板**；世界绘制**无原始 `GL11`**。每面仅 1 层四边形。 | `WorldRenderer.updateRenderer (pass=0)` -> `RenderBlocks.renderBlockByRenderType` -> `WorldRender.renderWorldBlock` -> `RenderBlockInterface.renderInWorld` -> `Tessellator.instance` | `WorldRender` 标注 `@ThreadSafeISBRH(perThread=true)` -> `AngelicaChunkBuilderMeshingTask` 工作线程 `IsbrhDispatch.renderWorldBlock` -> `TessellatorManager.get()` -> **`solid` pass** (`Layer.SOLID`) |
| **ME 智能线缆** (`PartCableSmart`) | `appliedenergistics2:tile.BlockCableBus` / `TileCableBus`（无动态部件时） | `WorldRender.renderID` (ISBRH)；`AEFeature.AlphaPass=true` 时 `canRenderInPass(0)==true` **且** `canRenderInPass(1)==true`，但 `PartCableSmart` **仅在 Pass 0 输出顶点**（Pass 1 输出 0 顶点） | **`RenderBlocksWorkaround` (`extends RenderBlocks`) + `Tessellator`**（`RendererCableBus.renderInWorld` -> `CableBusContainer.renderStatic` -> `CableRenderHelper.renderStatic` -> `PartCableSmart.renderStatic`）。**无 TESR**（`requireDynamicRender()==false`）；`ISimplifiedBundle` 实为 **`RenderBlocksWorkaround$LightingCache`（仅缓存光照/AO，并非缓存网格/显示列表模板）**，每次区块重建均实时写 `Tessellator`；世界绘制**无原始 `GL11`**（`GL11` 仅在 `BusRenderer.renderItem` 物品栏）。**每条连接臂的暴露面同平面叠绘 3 层四边形**（底色线缆 + 暗频道条 `blackVariant` + 亮频道条 `whiteVariant`，后两层设全亮 `0x00F000F0`）。 | `WorldRenderer.updateRenderer (pass=0 & pass=1)` -> `WorldRender.renderWorldBlock` -> `RendererCableBus.renderInWorld` -> `PartCableSmart.renderStatic` -> `Tessellator.instance` | `IsbrhDispatch.renderWorldBlock` 工作线程（`BusRenderer.renderer` / `BusRenderHelper.instances` / `AEBasePart.renderCache` 均为 `ThreadLocal`）-> **`cutout_mipped` pass** (`Layer.CUTOUT`)；Pass 1 `translucent` 输出 0 顶点 |
| **面板 ME 接口** (`PartInterface`) | `appliedenergistics2:tile.BlockCableBus` / `TileCableBus` | 同 `BlockCableBus`；`PartInterface` **仅在 Pass 0 输出顶点** | **`RenderBlocksWorkaround` + `Tessellator`**（`PartInterface.renderStatic` 输出 3 个子盒 `[2..14,2..14,14..16]`、`[5..11,5..11,12..13]`、`[5..11,5..11,13..14]`，再调 `PartBasicState.renderLights` 在第 3 盒的 4 个侧面同平面叠绘状态灯 `PartMonitorSidesStatusLights`）。**无 TESR**（`requireDynamicRender()==false`）；`ISimplifiedBundle` 同为光照缓存；世界绘制**无原始 `GL11`**。 | 同 `BlockCableBus` (`pass=0` 发射全部四边形) | 同 `BlockCableBus` -> **`cutout_mipped` pass** (`Layer.CUTOUT`) |
| **混合动态部件 / 伪装板 / 未知部件的 `BlockCableBus`** | `TileCableBus` 或自动升级的 `TileCableBusTESR` | 静态部分 Pass 0（含部分 AlphaPass 部件在 Pass 1）；动态部分由 `TESRWrapper(RendererCableBus)` 绘制 | `CableBusContainer.isRequiresDynamicRender()==true` 时 `TileCableBus.updateTileSetting()` 将 TE 替换为 `TileCableBusTESR`，绑定 `TESRWrapper` -> `RendererCableBus.renderTile` -> `CableRenderHelper.renderDynamic` -> `IPart.renderDynamic`（走 `TileEntityRendererDispatcherMixin` / `WorldEntityCapture` 或 `AngelicaTemplateCapture`）。伪装板（`IFacadeContainer`）经 `RenderBlocksWorkaround`（`isFacade=true`）可嵌入任意模组/Pass-1 方块。 | Pass 0/1 ISBRH + `TileEntityRendererDispatcher` (TESR) | `cutout_mipped` / `translucent` + Angelica TESR 管线 -> **首批整块回退宿主 (`HOST_CUTOUT` / `HOST_FALLBACK`)** |

> **关键核实**：
> 1. 本机 GTNH 2.9.0 配置 `config/AppliedEnergistics2/AppliedEnergistics2.cfg:297` 已实测确认 **`B:AlphaPass=true`**。
> 2. AE2 的 `ISimplifiedBundle` (`BusRenderHelper.useSimplifiedRendering`) **不是** Angelica `TemplateBuffer` 或显示列表缓存模板，仅缓存每方块 AO/亮度（`RenderBlocksWorkaround$LightingCache`），不会绕过 `Tessellator` 顶点输出。

---

## 2. 当前 `fdb0716` 采集管线缺口清单

### `[AE2-GAP-01]` Forge Pass 0：`WorldRendererMixin` 将 AE2 自定义 `WorldRender.renderID` 判为不支持，导致整个 16×16×16 区块退出 `primaryTerrain`
- **位置**：`src/main/java/com/nvidia/rtxremix/gtnh/mixin/WorldRendererMixin.java` L100-L102, L131-L133, L153-L156
- **现象**：`remixGtnh$layer`（L154）虽已将 `appliedenergistics2:tile.*`（含 `BlockInterface` 与 `BlockCableBus`）路由到 `TerrainScene.Layer.MACHINE` 并正常捕获其 `Tessellator` 顶点，但 L102 `if (!remixGtnh$standardDraw(type)) remixGtnh$opaqueSupported = false;` 因 `WorldRender.renderID` 不在 `-1..41` 范围内，**一票否决整个区块的 `opaqueSupported`**。
- **接入入口**：在 L102 之前调用 `Ae2ModelCapture.inspectBlock(block, renderer.blockAccess.getTileEntity(x, y, z))`；当返回 `isNativeCapturable() || EMPTY_BUS` 时放行不拉低 `opaqueSupported`；当 `BlockCableBus` 返回 `HOST_FALLBACK`（含不支持部件/伪装板/TESR）时保留 `opaqueSupported = false` 或路由至 `HOST_CUTOUT` 交由宿主绘制。

### `[AE2-GAP-02]` Forge Pass 1：`AEFeature.AlphaPass=true` 使 `BlockCableBus` 触发 Pass 1 空绘制并毒化整区块透明采集
- **位置**：`src/main/java/com/nvidia/rtxremix/gtnh/mixin/WorldRendererMixin.java` L85-L89
- **现象**：因 GTNH 2.9.0 默认 `B:AlphaPass=true`，`BlockCableBus.canRenderInPass(1)` 返回 `true`。即使总线上只有 `PartCableSmart` / `PartInterface`（Pass 1 实际写入 **0 顶点**），L87 `!remixGtnh$standardDraw(block.getRenderType())` 仍会将 `remixGtnh$translucentSupported = false`，连带关闭该区块内所有水、染色玻璃、清玻璃与冰的延迟透明合成！
- **接入入口**：在 L87 检查 `disposition.isPass1NoOp()`（仅 `NATIVE_CABLE_BUS_PASS0` 与 `EMPTY_BUS` 返回 `true`）且本次 `draw.call` 实际 `end == start`（0 顶点）时，不置位 `remixGtnh$translucentSupported = false`。

### `[AE2-GAP-03]` Angelica / Celeritas Pass 0：`BlockCableBus` 落在 `Layer.CUTOUT`，未经过 `TerrainFaceLayers.separate`，导致智能线缆与面板接口共面 Z-fighting
- **位置**：`src/main/java/com/nvidia/rtxremix/gtnh/mixin/RenderRegionManagerMixin.java` L60；`src/main/java/com/nvidia/rtxremix/gtnh/terrain/TerrainScene.java` L390-L392
- **现象**：Angelica 下 `BlockCableBus` 输出到 `cutout_mipped`（`Layer.CUTOUT`），而 `TerrainScene.prepareSurface` 仅对 `Layer.MACHINE || Layer.GRASS_BLOCK` 调用 `TerrainFaceLayers.separate(vertices, count)`。因此 `PartCableSmart` 的 3 层共面频道条（底图 + 暗条 + 亮条）与 `PartInterface` 的状态灯在路径追踪器中精确共面并发生 Z-fighting。
- **接入入口**：在 `RenderRegionManagerMixin` / `RemixClient.capture`（主线程可读区块快照处，与 `CeleritasTranslucentCapture.captureClearGlass` 并列）对 `Layer.CUTOUT` 调 `Ae2ModelCapture.splitPass0Surface(cutout, dispositionAt)`：
  - 将已核验的 `NATIVE_CABLE_BUS_PASS0`（及如需灯源提取的 `BlockInterface`）切分到 `Layer.MACHINE`，直接复用 `TerrainScene` 现有的 `TerrainFaceLayers.separate`（实测按 `1/2048` 步长把 3 层频道条与状态灯无损分离，重复共面数从 `>0` 降为 `0`）；
  - 将 `HOST_FALLBACK` 或同面超过 `MAX_KNOWN_COPLANAR_LAYERS`（`3` 层）的未知叠层总线整块切入 `Layer.HOST_CUTOUT`，保留宿主绘制。

### `[AE2-GAP-04]` 未知部件、伪装板、动态 TESR 与未知叠层缺乏方块级过滤
- **位置**：`WorldRendererMixin.java` L154（无差别匹配全部 `appliedenergistics2:tile.*`）与 `RenderRegionManagerMixin.java`（无总线部件级检查）
- **现状与最小实现**：已由 `Ae2ModelCapture` 提供纯数据 `BusSnapshot` + 无编译期强依赖的反射桥 `inspectBlock(block, tile)` + 同面层数上限（完整接口 `<=1` 层、智能线缆总线 `<=3` 层）整块原子回退。

### `[AE2-GAP-05]` 顶点反照率阴影烘焙与全亮 LED 自发光映射（次优先级，留待实机观察）
- `WorldRendererMixin.remixGtnh$usesStandardAlbedo`（L138）限定 `minecraft:`，Forge 下 `BlockInterface` / `BlockCableBus` 仍带方向阴影与 AO；`PartCableSmart` 与 `PartInterface` 的全亮（`0x00F000F0`）频道/状态灯在 RTX 中需依赖 `AtlasMaterials` / LabPBR `_s` 映射发光贴图，当前留待 RTX 5070 实机对比观感后决定是否扩展 `AtlasMaterials.isMachineIndicator`。

---

## 3. 动态连接变化、部件移除与未知叠层回退生命周期

1. **线缆连接拓扑 / 频道数变化**：`PartCableSmart.channelUpdated` / `powerRender` 与 `CableBusContainer.updateConnections` 调用 `TileCableBus.markForUpdate()` -> 触发 Forge `WorldRenderer.needsUpdate` / Angelica 区块重建 -> `ChunkManager.capture` 以新 `buildVersion` 替换整节网格并退役旧网格。
2. **部件移除与整块清空**：`CableBusContainer.removePart` 调用 `updateDynamicRender()`、`updateConnections()`、`markForUpdate()`；若所有部件被移除，总线变为 `EMPTY_BUS` / `Blocks.air`，Forge 由 `skipRenderPass[0] && skipRenderPass[1]` 触发 `section.isInvalid()`，Angelica 由空 `buffers` 替换网格，均通过 `ChunkManager` 干净退役旧几何（已由 `Ae2ModelCaptureTest.partRemovalAndEmptyBusRetireStaleMeshesCleanlyThroughChunkManager` 离线验证）。
3. **动态 TESR 部件移除降级**：`TileCableBusTESR.updateTileSetting()` 检测到 `isRequiresDynamicRender() == false` 后，在同一 `(x, y, z)` 用新 `TileCableBus` 替换 `TileCableBusTESR`；`WorldEntityCapture.isPresent` 检查 `world.getTileEntity(...) == tile` 立即返回 `false` 退役旧 TESR 实例，且总线重新通过 `Ae2ModelCapture.inspectBlock` 恢复为 `NATIVE_CABLE_BUS_PASS0`。

---

## 4. Round 2 关键加固：部分重叠叠层检测 & Angelica 网格与总线状态版本绑定

### 4.1 同平面部分重叠叠层修复（`PlaneKey` + `FaceRect` 2D 内重叠检测）
- **原缺陷**：Round 1 按精确 6 元组 `(owner, direction, plane, minA, minB, maxA, maxB)` 计数，当智能线缆已有 3 层同尺寸频道面（如 `[11..16]×[5..11]`）并叠加第 4 层**更小**或**跨缝**的共面叠层（如 `[12..15]×[6..10]` 或 `[10..13]×[6..10]`）时，因外接矩形不同导致计数为 `1 <= 3`，漏进 `Layer.MACHINE`；且 `TerrainFaceLayers.separate` 同样按精确边界分组，无法对不同尺寸的重叠面做偏移分离。
- **修复规则（`Ae2ModelCapture.recordPlaneFace`）**：
  - 改为按 `(owner, direction, plane)` 分组并记录 2D 量化矩形 `FaceRect(minA, minB, maxA, maxB)`（精度 `1/4096`）。
  - 同平面上：
    1. **精确同边界**：累计层数，超过 `maxLayers`（线缆总线 `3`、完整接口 `1`）整块回退 `HOST_CUTOUT`；
    2. **不同边界但 2D 内部严格重叠**（`minA < other.maxA && other.minA < maxA && minB < other.maxB && other.minB < maxB`）：立即整块回退 `HOST_CUTOUT`（无论总层数是否 `<=3`，防止 `TerrainFaceLayers.separate` 无法分离）；
    3. **同平面但 2D 内部不相交**（仅共边相接如中心盒 `[5..11]` 与左右臂 `[0..5]` / `[11..16]`，或存在间隙的同平面子面）：正常放行至 `Layer.MACHINE`。

### 4.2 Angelica 网格与 AE2 总线状态版本核对（“旧网格含伪装板，上传前已拆掉”竞态）
- **字节码核实（`angelica-2.2.43.jar`）**：
  - `ClonedChunkSection.tileEntities`（`Short2ObjectOpenHashMap<TileEntity>`）仅浅拷贝 **`TileEntity` 对象引用**，不深拷贝 `CableBusContainer`；玩家拆除伪装板时，`FacadeContainer.removeFacade` 在主线程**原地修改**同一 `TileCableBus` 内的 `facades[side] = null`。
  - `RenderRegionManager.uploadMeshes` 仅接收 `ChunkBuildOutput(render, info, meshes, buildTime)`，**当前接口无法从 `ChunkBuildOutput` 获取构建 `T0` 时的总线部件状态**。若在 `uploadMeshes`（`T2`）读实时 `world.getTileEntity`，会把 `T0` 构建出的**含伪装板旧网格**误判为 `NATIVE_CABLE_BUS_PASS0` 并漏入 `Layer.MACHINE`（未遮盖侧面的伪装板仅 1 层四边形，不会触发叠层上限！）。
- **可挂钩的精确入口（统一覆盖工作线程构建 + 延迟主线程构建）**：
  1. **状态载体（`ChunkBuildOutput`）**：给 `org.embeddedt.embeddium.impl.render.chunk.compile.ChunkBuildOutput` 增加 Mixin 接口携带不可变 `Ae2ModelCapture.SectionSnapshot`（含 `buildTime` 与稀疏 `(localX, localY, localZ) -> CaptureDisposition` 映射）。
  2. **构建期采样与撕裂保护（`AngelicaChunkBuilderMeshingTask.drawBlock`）**：反汇编确认 `execute()`（经 `renderBlock`）与 `captureDeferred()` **共同汇聚到 `drawBlock(Block, int x, int y, int z, int pass, Tessellator, RenderBlocks)`**。在 `pass == 0` 绘制 `BlockInterface` / `BlockCableBus` **前后各调一次** `Ae2ModelCapture.inspectBlock(block, blockAccess.getTileEntity(x, y, z))`，写入 `SectionSnapshotBuilder.recordBlock(lx, ly, lz, before, after)`；若绘制瞬间主线程并发修改导致 `before != after`，SeqLock 式双检自动保守降级为 `HOST_FALLBACK`。
  3. **版本绑定（`AngelicaChunkBuilderMeshingTask.finalizeSection`）**：反汇编确认 `execute()`（offset `1560`）与 `finishDeferred()`（offset `356`）**共同汇聚到 `finalizeSection(...)`** 构造 `new ChunkBuildOutput(this.render, data, meshes, this.buildTime)`；在 `finalizeSection` `@At("RETURN")` 将 `builder.build(this.buildTime)` 挂到返回的 `ChunkBuildOutput` 上。
  4. **上传期消费与保守回退条件（`RenderRegionManagerMixin.remixGtnh$captureMeshes`）**：调用 `Ae2ModelCapture.splitPass0SurfaceVersioned(cutout, build.buildTime, snapshot, liveFallback)`：
     - 仅当 `snapshot != null && snapshot.buildTime() == build.buildTime` 时，采用该构建版本绑定的 `snapshot::at`（`T0` 含伪装板旧网格稳定落入 `HOST_CUTOUT`，待 `T1` 重建无伪装板网格到达后自动升回 `MACHINE`）；
     - 若快照缺失或 `snapshot.buildTime() != build.buildTime`，**绝不信任实时世界将任何 `BlockCableBus` 提升为 `NATIVE_CABLE_BUS_PASS0`**，一律保守回退 `HOST_CUTOUT`（仅无部件/无伪装板的完整方块 `BlockInterface` 可继续进 `MACHINE`）。
- **反射桥多线程加固**：`Ae2ModelCapture.ReflectionBridge` 由单类缓存升级为无锁线程安全的 `ClassValue<ReflectionBridge>`，同时兼容并发 Angelica 工作线程与 `TileCableBus` / `TileCableBusTESR` 多子类并存。

## 5. renderer-next 接入

- 实验开关为 `-Drtxremix.gtnh.captureAe2=true`。Forge 按每次方块绘制的 Tessellator 顶点范围验证覆盖，保留堵料染色。总线通过验证后进入 `MACHINE`，完整方块接口进入 `SOLID`。Pass 1 只有状态稳定、绘制返回未绘制且未写入顶点才解除区块透明覆盖否决。
- Angelica 2.2.43 的工作线程构建使用现有延迟绘制机制把 `BlockCableBus` 交回主线程，避免在工作线程读取共享的方块实体状态。`drawBlock` 采集的状态附到同一个 `ChunkBuildOutput`，上传只使用与网格 `buildTime` 一致的快照。完整方块 ME 接口沿用 `SOLID` 地形入口。
- 上传缺少可靠快照时，该构建的镂空缓冲保留宿主绘制。对仍在工作线程绘制的总线，仅记录宿主回退。任何未认可的叠层使对应总线退出原生采集。保留原版动态绘制，验证重建和原生叠层表现需要 RTX 5070。

---

## 6. Round 3：`codex/renderer-next` (`42f389b`) 交叉审查（Angelica 2.2.43 生命周期 & Forge Pass 1 实证）

本节基于对 `codex/renderer-next` 提交 `42f389b`（`Wire verified AE2 chunk capture into Forge and Angelica`）、`angelica-2.2.43.jar`、`+unimixins-all-1.7.10-0.3.1.jar`、`appliedenergistics2-rv3-beta-1095-GTNH.jar` 以及反编译 Forge 1.7.10 `WorldRenderer.java` / `Tessellator.java` 的字节码逐项核验。

### 6.1 Angelica 2.2.43 主线程延迟绘制、构建取消与区块卸载链路核验

- **主线程延迟绘制链路（验证通过）**：
  - `CeleritasAe2ThreadingMixin`（`ThreadedAngelicaChunkBuilderMeshingTask.canRenderOffThread`）对 `BlockCableBus` 返回 `false`，经 `AngelicaChunkBuilderMeshingTask.prescanDeferred` 写入 `deferredMask`，工作线程 `execute()` 将其收集为 `DeferredBlock` 列表并随 `DeferredSectionMesh(task, token, buffers, slice, blocks, ...)` 提交至 `DeferredMeshScheduler`。
  - 主线程 `DeferredMeshScheduler.run()` 校验 `destroyed || mesh.isObsolete()` 后调 `task.captureDeferred(mesh)` -> `drawBlock()`（`TessellatorManager.isOnMainThread() == true`），随后提交 `DeferredFinishTask` 回工作线程执行 `finishDeferred()` -> `finalizeSection()`，由 `CeleritasAe2MeshingMixin` 在 `finalizeSection` `@At("RETURN")` 挂载 `SectionSnapshot(buildTime)`。
  - **跨线程可见性**：`submit()`（`ConcurrentLinkedQueue`/`PriorityBlockingQueue`）-> 主线程 `captureDeferred()` -> `ChunkBuilder.scheduleTask()` -> `DeferredFinishTask.execute()` -> `results` 队列 -> 主线程 `uploadMeshes()` 构成完整 happens-before 链，`remixGtnh$ae2` 与 `remixGtnh$observedBlockDraw` 无 JMM 不可见风险；且 `AngelicaChunkBuilderMeshingTask` 所有常规地形方块均经 `drawBlock`，`remixGtnh$observedBlockDraw` 不会误漏。
- **构建取消与区块卸载链路（验证通过）**：
  - 工作线程 `execute()` 每 Y 层检查 `CancellationToken.isCancelled()` 并释放 pooled `ChunkBuildBuffers`。
  - 主线程 `DeferredMeshScheduler.run()` 与工作线程 `DeferredFinishTask.execute()` 均调用 `DeferredSectionMesh.isObsolete()`（`token.isCancelled() || task.render.isDisposed() || task.render.getLastBuiltFrame() > task.buildTime`），命中即调 `release(mesh)` 回收 `buffers`/`slice`/`capture`。
  - 区块卸载经 `RenderSectionManager.onSectionRemoved` -> `RenderSection.delete()`（置位 `isDisposed()`），渲染器销毁经 `DeferredMeshScheduler.markDestroyed()` + `releaseOrphans()`；上传前 `RenderSectionManager.filterChunkBuildResults` 过滤 `isDisposed()` 与 `lastBuiltFrame > buildTime` 并按最高 `buildTime` 去重；`RenderRegionManagerMixin` 再次校验 `!build.render.isDisposed()`，进入 `TerrainScene.accept` -> `ChunkManager`（`TerrainSectionStore` 拒绝旧 `buildTime` 并经 `pruneDisposed()` 退役已卸载区块资源）。

### 6.2 `42f389b` 发现的具体问题与风险（按文件、触发条件与复现步骤）

| 编号 | 级别 | 文件与行号（`42f389b`） | 触发条件 | 影响与建议修复（交由 Codex 在主分支处理） |
| --- | --- | --- | --- | --- |
| **`[42f389b-AN-01]`** | **高** | `CeleritasAe2MeshingMixin.java:39-47`<br>`Ae2ModelCapture.java:177-181, 237-271` | `createRebuildTask` 在主线程将 `TileCableBus` 浅拷贝进 `ClonedChunkSection.tileEntities`（供 `WorldSlice.func_147438_o` 读取）。若在 `captureDeferred()` 执行前玩家往该线缆装入动态 TESR 部件（如 `PartMonitor`），AE2 会新建 `TileCableBusTESR`，调用 `newTile.copyFrom(oldTile)` **将 `oldTile` 的 `CableBusContainer` 替换为空容器**，并用 `world.setTileEntity` 置位 `oldTile.invalidate()`；或玩家拆掉线缆使 `oldTile.isInvalid()==true`。此时 `captureDeferred()` 经 `mesh.slice` 仍读到已失效的 `oldTile`。 | `snapshotFromTile` 未检查 `tile.isInvalid()`，`captureDeferred` 中 `before == after == EMPTY_BUS`（不触发 `HOST_FALLBACK`），导致 `T0` 旧快照漏报为 `EMPTY_BUS` 且未覆盖实际 `TileCableBusTESR`。建议：① `Ae2ModelCapture.snapshotFromTile` 开头增加 `if (tile == null || tile.isInvalid()) return null;`；② `CeleritasAe2MeshingMixin` 在主线程核对 `Minecraft.getMinecraft().theWorld.getTileEntity(x, y, z) == sliceTile`，不一致即判 `HOST_FALLBACK`。 |
| **`[42f389b-AN-02]`** | **高** | `RemixAngelicaLoader.java:5, 20`<br>`Ae2ModelCapture.java:32, 171` | UniMixins `LateMixinOrchestrationMixin.beforeConstructing` 在 `LoaderState.CONSTRUCTING`、**早于 `selectConfigs`/`prepareConfigs`** 调用 `ILateMixinLoader.getMixins(Set<String> loadedMods)`。L20 调用 `Ae2ModelCapture.enabled()`：① 绕开入参 `loadedMods` 而去调 `Loader.isModLoaded("appliedenergistics2")`（同方法 L17 使用的是 `loadedMods.contains("angelica")`）；② 在晚期 Mixin 配置尚未注册前提前触发 `Ae2ModelCapture` 类加载（引用 `Block`/`TileEntity`/`IBlockAccess`/`TerrainScene`）。 | 存在晚期 Mixin 加载期提前类加载或与 `loadedMods` 语义不一致风险。建议在 `RemixAngelicaLoader.getMixins` 直接判断 `Boolean.getBoolean("rtxremix.gtnh.captureAe2") && loadedMods.contains("appliedenergistics2")`，并移除 `Ae2ModelCapture` import。 |
| **`[42f389b-FG-01]`** | **高** | `WorldRendererMixin.java:148-152` | Forge Pass 0（`angelicaLoaded == false`）下，一个 `BlockCableBus`（如被 6 个不透明方块完全包裹的 `PartCableSmart` 或 `PartInterface`）所有面均被剔除，向 `Tessellator` 写入 0 顶点（`end == start`）。字节码实证：`appeng.client.render.BusRenderHelper.renderThis()` 在调用 `RenderBlocks.renderStandardBlock` 剔除面**之前**就无条件执行 `itemsRendered++`，而 `RendererCableBus.renderInWorld` 返回 `itemsRendered > 0`（即 **`drew == true`**）。 | `WorldRendererMixin.java:148` 条件为 `if (stable && !drew && end == start && ...)`，`drew == true` 会跳过早退并跌入 `coversForgeBlock(..., start, start, ...)`（因 `end <= start` 返回 `false`），**误将整个 16×16×16 区块的 `remixGtnh$opaqueSupported` 置为 `false`**！建议 Pass 0 L148 移除 `!drew`（改为 `if (stable && end == start && (before.isNativeCapturable() || before == CaptureDisposition.EMPTY_BUS)) return drew;`）；Pass 1 L142 保持 `!drew && end == start` 不变。 |
| **`[42f389b-AN-03]`** | **中** | `CeleritasAe2MeshingMixin.java:43-46` | `renderer.hasOverrideBlockTexture()` 仅在 `before` 处校验，未对称校验 `after`（虽当前 `captureDeferred` 新建 `RenderBlocks` 无 override，但保持与 `WorldRendererMixin` L135/139 一致的 `stable` 判定更稳健）。另确认：`BlockInterface` 为 `isOpaque=true` 进 Angelica `SOLID` 且因 `renderType > 41` 已自动主线程延迟，默认路径不受 L38 `isCableBus` 过滤影响。 | 建议 L45-46 对称检查 `renderer.hasOverrideBlockTexture()` 或在 `textureOverride` 时同时将 `after` 置为 `HOST_FALLBACK`。 |
| **`[42f389b-FG-02]`** | **低（确认通过 + 关注项）** | `WorldRendererMixin.java:140-146, 204-216, 245-279`<br>`WorldRenderer.java:197-231, 266-267` | Forge 真实入口核验：`WorldRenderer.preRenderBlocks` 调用 `Tessellator.instance.setTranslation(-posX, -posY, -posZ)`，确保 `coversForgeBlock` 收到的是 `[0, 16)` 局部坐标；`AlphaPass=true` 下 `BlockCableBus.canRenderInPass(1)` 置 `BusRenderHelper.setPass(1)`，纯 `PartCableSmart`/`PartInterface` 不调 `renderForPass(1)`，`renderThis()` 返回 `false`，`itemsRendered == 0`，因此 `drew == false` 且 `end == start`——**同区块的智能线缆 + 水/冰完整保留 `translucentSupported = true` 与透明捕获**；而当线缆实际写入未知 Pass-1 顶点（如 `PartCableGlass`、染色玻璃伪装板或异常部件写入 `end > start`）时，L142 正确将 `translucentSupported` 置 `false` 回退宿主。 | 关注项：当同区块同时存在水/冰与未知 Pass-1 线缆时，`remixGtnh$addTranslucent(raw, size, false)` 仍把水/冰加入 `remixGtnh$surfaces` 同时设 `capturedTranslucent = false`（与现有 Forge 未知透明块行为一致），建议 RTX 5070 实机复查该混排场景无重绘叠影。 |

### 6.3 主分支修复

- `AN-01` 和 `AN-03`。Angelica 在总线绘制前后检查纹理覆写，并验证构建切片与当前世界持有同一个有效的方块实体。实体失效、被替换或被拆掉时保留宿主路径。存在宿主回退记录的快照会标记区块覆盖不完整，即使该次总线绘制没有写入任何顶点。
- `AN-02`。晚期 Mixin 注册只读启动属性和加载器传入的模组集合。运行期的采集仍检查实验开关和 AE2 是否加载。
- `FG-01`。Forge Pass 0 的已知零顶点绘制保留区块覆盖，沿用 AE2 的原始返回值。Pass 1 仍要求已知的空绘制返回未绘制且没有顶点变化。离线用例和实际采集分支共用同一个判断。
