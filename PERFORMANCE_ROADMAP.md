# GTNH + Angelica + RTX Remix 性能优化清单 (`PERFORMANCE_ROADMAP.md`)

基于 `codex/gtnh-rtx-remix` `e06c88c` 的每帧热路径审计整理，聚焦 **Angelica 与 RTX Remix 之间的重复绘制、冗余显存拷贝、离屏通道和主线程 CPU 开销**。

---

## 一、现状开销分布（为什么当前花销偏大）

在默认 `primaryScene=true` + Angelica OpenGL 路径下，一帧内存在三类叠加成本：

1. **几何重复绘制（最多 3 遍）**
   - **不透明/镂空地形（Pass 0）**：Angelica 虽关闭了颜色写入，但仍每帧执行 `BatchAssembler` + MultiDraw + 顶点变换 + 全输出分辨率镂空 alpha-test，并持续向 GL arenas 上传顶点/索引；RTX 在 Vulkan 侧追踪同一份几何。
   - **透明地形（Pass 1：水、玻璃、工业玻璃、原油）**：开启仅深度模式前，Angelica 跑 CPU 相机透明排序 + 全色 Alpha Blend（第 1 遍）；`GeometryDepthMask` 在离屏 FBO 再画一遍水/玻璃/清玻璃/回退块（第 2 遍）；RTX 追踪（第 3 遍）。
   - **实体、箱子与缓存 TESR**：Angelica `ModelPartBatcher` / `TesrBatchRenderer` 画一遍（第 1 遍）；`GeometryDepthMask#renderShapes` 逐部件再画一遍进深度 FBO（第 2 遍）；RTX 追踪（第 3 遍）。
2. **全分辨率帧缓冲拷贝与驱动状态查询**
   - `TerrainComposite` 最多执行 10–11 次全分辨率 `glCopyTextureSubImage2D`、每帧重复查询 FBO 附件格式/完整性，以及在 615 行合成着色器中最多保存/恢复 19 个纹理单元。
3. **GTNH 基地与画质特化开销**
   - 大基地内海量灯具/发光机器触发 `BlockLights` 每帧重排筛选；
   - 开启 LabPBR 材质包高度图时，默认 `DEFAULT_POM_DISPLACE_IN = 0.25f` 会给固体表面增加视差遮挡步进光线开销；
   - 16K 方块图集及多张 PBR 附着图（albedo/normal/roughness/height/emission/SSS）增加显存与采样压力。

---

## 二、分梯队优化路线

### 第一梯队：低风险、即刻收益（本分支已完成 1、2、3）

