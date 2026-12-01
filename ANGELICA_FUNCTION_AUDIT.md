# Angelica 与 RTX Remix 的职责和性能审计

2026-12-01。审计覆盖 GTNH 2.9.0 的 Angelica OpenGL 路径，适用于 Compact 和 Vanilla-like 网格格式。结论来自源码和发行 JAR 核对。GPU 节省、显存降幅及画面覆盖留待 RTX 5070 测量。

## 版本与证据

| 对象 | 版本与核对范围 |
| --- | --- |
| GTNH RTX Remix | [`renderer-next` 55bbd4e](https://github.com/Alivn-chao/rtx-remix-gtnh/tree/55bbd4e3e64ce14f21fbce40a4e414da7b45da7e)。另读 Gemini 的 [Angelica 绘制所有权审计](https://github.com/Alivn-chao/rtx-remix-gtnh/blob/fe4944aa031c77941cc820947c2d13dd22e7376b/ANGELICA_RENDER_OWNERSHIP.md) 定位历史问题，以当前基线复核。 |
| Angelica | [2.2.43 / `2b46b4f`](https://github.com/GTNewHorizons/Angelica/tree/2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6)。`gradle/libs.versions.toml` 和 `dependencies.gradle.kts` 锁定并内嵌 `celeritas-common:2.5.14-GTNH`。GTNH 2.9.0 安装的 JAR 经 `javap` 核对区块构建/验收入口，以及 `MeshUploader` 的顶点与索引上传、`VisibleChunkCollector.visit` 的可见性分支。 |
| Celeritas | [GTNH `6b4f28a`](https://github.com/GTNewHorizons/Celeritas/tree/6b4f28a7b71a2048cd59c609b32b0131470d9329)，该提交将 `common/build.gradle` 的版本设为 `2.5.14-GTNH`。 |
| NVIDIA RTX Remix for Minecraft | [本次拉取的 `main` / `d5f4a4b`](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/tree/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8)。当前 GTNH 继续使用 [`v0.1.1` / `7d2ba9f`](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/tree/7d2ba9f18415a6b518b9824a3b8faa79da0d96ac) 的 Java facade、发行 JNI、`a00da12a` Runtime 与 C API `0.16.1`。本报告未假定新版 JNI 或 Celeritas GL 缓冲可以被 Runtime 直接共享。 |

## 职责与当前复用

| 职责 | 现有实现及 RTX 复用 | 后续边界 |
| --- | --- | --- |
| 区块读取、失效与 CPU 构建 | `WorldSlice`、`AngelicaRenderSectionManager#createRebuildTask`、`AngelicaChunkBuilderMeshingTask#execute,drawBlock,finalizeSection` 提供邻区快照、线程安全分类、模组 ISBRH/`RenderBlocks`/Tessellator 求值、流体、可见性数据、方块实体名单、图集 UV 和分层颜色。`DeferredMeshScheduler` 将不安全的 ISBRH 交回主线程求值，再把完成工作交回 worker，并处理取消与回收。RTX 间接复用同一份区块构建产物，AE2 还复用 `drawBlock` 前后状态与提交世代。 | 保留建造器、客户端区块事件、优先队列、失效、CTM/自然纹理和模组适配。图集动画的时间及事件继续由宿主管理。RTX 接收实际使用的纹理、渲染语义与顶点，不引入第二套模组世界求值。 |
| 区块验收与回收 | Celeritas `RenderSectionManager#processChunkBuildResults,filterChunkBuildResults` 筛选已卸载和落后任务，更新 section 信息、任务世代和透明排序状态。`ChunkBuildOutput#delete` 释放原生 CPU 缓冲。GTNH `RenderRegionManagerMixin` 借用已筛选的构建结果，在上传前同步取得 CPU 数据，在 `RETURN` 标记宿主网格世代，`TerrainSectionStore` 按 owner/版本退役 RTX 资产。 | 保留空区块发布、区块卸载、资源包重载、动画/方块实体元数据与失效通知。若未来跳过 GPU 上传，GPU 就绪世代与 RTX 捕获/发布世代应独立记录。 |
| 宿主光栅地形 | `RenderRegionManager#uploadMeshes` 把顶点和索引写入区域 GL arenas。`DefaultChunkRenderer#render`、`BatchAssembler` 与 `AngelicaChunkRenderer#executeBatch` 用可见列表、方向剔除和 MultiDraw 消费这些缓冲。GTNH 只读取上传前的 CPU 数据。`CeleritasTerrainDrawMixin` 对已识别不透明层评估覆盖后仍调用宿主 draw，透明层仍由宿主阶段及兼容合成处理。 | 保留外层渲染、事件及兼容 draw。已完整接管且 RTX 深度可用的主视图层可以跳过内部 draw、其批次和方向剔除。需要 GL 颜色、深度或 Iris 阴影时保留对应输入。 |
| 透明排序 | `ChunkBuildBuffers#createMesh` 为 `isSorted()` 的 pass 提供初始索引。`RenderSectionManager#createSortTask`、`ChunkBuilderSortTask` 根据相机更新索引。GTNH `RenderRegionManagerMixin` 对 RTX 捕获只读 `ChunkBuildOutput` 的顶点，忽略 index-only `ChunkSortOutput`。现有透明层将已支持物理介质同未知几何分开，仍有宿主透明和遮挡合成。 | 原生水和物理玻璃随射线求交，不消费宿主相机顺序。整层完全接管后可以跳过该层的初排、重排和索引上传。混合 pass 仍需为宿主 Alpha Blend / 特效维持排序，相关索引属于宿主回退资源。 |
| 实体、物品与 TESR | `ModelPartBatcher`、`DroppedItemInstancer`、`AngelicaTesrMeshCache` 分别复用模型部件、物品及 TESR 模板。`TemplateBuffer` 提供 CPU 顶点和 primitive。批处理队列提供材质、纹理和当前变换语义，`InstancedTemplateRenderer` 使用自身 GL 模板及实例 ring。GTNH 通过 `AngelicaTesrBatchMixin`、`AngelicaModelPartMixin` 和箱子专用入口采集，另有原版 ModelRenderer/Tessellator 入口。Angelica 光栅队列仍正常执行。 | 保留 CPU 模板/选择逻辑和资源失效，按对象验证 RTX 颜色覆盖后才跳过对应 GL 实例或普通 draw。全身、装备、动态部件、附魔和铭牌可能来自不同阶段。 |
| GLSM 与其他模块 | GLSM 负责旧 GL 调用桥接、矩阵/状态跟踪、Display List 与固定管线兼容。GTNH 的 Angelica 捕获读取 GLSM 矩阵和状态。Iris shader/shadow pipes、HUD/天气/粒子批处理、GL 实例 ring 及状态缓存为相应宿主渲染路径服务。纹理拼接、包适配、模型形状和流体求值另行复用。 | 保留 GUI、HUD、文字和未知 GL/TESR 所需的 GLSM 及兼容功能，即使地形颜色由 RTX 输出。Iris 光影包是现有边界。不能从关掉地形颜色推导全局关闭 GLSM、排序、实体剔除或 Iris 的其他功能。 |

Angelica 源码定位见 [`rendering/celeritas`](https://github.com/GTNewHorizons/Angelica/tree/2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6/src/main/java/com/gtnewhorizons/angelica/rendering/celeritas)、[`rendering/tesr`](https://github.com/GTNewHorizons/Angelica/tree/2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6/src/main/java/com/gtnewhorizons/angelica/rendering/tesr) 和 [GLSM](https://github.com/GTNewHorizons/Angelica/tree/2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6/glsm)。Celeritas 定位见 [`RenderSectionManager`](https://github.com/GTNewHorizons/Celeritas/blob/6b4f28a7b71a2048cd59c609b32b0131470d9329/common/src/main/java/org/embeddedt/embeddium/impl/render/chunk/RenderSectionManager.java)、[`RenderRegionManager`](https://github.com/GTNewHorizons/Celeritas/blob/6b4f28a7b71a2048cd59c609b32b0131470d9329/common/src/main/java/org/embeddedt/embeddium/impl/render/chunk/region/RenderRegionManager.java)、[`DefaultChunkRenderer`](https://github.com/GTNewHorizons/Celeritas/blob/6b4f28a7b71a2048cd59c609b32b0131470d9329/common/src/main/java/org/embeddedt/embeddium/impl/render/chunk/DefaultChunkRenderer.java)。

## 重复成本和实际可省的环节

1. **区块模型通常已共享求值。** 现有 Angelica 捕获入口消费一次 `ChunkBuildOutput`，没有第二次调用区块 `RenderBlocks`。同一次结果经 Celeritas 生成 packed 顶点和所需索引，再经 GTNH 主线程透明/AE2 分类、`TerrainScene#copySurfaces` 拷到 `byte[]`、`SectionCapture` 带预算排队，`TerrainScene#prepareSurface` 解码并分层，`MeshUploader` 转成 Remix 顶点、三角索引。后续优先保留一次模组求值，在构建期附带必要语义，量测拷贝及重新分桶再决定优化。宿主输出会在处理结果后释放，所以跨线程借用缓冲需要明确所有权与回收契约。
2. **区块有两套实际 GPU 上传和驻留。** Celeritas 两个 GL arenas 保存光栅顶点和索引，Remix 通过原生 mesh store 保存射线几何和加速结构所需资源。`TerrainScene#createDepthGeometry` 还为需要遮挡/透明遮罩的层建立仅位置的 GL buffer，由 `GeometryDepthMask` 使用。其间还可能有共享合成颜色和深度附件。仅跳过 draw 不会减少区块上传和已驻留的 GL arenas。即使停止某个 pass 的上传，区域 arena 仍与其他 pass 共用，先测占用字节，再测已分配容量及驱动实际显存。
3. **纹理和模板另有副本。** `TerrainAtlas#load` 从 GL 图集读取像素并在 Remix 创建图集、PBR 和动画所需资产。`WorldEntityCapture` 对需要的宿主实体贴图也有 GL 读取和原生纹理创建路径。Angelica 模板从 `data` 为宿主保留 `work`，并可驻留 GL 模板，RTX 另缓存解码几何并持有原生网格。复用图集内容、模板及动画事件可减少 CPU 工作。当前配对的 GL/Vulkan `GlInterop` 共享帧颜色和深度，未提供把 Celeritas GL 几何/纹理 arena 直接作为 RTX 资源的接口。
4. **可省范围取决于剩余的宿主消费者。** 对 RTX 独占且兼容回退可恢复的层，GPU 上传、排序索引、MultiDraw、对主相机的光栅剔除及专为旧合成生成的深度重放都可以逐项退出。未知材质、TESR、粒子、手、天气、GUI、宿主深度、模式切换与失败帧仍决定所需的 GL 数据。现有代码应先保留兼容网格，只关闭已完整接管的颜色 draw。之后再按 pass 跳过上传和排序，以世代匹配、无待上传回退和可重建/可重放为条件。若要求当帧回退，要先证明有可用的同版本 GL 缓存或等效回放。仅等异步重建会导致失败帧缺几何。

## NVIDIA 的可复用做法

- `SectionBuilderMixin` 在 SectionCompiler 共享遍历中将方块和流体交给 `SectionBuildCapture`。RTX 捕获时，`renderShapeForVanilla` 抑制随后用于光栅的模型输出，流体也进入 RTX 捕获。区块生命周期、宿主遍历和 section 结果阶段可继续工作。`WorldRendererMixin#rtxremix$skipVanillaTerrainLayer` 拿到对应 draw 后仅取消受支持的地形层。GTNH 可按这个职责分界，使用 Angelica 已有 `drawBlock`、`finalizeSection` 和结果筛选提供等价 CPU 输入，在已有 `drawChunkLayer` 内替换合格层的颜色。第一步无需导入新的区块构建器，也无需更改 JNI。 [上游 SectionBuilderMixin](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/SectionBuilderMixin.java) · [上游 WorldRendererMixin](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java)
- `BlockDataQueue` 和 `ColumnPublicationOrchestrator#submitDirtyBuilds` 以构建快照及脏分类为输入，发布 RTX 留驻网格，`ChunkManager#onChunkUnloaded` 接受区块退出事件。GTNH 已有 `TerrainSectionStore` 和 `ChunkManager`，应沿用这些入口，并参考官方的脏分类、版本替换和退役方式。有差异的地方主要是 1.7.10 的 GTNH 区块接口、Celeritas 宿主回退和现存 GL 深度消费者。 [上游区块发布](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/ColumnPublicationOrchestrator.java)
- `RemixEntityPass` 对可见对象就地捕获一次，通过 `EntitySweepPlanner` 在帧末补采原版漏掉的附近普通实体，近处优先、限预算，持有当帧 RTX 光源的实体可绕过普通距离限制。`RemixEntitySubmitter#submitRigidPart` 和 `RetainedEntityPartRegistry` 用稳定部件及可更新的实例变换保存刚体；动态姿态按部件更新。官方 `RemixBlockEntityPass` 当前由可见区块遍历驱动，无对等的通用离屏 TESR 扫描，实现时应复用已存在的区块实体名单与对象预算。 [上游实体捕获](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/entity/RemixEntityPass.java) · [上游 TESR 捕获](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/entity/RemixBlockEntityPass.java)

## 连接纹理与最终颜色

沿用 Angelica/模组在 CPU 区块建造时实际选中的连接纹理。`CTMUtils#getBlockIcon` 应用相邻关系和资源包规则，`TileLoader#registerOneIcon` 将 CTM 图块注册到图集，`AngelicaChunkBuildContext#copyRawBuffer` 把实际 UV 写入 Celeritas 区块网格。GTNH 已在 `RenderRegionManagerMixin#remixGtnh$captureMeshes` 取得这些顶点，`TerrainVertexFormat#transcode` 保留图集 UV，`TerrainAtlas#load` 将宿主方块图集导入 RTX。普通地形因此已有复用选片的输入。对已支持的玻璃，`AngelicaCtmSprites#collect` 同时为透明分类识别可接受的基础层 CTM 图块。 [Angelica 2.2.46 CTM](https://github.com/GTNewHorizons/Angelica/blob/996fb54cb05e256ea6039f4e2c8457a221a179b7/src/main/java/com/prupe/mcpatcher/ctm/CTMUtils.java) · [区块网格编码](https://github.com/GTNewHorizons/Angelica/blob/996fb54cb05e256ea6039f4e2c8457a221a179b7/src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/AngelicaChunkBuildContext.java)

按 NVIDIA 的网格与材质分工，将连接纹理选片、UV、图集原始纹理和必要的染色作为 RTX 场景输入。在 Remix 材质中绑定法线、粗糙度、发光或物理透射。额外 CTM overlay、截面或透明层需要保留各自几何和材质语义。现有 `AtlasMaterials#read` 从 `textures/blocks/` 推导常规 LabPBR 路径，CTM 自定义地址或程序生成图块需单独验证。用同一资源包核对实际选片及法线/自发光归属后，再把它加入 RTX 独占覆盖。 [NVIDIA 图集材质](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/renderer-core/src/com/nvidia/rtxremix/minecraft/texture/BlockTextureManager.java)

已有 `TerrainComposite` 根据覆盖及深度，在 `coveredTerrain` 或 `matchesShape` 成立并通过深度校验时采用 RTX 颜色，其他可匹配像素仍可能用 `confidence` 混合宿主成品颜色。合成阶段只需要决定 RTX 与宿主兼容层的颜色归属及遮挡。后续先验证不透明 CTM 的完整覆盖、独占颜色和失败回退，再验证玻璃、水和额外叠层。RTX 已接管的表面应直接输出 RTX 颜色。GTNH 2.9.2 的版本门槛及实机验收见 [兼容性记录](COMPATIBILITY.md#gtnh-292-与-angelica-2246)。

## 实体模板转成 RTX 持久网格

可行，且基线已经走通一部分。`AngelicaTemplateCapture` 读取 `TemplateBuffer.data`、primitive、纹理和当前变换，将可支持的内容转给 `WorldEntityCapture#captureTemplate`。纹理矩阵为单位矩阵或未使用时，模板可按对象及 tint 缓存解码结果。`RemixEntitySubmitter` 按几何及材质复用 RTX mesh，`RetainedEntityPartRegistry` 按 owner/部件槽留驻实例。这个链路已经利用箱子、部分已排队的 TESR 模板、部分模型部件与缓存物品。现有捕获排除特殊 shader、特殊 pass、深度专用模板和若干 GL 状态，且没有确认整个对象的所有后续颜色层都已覆盖。

优先把 `TemplateBuffer` 与 `TesrMaterial` 接到现有持久提交器。稳定键应包含模板几何/拓扑、材质/纹理世代和影响顶点或 UV 的状态。每个实例使用稳定对象/部件身份及场景相对变换，随姿态更新。只有缓存可证明稳定的几何才能跨帧复用，动态变形仍依赖对应捕获。重载、TESR dirty、模板替换、实体移除和世界切换应与宿主失效同步。GL 批处理的 VAO、实例流和排序继续由宿主消费。透明、附魔、hurt 闪色、字体、特殊 shader 与自定义 GL 保持兼容，直到整对象覆盖经过验证。

## 光栅可见性与光追场景驻留

- **风险已定位到构建调度，不止 draw。** Celeritas `OcclusionCuller#findVisible` 结合距离、主相机视锥、区块连通遮挡及启用时的光栅遮挡。`VisibleChunkCollector#visit` 将待构建区块加入主要队列的逻辑位于 `if (visible)` 内，`RenderSectionManager#submitRebuildTasks` 消费该队列。另有局部重建和排序的独立入口。只挂 `uploadMeshes` 能获得已建造并验收的结果，未调度建造的镜后/墙后区块不会因此进入 RTX。`CeleritasTerrainCoverage#covers` 目前只核对宿主实际绘制所需集合，也无法证明离屏光追覆盖。 [Celeritas 可见性收集](https://github.com/GTNewHorizons/Celeritas/blob/6b4f28a7b71a2048cd59c609b32b0131470d9329/common/src/main/java/org/embeddedt/embeddium/impl/render/chunk/lists/VisibleChunkCollector.java)
- **区块沿用同一建造器，增加有界的 RTX 构建资格。** 主相机可见区块保持优先。RTX 留驻范围内已加载而不可见的区块，在同一调度器中分批请求构建，按世界、section 和版本与普通任务合并，并沿用取消、预算及结果筛选。`scheduleRebuild` 的请求会受原调度路径约束，需验证补充请求能够实际进入同一 worker 队列。保留旧版模组的合规相邻面剔除。RTX 留驻区块的保留与退役以已加载数据、距离预算、世界/资源世代和卸载为依据。转头或被墙挡住不应单独导致退出 RTX。基线 `ChunkManager#draw` 已遍历原生 resident 集，缺口主要是如何补齐和更新未建造的区块。
- **实体就地采集，离屏按预算补齐。** 主画面和镜面/阴影使用同一个 RTX 对象身份，先记宿主已捕获对象，再从已加载实体中补未采集对象。优先复用 NVIDIA 扫描策略和现有 Forge 分支中的适配经验。Angelica 还有基于区块可见性的 `CeleritasWorldRenderer#isEntityVisible`，其结果只适用于宿主主视图。近场 TESR 可从同一批已验收 section 的方块实体名单及 global 名单出发，遵守 TESR 可渲染距离、主线程和模板状态。物理光源与发光几何同步进入场景，避免只有光没有外壳。不全局关闭光栅剔除，也不依赖 Iris 的阴影列表补齐反射和间接光照。

## 迁移验收与测量

1. **先验证覆盖。** 使用同一 GTNH 存档和机位，分别记录 Compact / Vanilla-like 的宿主可见区块、RTX 要求的已加载区块、已构建、已发布、过期和缺失数。覆盖镜子后方区块、墙后投影、画外有色发光间接光、视锥外普通实体与发光 TESR、快速转头、在视野外更新/卸载、资源重载、维度切换。只在少量已覆盖不透明/镂空层验证跳过宿主颜色，旧 GL 网格先保留作为对照与同帧回退。
2. **再证明可省的成本。** 在等场景覆盖条件下分三组对比，分别为现有混合、仅跳过覆盖层 draw、进一步省略已独占层的 GL 上传/排序。用 Celeritas `RenderSectionManager` 的设备 used/allocated 及 index used/allocated 统计，加上构建、等待、排序任务及 MultiDraw 计数。对应记录 RTX 捕获/准备字节、网格与实例上传数、纹理/深度附件、每宿主帧提交次数和回退原因。分别记录 CPU p50/p95/p99、GPU 时间、总显存及场景覆盖。在 RTX 5070 上固定分辨率、DLSS 和相机路线，关闭帧生成，区分静止、移动和区块重建三种场景。双 API 的估算字节与驱动总显存分开记录，避免把共享帧附件重复相加。
3. **回退和测试。** 比较 GL 颜色与深度所有权，检查未支持 Alpha Blend、手/HUD、透明水和玻璃、TESR、资源切换与 RTX 输出失败。沿用 Angelica `DeferredMeshSchedulerTest`、`DeferredSectionMeshTest`、`AngelicaTesrMeshCacheTest`，Celeritas `TranslucentQuadRecorderTest`，NVIDIA `SectionBuildConcurrencyTest`、`ColumnPublicationOrchestratorTest`、`EntitySweepPlannerTest` 和 `RetainedEntityPartRegistryTest` 的覆盖思路。GTNH 现有 `Ae2ModelCaptureTest`、`CeleritasTranslucentCaptureTest`、`TerrainReloadBarrierTest`、`RemixEntitySubmitterTest` 与离屏探针提供本地回归。审计阶段采用源码、版本历史及发行 JAR 签名交叉核验，尚无新路径的游戏实测数据。
