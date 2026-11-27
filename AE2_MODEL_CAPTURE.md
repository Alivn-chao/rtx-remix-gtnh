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