| 编号 | 优化项 | 状态 | 具体实现与省掉的开销 |
| --- | --- | --- | --- |
| **T1-1** | **削减 `TerrainComposite` 与 `RemixSession` 冗余拷贝及驱动查询** | **已实现**（本分支） | ① `RemixSession#drawAngelicaTranslucency` 在 `beginDeferredTranslucent` 前先检查透明可见段，当视野内无透明区块（地下/室内基地/下界）时直接跳过 `beforeWaterColor` + `beforeWaterDepth` 两次全屏拷贝，且避免绘制前后重复扫描 `translucentDraw`；<br>② 在 `PRIMARY_SCENE` 下默认启用 `angelicaTranslucentDepthOnly=true`（已在 `COMPATIBILITY.md` 通过 RTX 5070 Compact/Vanilla-like/工业玻璃/传送门回退实测，保留 `-Drtxremix.gtnh.angelicaTranslucentDepthOnly=false` 回退开关），同时省去 Pass 1 颜色着色与 `afterWaterColor` 全屏拷贝；<br>③ `TerrainComposite` 帧内缓存已验证的 FBO 深度格式与颜色附件规格（每帧 `discardTerrainPreview` 清空，仍校验当前绑定 FBO 与附件对象名），`compositeOpaque` 单次查询 `terrainPreviewDepth`；<br>④ `TerrainComposite#draw` 改为按实际绑定的纹理单元位掩码（`usedUnits`）保存/清空采样器/恢复，省去未用纹理单元的 GL 查询与绑定。 |
| **T1-2** | **`GeometryDepthMask` 全量视锥剔除、空通道跳过与降带宽** | **已实现**（本分支） | ① 为 `renderPhysicalTranslucency`（含来自全驻留世界的 `visibleClearGlass`）、`renderWater`、`renderTranslucentFallback`（含 `unresolved` 包围盒）和 `renderShapes` 全部开启与 `renderLeaves` 一致的 `BOUNDS_PADDING = 2` 视锥剔除；<br>② 在绑定/清空离屏 FBO 前先判断视锥内是否有可见段，若全部在视野外直接返回 `0`，跳过整轮离屏 FBO 绑定、清屏与状态保存（且当水/玻璃/清玻璃全在视锥外时连带跳过 `fallbackTranslucencyMask`）；<br>③ 移除每帧热路径上的 `glCheckNamedFramebufferStatus`（仅在首次创建/调整纹理附件时校验一次），并仅在切换附件时更新 `glNamedFramebufferDrawBuffer`；<br>④ 当视锥内无清玻璃（仅水/染色玻璃/原油）时，物理透明遮罩改用 64-bit **`GL_RG32F`**（8 字节/像素，显存与写带宽减半），仅在视锥内实际存在清玻璃时使用 128-bit `GL_RGBA32F`。 |
| **T1-3** | **对 RTX 已完整接管的箱子/刚体实体停止 Angelica 重复着色并精简 `machineMask` 绘制** | **已实现**（本分支） | ① 在 `PRIMARY_SCENE` + Angelica 主地形已就绪（`composite.hasDepthOnlyTerrainPreview`）时默认开启 `angelicaEntityDepthOnly=true`（保留 `-Drtxremix.gtnh.angelicaEntityDepthOnly=false` 回退开关），利用 Angelica 原生 `TesrMaterial.depthOnly()`（`DrawState` 关颜色写掩码）及 `GLSMBlend.glColorMask(false×4)` 跳过宿主像素着色：<br>&nbsp;&nbsp;- **箱子**：`VanillaModelMeshes#renderChest`（经 `TesrBatchRenderer#queue` 切换为 `depthOnly` 材质）与非缓存 `ModelChest#renderAll`（如 Iron Chests，经 `GLSMBlend` 仅深度包裹）均在确认 `ChestScene#capture` 完整采集且世界内 `TileEntity` 匹配后停写颜色；同时将 `retainedChests` 提升为默认 `true`（可用 `-Drtxremix.gtnh.retainedChests=false` 回退）；<br>&nbsp;&nbsp;- **缓存 TESR / 实体模板与模型部件**：在 `RemixEntitySubmitter#hasResidentDepthMesh` 确认该不透明部件的 RTX 网格、贴图与深度 VBO 已驻留（首帧热身保持正常宿主着色）且非半透明/无特殊 shader/非 `depthEqual`/`noDepthWrite` 时，将 `TesrBatchRenderer#queue`、`ModelPartBatcher#queueTemplate` 与 `ModelPartBatcher#partDraw` 切入仅深度层；<br>② **优化 `GeometryDepthMask#renderShapes`（第 2 遍深度遮罩）**：上传箱子/实体深度网格时预计算本地包围盒 `DepthBounds`，每帧以零堆分配裁剪空间测试 `boxInClipFrustum` 剔除视锥外箱子与实体，视锥内无可见部件时直接跳过整轮 `machineMask` FBO 绑定与清屏；按 `lid/knob/base` 槽位分组并缓存 `boundBuffer` 消除海量箱子的重复 `glVertexArrayVertexBuffer` 切换，并用复用 `float[16]` 取代逐部件 `MemoryStack` 矩阵上传。（完全移除 `machineMask` 仍留待 `T3-1` 深度重构。） |

---

### 第二梯队：中期大头（本分支已完成 1、2、3、4）

| 编号 | 优化项 | 状态 | 具体实现与省掉的开销 |
| --- | --- | --- | --- |
| **T2-1** | **跳过已完全接管透明层的 Celeritas CPU 透明排序与索引上传** | **已实现**（本分支） | 在 `CeleritasOffFrustumMixin` 挂钩 `RenderSectionManager#createSortTask`，配合 `ChunkManager#ownsTranslucentSection` 校验该区块透明层已 100% 由 RTX 水/玻璃接管且无宿主回退（`translucentFallback == null`）后直接返回 `null`（Celeritas 随即清空 pending sort，跳过工作线程 CPU 排序与 GL 索引重传）；水下/岩浆内、热身或含回退块时自动回落正常排序。默认开启，可用 `-Drtxremix.gtnh.skipTranslucentSort=false` 回退。 |
| **T2-2** | **缓存 `BlockLights` 基地光源筛选结果并消除热路径装箱** | **已实现**（本分支） | ① 当驻留光源未超出预算（`<= MAX_LIGHTS`）且无距离受限指示灯/灯面时，相机移动不再触发全量收集、排序与 `reconcile`（仅在场景原点切换或区块光源变化时刷新）；<br>② 超预算且无近距指示灯时将重选位移阈值放宽至 4 格（有近距指示灯仍保持 2 格），且筛选结果与上帧一致时直接跳过 `placements` 重建与 `active.reconcile`；<br>③ 用可复用原始类型开放寻址表 `CellCounts`（`long -> int`）替代每帧分配的 `HashMap<Cell, Integer>` 与 `new Cell(...)` 装箱，并移除 `selected.stream()`。 |
| **T2-3** | **跳过已完全覆盖不透明层的 Angelica GL 绘制（实验路径）** | **已实现（实验开关）** | 在 `RemixSession#drawAngelicaOpaqueTerrain` 增加实验开关 **`-Drtxremix.gtnh.experimentalSkipAngelicaOpaqueDraw=true`**（**默认关闭**）：当 `primaryTerrainCovered == true`（可见不透明区块 100% 已驻留 RTX 且非热身/重载/水下）时直接跳过 `AngelicaRenderSectionManager#renderLayer`，供实机 A/B 实测省掉 Pass 0 MultiDraw 与镂空 alpha-test 的帧时间收益。（注：关闭宿主地形深度会导致山体后的实体/水失去宿主遮挡，正式替代宿主地形深度仍需 `T3-1` 深度回填。） |
| **T2-4** | **主线程区块捕获减少中间拷贝与无效扫面** | **已实现**（本分支） | ① 为 `TerrainScene.RawSurface` 增加 `owned` 标记，来自 `CeleritasTranslucentCapture`、`Ae2ModelCapture` 与 `WaterOilContactFaces` 的新分配堆 `ByteBuffer` 在 `TerrainScene#copySurfaces` 中直接零拷贝移交底层 `byte[]`，省去主线程二次 `new byte[]` 与整块内存拷贝；<br>② `CeleritasTranslucentCapture#captureOpaque` 先直接扫描 `ExtendedBlockStorage` 检查该 16³ 区块是否包含玻璃/玻璃板/工业玻璃/GT 机器/草方块：对占绝大多数的无目标区块直接跳过整轮四顶点解码、法线叉乘、`GlassSprite` 构建与 `AngelicaCtmSprites` 查询；命中时也仅按需构建对应玻璃精灵并用 `storage.getBlockByExtId` 替代每面两次 `world.getBlock`。 |

---

### 第三梯队：长期架构收敛（对齐 NVIDIA 官方 1.21.1）

2026-12-10 已落实两项收尾。地形提交复用帧协调器当次验证的 FBO，跨宿主渲染边界继续重新验证。Angelica 箱子和实体的离屏遮罩在可见网格、变换和尺寸完全一致时跳过重绘，可用 `-Drtxremix.gtnh.reuseShapeDepthMasks=false` 做对照。`/rtxremix status` 记录复用次数。

T3-1 第一阶段已实现原生分辨率终帧深度回填，通过 `-Drtxremix.gtnh.seedRemixDepth=true` 单独启用。整帧 `TextureOverlay` 直出和移除宿主深度重绘仍依赖剩余的场景覆盖。 [源码映射](UPSTREAM_MAPPING.md#终帧-rtx-深度回填与宿主遮罩复用)

| 编号 | 优化项 | 上游参考 | 收益 |
| --- | --- | --- | --- |
| **T3-1** | **复用官方 `TextureOverlay` + `DepthSeeder` 替代 `TerrainComposite` 与 `GeometryDepthMask`** | NVIDIA `rtx-remix-minecraft` `d5f4a4b`: `WorldRendererMixin#rtxremix$skipVanillaTerrainLayer`、`TextureOverlay`、`RemixWeatherRenderer.DepthSeeder` | 当实体、TESR、第一人称手、方块选框与主要透明物全部迁入 RTX 后，帧末直接全屏贴 RTX 颜色并用 10 行着色器把 `RemixDepth` 点采样写入 `gl_FragDepth` 供延迟雨雪/叠层使用，彻底淘汰 615 行合成着色器、10 次全屏拷贝、3 个离屏深度 FBO 和 Angelica 地形深度重绘。 |

---

## 三、不改代码即可先跑的 2 分钟瓶颈定位对照

在实机测试本优化前后，建议用以下 3 组现成参数先区分瓶颈是在 **OpenGL 合成/重复画**、**主线程 CPU** 还是 **RTX 路径追踪本身**：

1. **透明层仅深度对照**：对比默认（已开启）与 `-Drtxremix.gtnh.angelicaTranslucentDepthOnly=false`。
2. **LabPBR POM 开销对照**（使用带高度图材质包时）：加 `-Drtxremix.gtnh.pomDisplaceIn=0`，立即判断是否为 POM 步进光线拉低了 GPU 帧率。
3. **基地实体 3 遍绘制对照**：在大基地固定机位对比默认、`-Drtxremix.gtnh.angelicaEntityDepthOnly=false` 与 `-Drtxremix.gtnh.captureEntities=false`，分别量化实体/箱子仅深度着色收益与 `GeometryDepthMask#renderShapes` 采集/遮罩占比。
4. **透明排序跳过对照**：在含大面积水/玻璃的基地或海边移动/转头，对比默认与 `-Drtxremix.gtnh.skipTranslucentSort=false`（`/rtxremix` 会显示 `translucent sorts skipped` 计数）。
5. **不透明地形绘制上限摸底（实验）**：在开阔地形或基地固定机位加 `-Drtxremix.gtnh.experimentalSkipAngelicaOpaqueDraw=true`，实测完全省掉 Angelica Pass 0 绘制的帧时间上限（仅用于基准摸底，正式游玩请保持默认关闭）。

> 固定对照条件（沿用 `BENCHMARKS.md`）：固定分辨率、DLSS 档位、渲染距离、机位/路线、关闭帧生成，分别记录静止、移动与基地三个场景的 p50/p95/p99 帧时间与显存占用。
