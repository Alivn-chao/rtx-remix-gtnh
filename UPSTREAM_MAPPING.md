# 上游源码映射与差异审计

审计日期为 2026-11-30。GTNH 基线是 `codex/renderer-next` 的 [bf5a55b7ac69527ccde56f58bae517c91bd33b4f](https://github.com/Alivn-chao/rtx-remix-gtnh/commit/bf5a55b7ac69527ccde56f58bae517c91bd33b4f)。本次审计比较源码、调用顺序、已知修复及测试。分类描述当前实现；其中提出的替换仍需单独验证和交叉审查。

## 源码和发行配对

| 来源 | 审计版本和用途 |
| --- | --- |
| NVIDIA RTX Remix for Minecraft 最新 `main` | [d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/commit/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8)。审计公共核心、Minecraft 1.21.1 共享版本层与加载器边界。 |
| NVIDIA Minecraft 发行 `v0.1.1` | [7d2ba9f18415a6b518b9824a3b8faa79da0d96ac](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/releases/tag/v0.1.1)。GTNH Java facade 与发行 JNI 的基线。Windows x64 Runtime 为 `minecraft-rtx2-a00da12a-win64-release`，C API `0.16.1`。同一发行 JAR 内打包二进制，由 [staging 脚本](tools/Stage-RemixRuntime.ps1) 验证 SHA-256 后部署。 |
| NVIDIA `dxvk-remix` 公开 `main` | [0f4d2788af8667965f3c417c3d79846e632cb53e](https://github.com/NVIDIAGameWorks/dxvk-remix/commit/0f4d2788af8667965f3c417c3d79846e632cb53e)。`public/include/remix/remix_c.h` 在该提交声明 `0.6.13`。`src/dxvk/rtx_render/rtx_materials.h` 中透明表面打包透射距离及薄壁厚度，可用于理解实现。公开 refs 和历史中未解析到 `a00da12a`，所以实际配对能力以 NVIDIA Minecraft 发行的头文件、JNI 和二进制为证。 |
| GTNH Angelica `2.2.43` | [2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6](https://github.com/GTNewHorizons/Angelica/tree/2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6)，`gradle/libs.versions.toml` 锁定 Celeritas `2.5.14-GTNH`。结合本机 GTNH 2.9.0 发行 JAR 核对渲染入口。 |
| GTNH 特有模组 | GregTech `5.09.54.265` 对应 [bb00f3f1023e20d3cce84cf09abb442d22a3a5a5](https://github.com/GTNewHorizons/GT5-Unofficial/tree/bb00f3f1023e20d3cce84cf09abb442d22a3a5a5)，并复查本机发行 JAR。AE2 及工业玻璃版本和方法见 [AE2 审计](AE2_MODEL_CAPTURE.md) 与[物理透明记录](TRANSLUCENT_MATERIALS.md)。 |

已比较 NVIDIA Minecraft `main` 与 `v0.1.1` 的 `packman/remix-sdk.packman.xml` 和 `rtxremix-java/native/include/remix_c.h`，两文件分别一致。`rtxremix-java/native/remixbridge.cpp`、`RemixAPI.java` 与 `RemixBridge.java` 已演进。运行时生成水面法线等新增 JNI 方法需要同时更新并验证桥接二进制。直接移植纯 Java 逻辑前也要核对它调用的 facade。

### 独立源码目录

本机可复用主检出目录下 `.local/nvidia-minecraft`、`.local/dxvk-remix` 和 `.local/Angelica` 三个独立 Git 仓库。新环境可在项目版本控制范围外，以表中各官方仓库地址用 `git clone --filter=blob:none` 重建，省略 `--depth` 以便检索历史。分别以 `origin/main`、`origin/main` 和 `2.2.43` 为检索入口。GregTech 源码审计可独立检出 `5.09.54.265`。对照 NVIDIA 发行版时，使用同一个 Git 对象库的 `git show v0.1.1:<path>` 或分离工作树。换任务时更新上游 refs，将实际所读 SHA 记入开发记录。

## 模块映射

本文的路径缩写用于源码定位。**核心** = NVIDIA 的 `renderer-core/src/com/nvidia/rtxremix/core/`。**公共** = NVIDIA 的 `renderer-core/src/com/nvidia/rtxremix/minecraft/`。**版本层** = NVIDIA 的 `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/`。**本地核心** = GTNH 的 `renderer-core/src/com/nvidia/rtxremix/core/`。**GTNH** = 本仓库的 `src/main/java/com/nvidia/rtxremix/gtnh/`。除另有标注外，NVIDIA 路径取上表所列最新 `main`。

### A · 已直接复用

**发行 API 和 JNI ABI。** 核对 `rtxremix-java/src/com/nvidia/rtxremix/{RemixAPI,RemixBridge,PresentInfo,InteropInfo,MaterialInfoTranslucentEXT}.java`。前四个接口中，`InteropInfo` 与发行源码仅相差末尾空行，其余列出的类逐文件一致。`remixbridge.cpp` 的 `Java_com_nvidia_rtxremix_RemixBridge_dxvkGetInteropInfo` 将共享颜色、深度、内存格式与信号量字段写入同一 facade。GTNH 通过发行二进制执行 JNI，保留当前配对。核对方式是文件内容、Packman 版本与 staging 校验；API 新增或 Runtime 替换需另跑实机。 [发行头文件](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/7d2ba9f18415a6b518b9824a3b8faa79da0d96ac/rtxremix-java/native/include/remix_c.h)

### B · 已按官方逻辑适配

**原生帧和场景生命周期。** 核心 `RemixFrameState.java#submitAndGetInteropInfo,present` 与 `RendererScene.java#clearWorld,reloadResources,close` 对应同名本地核心文件。移植保留提交、取图、完成呈现和场景销毁的生命周期。本地将 JNI 已提交与 GL 共享图像已取得分开记录，并在资源销毁前先排空待呈现帧，以适应独立的 1.7.10 渲染及窗口钩子。生命周期已适配，尚未复用最新的 `RemixRendererSession` 与 `HostGraphicsIntegration` 边界。后续单独审计交接点，保留异常路径的恰好一次提交及完成语义。对照上下游 `RemixFrameStateTest`、`RendererSceneTest` 与本地 `SceneCleanupTest`。 [官方帧状态](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/renderer-core/src/com/nvidia/rtxremix/core/RemixFrameState.java)

**持久实例与相机。** 公共 `entity/RetainedEntityPartRegistry.java`，以及版本层 `RemixRenderer.java#updateCamera,updateCameraMedium` 将世界相机和视模型相机分开设置。对应本地核心 `RetainedEntityPartRegistry.java`、`SceneCamera.java`、GTNH `client/WorldCamera.java`。旧版适配从其矩阵栈和插值坐标取样，保留实体身份、部件槽与场景原点换算。未迁移的上游姿态快照和连续运动覆盖在实体流中审查。验证见 `RetainedEntityPartRegistryTest`、`SceneCameraTest` 和[区块及世界切换回归](COMPATIBILITY.md#区块和世界切换回归)。

### C · 部分参考，存在可收敛实现

**ChunkManager、Section Capture 和 TerrainScene。** 官方版本层 `terrain/capture/SectionBuildCapture.java#captureBlock,renderFluid,end` 在建造时由 `BlockQuadEmitter` 获取模型和流体，借公共 `terrain/capture/BlockDataQueue.java#beginCapture,enqueue,drain,isCurrent` 区分世代。公共 `terrain/ChunkManager.java#updateVisibleChunks,onChunkUnloaded` 及 `ColumnPublicationOrchestrator.java#submitDirtyBuilds,removeColumn` 发布列、保留原生几何并调度退役。本地核心 `ChunkManager.java#draw`、`SectionCapture.java`、`TerrainSectionStore.java` 与 GTNH `terrain/TerrainScene.java#prepareSurface` 对应。Forge 使用 Tessellator，Angelica 使用构建结果。保留宿主身份、构建版本与图集世代。GTNH 以区块段和层发布，额外生成合成深度，持久地形仍有独立的逐帧路径。可引入上游的发布事务与退役节奏，先将宿主产物适配成可按层发布的快照，避免同时重写两套捕获入口。尚未迁移完整列发布和原生可见性调度。对照上游 `ColumnPublicationOrchestratorTest`、`SectionBuildConcurrencyTest`、`TerrainAssetRetirementQueueTest`，以及本地同名退役测试、`SectionCaptureTest`、`TerrainSectionPreparerTest`、`TerrainReloadBarrierTest`、实机区块切换记录。 [官方 Section Capture](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/terrain/capture/SectionBuildCapture.java)

**网格、材质、纹理及光源存储。** 核心 `RemixAssetStores.java` 和公共 `asset/RemixAssetStore.java#create,gc,destroyAll` 组织 `RemixMeshStore`、`RemixMaterialStore`、`RemixTextureStore`、`RemixLightStore`、`RemixInstanceStore`。本地核心使用四个同名专用存储、`RendererScene#attachTerrain,attachEntities`、`RetainedLightRegistry` 及宿主网格退役时钟。保持 GTNH 的 GL 深度资源和原生网格分开退役。通用销毁及原生资源层可收敛到上游，先验证引用关系和异常路径，尤其是图集同时绑定材质与穹顶、原生失败以及资源重载。GTNH 发光方块专属规则留在宿主。对照上游 `RemixInstanceStateTest` 与本地 `RendererSceneTest`、`RetainedLightRegistryTest` 和场景清理测试。

**WorldEntityCapture、TESR 与第一人称。** 版本层 `entity/RemixEntityPass.java#captureAndSubmit,captureOffFrustum`、`RemixBlockEntityPass.java#capture`、`RemixFirstPersonPass.java#capture,submitPending` 将原版求值导入 `RemixCapturingConsumer.java#addVertex,beginCuboid`，并由公共 `entity/RemixEntitySubmitter.java#submitEntity,submitLayer,submitRigidPart` 提交。对应 GTNH `client/WorldEntityCapture.java#captureModel,captureTessellator,captureTemplate,publish`、`AngelicaTemplateCapture.java` 及本地核心 `RemixEntitySubmitter.java`。Minecraft 1.7.10 缺少 `VertexConsumer` 和现代渲染层，桥接必须从模型、捕获批次和矩阵读取等价数据。提交器有机会进一步复用上游按几何、材质、姿态和稳定身份的规则。尚未迁移完整实体选择、视锥外提交及独立的第一人称颜色所有权。核心世界模型应逐类证明覆盖后切换，早期和后期 TESR、自定义 GL 及特殊叠层继续按能力回退。对照上游 `RemixCapturingConsumerTest`、`RemixEntitySubmitterBlendTest`、`RemixFirstPersonPassTest`，本地 `LegacyEntityVerticesTest`、`WorldEntityAlphaBlendTest`、`RemixEntitySubmitterTest` 及[对应实机矩阵](COMPATIBILITY.md#游戏内测试矩阵)。 [官方实体提交器](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/renderer-core/src/com/nvidia/rtxremix/minecraft/entity/RemixEntitySubmitter.java)

**透明材质、Celeritas 透明采集与水面。** 公共 `texture/BlockTextureManager.java#buildAtlasTransMaterialInfo,createAtlasGlassMaterial,buildWaterMaterials` 使用原生 Translucent 扩展。官方染色玻璃从图集读取透射纹理，清玻璃以透射材质叠原生漫反射表层，水另有视点介质。版本层 `terrain/capture/SectionBuildCapture.java#renderFluid` 与 `BlockQuadEmitter.java#emitFluid` 在流体绘制语义仍可读时采集。本地核心 `TranslucentSurface.java`、`TranslucentMaterialProfile.java`、`TranslucentRuntimeCapabilities.java` 和 GTNH `terrain/{TerrainAtlas,WaterMaterial,CeleritasTranslucentCapture,AngelicaCtmSprites}.java` 对应。Celeritas 上传时只能从平坦顶点、量化后的 UV 和世界方块归属推断材质，CTM 和覆盖层会造成歧义。优先在 `AngelicaChunkBuilderMeshingTask#drawBlock` 和 `finalizeSection` 保留原始归属及构建世代，沿已验证的 AE2 快照通道绑定结果，逐组替换上传后的逆推。优先用已验证的 Runtime 漫反射表层能力对照清玻璃的本地边框、体积、遮罩和回退。水面动态生成 JNI 与水下介质生命周期有待移植，保持当前发行翻页法线配对。本地 `TranslucentGeometryPipelineTest`、`CeleritasTranslucentCaptureTest`、`TranslucentSurfaceTest`、`TerrainMediaSnapshotTest` 及[工业玻璃记录](TRANSLUCENT_MATERIALS.md) 提供回归对照。上游对照包括 `BlockTextureManagerWaterLifetimeTest` 和 `BlockMeshBuilderTest`。 [官方材质源码](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/renderer-core/src/com/nvidia/rtxremix/minecraft/texture/BlockTextureManager.java)

**PBR、动画和发光。** 公共 `texture/LabPBRConverter.java#blitNormal,blitRoughness,blitMetallic,blitEmissive,buildEmissivePatch` 经 `BlockTextureManager` 与 `AtlasAnimationForwarder` 处理通道和更新。对应 GTNH `terrain/AtlasMaterials.java#load`、`AtlasAnimations.java#flush`、`SurfaceRelief.java`。本地由旧版图集读像素并生成旁路贴图，包含部分重复的颜色与粗糙度计算。可以先将像素读取适配到上游的接口，按相同像素比较通道和 Alpha 约定后替换通用转换。自定义机器面板、线圈及模组色表继续提供宿主输入，动画期间的原生光源与材质是否同步需独立检查。对照上游 `LabPBRConverterTest`、`BlockTextureManagerEmissionTest`、`AnimatedSpritePlaybackTest` 和本地 `MachineEmissionTest`、`SurfaceReliefTest`、`BlockLightsTest`。

**Native Present、DLSS、RR、FG。** 版本层 `gl/MinecraftOpenGlGraphicsIntegration.java#compositeOutput,present,copyHostFramebuffer` 将 HUD 等宿主绘制后的 FBO 经 GL/Vulkan 信号量送回原生窗口，`RemixRenderer.java#presentHostFrame` 通过官方会话调用。GTNH 对应 `client/RemixSession.java#presentFrame,presentNativeFrame`、`src/main/java/com/nvidia/rtxremix/minecraft/gl/GlInterop.java`、`client/GraphicsSettings.java`。宿主留有 OpenGL 和 Native Present 两个出口。本地兼容分支处理共享图像不可用、窗口和帧生成状态。可优先复用信号量和图像准备语义，并核对早退时是否释放。对应原生模式及高倍率 FG 仍须 RTX 5070 验证。对照上游 `QualityPresetTest`、`RemixRendererSessionTest`、[历史窗口及 FG 修复](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/commit/96a03ea3f3eb6c844490ab1d970d26570b042dc4) 和本地 `GraphicsSettingsTest`、`RemixFrameStateTest`。

### D · 世界渲染架构存在明显差异

**渲染所有权、RemixSession 与 RendererFrameCoordinator。** 版本层 `mixin/WorldRendererMixin.java#rtxremix$skipVanillaTerrainLayer` 按 RTX 世界状态取消宿主地形 draw。该 Mixin 标识帧就绪；`mixin/GameRendererMixin.java#rtxremix$submitBeforeScreenOverlays,rtxremix$submitAtRenderWorldTail` 进入 `MinecraftClientRuntime.java#submitRemixFrameIfReady`。核心 `RendererFrameCoordinator.java#render` 顺序更新相机、灯、地形、实体、环境和图集，再提交一次场景。GTNH 的 `client/RemixSession.java#renderHostOpaqueTerrain,renderOpaqueEntities,beforeRenderLast,captureDeferredTranslucency,renderTranslucent` 和本地核心 `RendererFrameCoordinator.java#beginPrimaryTerrainCapture,beginOpaqueCapture,submitLateCapturedOpaque` 在宿主帧跨多个入口管理图像。审计基线已有按层覆盖判断，Forge 与 Angelica 默认仍调用宿主地形绘制并合成 RTX 颜色。Forge Pass 0 的整层直出实验见下方记录。宿主颜色及深度同时用于保护实体、透明层与叠层。保持宿主钩子并将核心迁向一个场景事务。先将已证明覆盖的阶段变成整层所有权，在缺失或过期时运行原宿主层。待覆盖证明建立，再替换同层像素裁决。对照上游 `CanonicalArchitectureTest`、`RendererFrameCoordinatorTest`，本地 `RendererFrameCoordinatorTest`、`CompositeDepthFrameTest` 和 `RenderOwnershipProbe`。 [官方世界所有权入口](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java)

**TerrainComposite、GeometryDepthMask 与批次回放。** 上游 `MinecraftOpenGlGraphicsIntegration#compositeOutput` 通过 `gl/TextureOverlay.java#render` 输出已选定的 RTX 世界颜色，接着执行专用宿主效果。结合当帧选择及 [9fc4800b14898bbd926cceb323b0901eb3df15e0](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/commit/9fc4800b14898bbd926cceb323b0901eb3df15e0) 的未写入帧保护，正常世界颜色路径无 GTNH 式逐批次颜色核对。GTNH `client/TerrainComposite.java#draw,drawWater`、`GeometryDepthMask.java#renderPhysicalTranslucency,renderTranslucentFallback`、`TranslucentDepthReplay.java` 仍需要处理未知透明层、宿主深度、合成覆盖和视模型叠层。现有 `TessellatorColorHandoff.java` 实验还涉及同步读取与回放。待整层地形、实体及透明覆盖证实后，那些已完整接管的层应删除额外快照和重放。缺少全覆盖时保留必要的宿主兼容路径及回归，避免单独替换合成着色器导致漏画面。对照 [离屏所有权探针](tools/fixtures/RenderOwnershipProbe.java)、`TranslucentDepthReplayTest`、[透明实机记录](GEMINI_HANDOFF.md) 与[兼容矩阵](COMPATIBILITY.md)。

**Angelica 与 RTX 的绘制边界。** Angelica `src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer.java#drawChunkLayer` 按宿主阶段和已配置 pass 向 Section Manager 发起调用；其 `src/mixin/java/com/gtnewhorizons/angelica/mixins/early/celeritas/terrain/MixinRenderGlobal.java` 分派 solid、cutout-mipped、translucent，`MixinRenderRegionManager.java` 接收 `uploadMeshes`。GTNH `mixin/CeleritasTerrainDrawMixin.java`、`mixin/RenderRegionManagerMixin.java`、`terrain/CeleritasTerrainCoverage.java` 以可见区块版本及实际 mesh 判定是否可接管，避免替换其他模组要求的事件阶段。需要保留可见集合、构建世代、延迟上传、GLSM 和宿主回退；GL 状态回放和逐像素检查属于待约减的兼容实现。先在一种已确认层次组合验证职责，再覆盖 Forge 及另外的 Celeritas 顶点布局。现有证据见[离屏探针](COMPATIBILITY.md#渲染所有权离屏回归)和 [Gemini 遮罩回归](GEMINI_HANDOFF.md)。 [Angelica 渲染入口](https://github.com/GTNewHorizons/Angelica/blob/2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6/src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer.java)

### E · GTNH 特有适配

**工业玻璃、AE2 和状态发光。** 上游通用材质及提交作为基础。GTNH `terrain/TranslucentMaterialRegistry.java`、`Ae2ModelCapture.java`、`ModLampColors.java` 和 `AtlasMaterials.java#isLitHeatingCoil` 提供实际旧版模组的材质、叠层与颜色语义。例如 GregTech `gregtech/common/blocks/BlockCasings5.java#getTextures,getClientMeta` 按运行状态选择发光前景，`gregtech/api/net/GTCoilStatus.java#process` 同步活动元数据。上游有通用发光材质和留驻光源，无法从 Minecraft 1.21.1 方块状态推断这些 GTNH 专属规则。维持小范围的宿主选材，逐步共用公共的光源集成和材质生成。验证见 `Ae2ModelCaptureTest`、`IndustrialGlassOwnershipTest`、`BlockLightsTest`、`MachineEmissionTest` 与[灯具记录](LIGHT_SOURCES.md)。

## 复用候选与验收参考

以下候选对应本次审计的快照。涉及重复光照或与其共用的渲染路径时，待 RTX 5070 电脑上的本地修复同步后，按最新实现核对差异和实际需求。

- **就绪帧与宿主输出。** 官方 #111 的最小移植见下方记录。移植为整层交接提供了可复用的帧就绪信号。
- **构建期的透明和不透明归属。** NVIDIA `SectionBuildCapture` 的数据流可用于评估 Forge 与 Angelica 如何保留材料语义和版本。对照水、清玻璃、染色玻璃、工业玻璃、未知透明和实体遮挡，并比较清玻璃漫反射表层的边框行为。
- **世界场景提交。** 上游帧末入口可用于评估已确认覆盖的地形、实体、TESR 和第一人称如何交出颜色所有权。验收参考 Forge 与 Angelica Compact、Vanilla-like 矩阵，包括宿主 HUD 和特殊效果、资源重载、区块及维度切换、Native Present 及 DLSS/RR/FG。

审计以基线的 162 项 JVM 测试和既有 [RTX 5070 及离屏记录](COMPATIBILITY.md) 为验证参考。其余替换机会须按 [AGENTS.md](AGENTS.md) 重新核对变更、由另一方交叉审查并记录测试。

### Native Present 共享帧就绪标记

- **Upstream Reference** NVIDIA RTX Remix for Minecraft [9fc4800b14898bbd926cceb323b0901eb3df15e0](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/commit/9fc4800b14898bbd926cceb323b0901eb3df15e0)（#111）。上游使用 Runtime `a00da12a` 验证，与本项目发行配对一致。该修复在 `v0.1.1` 之后实现，使用现有 OpenGL 接口。
- **Reference Files** 版本层 `gl/GlInterop.java#copyFromFramebuffer` 回拷宿主帧后仅清零共享图像的 Alpha，`gl/TextureOverlay.java#render` 使用会丢弃零 Alpha 的 `position_tex`。共享版本资源 `assets/rtx-remix-renderer/shaders/core/rain_refraction.fsh#main` 也拒绝这类像素。上游测试位于 `versions/1.21.1/minecraft/test/java/com/nvidia/rtxremix/minecraft/`，对应 `gl/TextureOverlayShaderTest.java#positionTexDiscardsTexelsWithZeroAlpha` 和 `weather/RainRefractionShaderTest.java#rainIsNotDrawnFromAFrameRemixHasNotWritten`。
- **Porting Strategy** B，最小差异移植。本地 [GlInterop.java](src/main/java/com/nvidia/rtxremix/minecraft/gl/GlInterop.java) 的 `copyFromFramebuffer` 在回拷后标记共享颜色。`RemixSession#presentFrame` 仍从同一个窗口呈现入口调用它。未写入的新一帧即使伴随上次的有效深度，也由 [TerrainComposite.java](src/main/java/com/nvidia/rtxremix/gtnh/client/TerrainComposite.java) 的 `remixRgb` 拒绝，保留宿主颜色和深度。
- **Required Differences** 1.7.10 现阶段通过 `TerrainComposite` 使用 RTX 图像，因此地形、水、玻璃、实体及批次的颜色读取统一检查 Alpha。旧版没有 Mojang 的 `RenderSystem.colorMask`，沿用本地 `GeometryDepthMask` 的原生索引查询绕过 Angelica 2.2.43 对缓冲区重载的标量转发，仅保存和修改 0 号颜色写掩码。保持现有信号量及发行 facade、JNI、Runtime 配对。
- **Tests** `test :renderer-core:test reobfJar --offline --no-daemon` 通过，86 项主项目测试与 76 项核心测试。RTX 5070 驱动 621.24 上的 [RenderOwnershipProbe](tools/fixtures/RenderOwnershipProbe.java) 使用正式 JAR，现有两种宿主深度模式各 21 项通过。相同 42 个检查点在共享颜色 Alpha 为零时保留宿主颜色和深度。Core 和 Compatibility Profile 均确认回拷保留 RGB、清零共享 Alpha 并恢复颜色写掩码、裁剪和 sRGB 状态。GTNH 内的真实 Vulkan 呈现、shader 冷启动和帧生成待实机回归。

### Forge 不透明地形整层所有权

- **Upstream Reference** NVIDIA RTX Remix for Minecraft [d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/commit/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8) 和历史移植基准 [f45bac3daf623d5b7f101308d99154f14e819b2f](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/commit/f45bac3daf623d5b7f101308d99154f14e819b2f)（#105）。发行配对仍是 `v0.1.1`、`a00da12a`、C API `0.16.1`，本次复用其共享颜色和主深度。
- **Reference Files** `mixin/WorldRendererMixin.java#rtxremix$skipVanillaTerrainLayer` 对标准层取消宿主绘制。 `MinecraftRuntime.java#isRemixWorldRendering` 检查启用和初始化状态。 `mixin/GameRendererMixin.java#rtxremix$submitBeforeScreenOverlays`、`MinecraftClientRuntime.java#submitRemixFrameIfReady` 与 `gl/MinecraftOpenGlGraphicsIntegration.java#compositeOutput` 发布一次场景，`gl/TextureOverlay.java#render` 全屏替代颜色。路径均在上述版本层，架构约束见上游 `CanonicalArchitectureTest`。
- **Porting Strategy** B，最小差异移植整层所有权和无混色的输出方式。对照上一轮本地 `c87406b2d8666ce1ee5054a900479b98f8044a3f` 原分辨率试验，复用区块版本覆盖和提前提交结果，改成跳过 `RenderGlobal.renderAllRenderLists` 整个 draw。 `RendererFrameCoordinator#submitCapturedOpaque` 返回同一次帧提交是否输出，`TerrainComposite#drawDirectTerrain` 直接写共享颜色和深度，跳过宿主颜色、深度快照与逐像素所有权对照。验证过的水与日出基线 `f3bba7b`、`b8bf1c5` 一并纳入该工作分支。
- **Required Differences** 1.7.10 的透明层、选择框、颗粒、实体和手部仍依赖早期世界帧缓冲。Forge 在不透明层入口接管颜色并写入原分辨率 RTX 深度，保留天空和更近的宿主像素。需要同帧提交的实体、TESR、第一人称模型和物理透明物继续走既有晚期路径。缩放深度采用已验证的兼容合成，待更多宿主对象进入 RTX 的帧末事务后再扩展。NVIDIA 的零 Alpha 处理继承自本项目的 #111 移植。
- **Tests** `test :renderer-core:test reobfJar --offline --no-daemon` 通过 169 项（主项目 90，核心 79）。RTX 5070 的 [RenderOwnershipProbe](tools/fixtures/RenderOwnershipProbe.java) 证明直接路径无需宿主地形纹理或快照，可写入颜色和深度，并保护天空、较近的宿主物体和无 RTX 写入的像素。原有水面、半分辨率轮廓、透明和写掩码回归通过。GTNH 2.9.0 Forge 测试副本在 RTX 5070 上完成 DLSS → 原分辨率 → DLSS 对照。主深度等于输出尺寸（2560×1392）时实测 577 次跳过。切回 1280×696 后，仅有最后一次原分辨率帧使累计值到 578，随后继续晚期合成。检查了同机位的地形、天空、手持物和 HUD。测试使用临时 QA 注入，正式 JAR 已确认无 QA 类。

### Forge DLSS 地形颜色所有权

- **Upstream Reference** NVIDIA RTX Remix for Minecraft [d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/commit/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8)，以及取消宿主地形绘制的 [f45bac3daf623d5b7f101308d99154f14e819b2f](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/commit/f45bac3daf623d5b7f101308d99154f14e819b2f)（#105）和共享帧 Alpha 标记的 [9fc4800b14898bbd926cceb323b0901eb3df15e0](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/commit/9fc4800b14898bbd926cceb323b0901eb3df15e0)（#111）。现有 Windows 发行配对为 `v0.1.1`、`a00da12a` 和 C API `0.16.1`。
- **Reference Files** `mixin/WorldRendererMixin.java#rtxremix$skipVanillaTerrainLayer`、`mixin/GameRendererMixin.java#rtxremix$submitBeforeScreenOverlays`、`MinecraftClientRuntime.java#submitRemixFrameIfReady`、`gl/MinecraftOpenGlGraphicsIntegration.java#compositeOutput` 与 `gl/TextureOverlay.java#renderTextureOverlay`。上游单次提交最终三维颜色，合成时不按 RTX 主深度选取宿主地形颜色。`RemixRenderer#renderAdditionalHostPasses` 将主深度用于独立的天气绘制。上游 `terrain/capture/BlockQuadEmitter#emitVanillaBlock` 保留模型各方向的四边形，公共层 `renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/ColumnPublicationOrchestrator.java` 建立双面地形实例。
- **Porting Strategy** B 与 C。沿用整层覆盖和 `RendererFrameCoordinator#submitCapturedOpaque` 单次提交，`RemixSession#compositeOpaque` 对合规的 Forge OpenGL 目标始终使用全尺寸 RTX 地形颜色。`TerrainComposite#drawScaledTerrain` 通过现有 Forge 显示列表提供全尺寸遮挡深度，并复用 `drawDirectTerrain` 使用的直接输出着色器。接管帧无需读取或比较半分辨率 RTX 深度，也不复制宿主颜色或对地形发起覆盖查询。
- **Required Differences** 上游在帧末已经拥有地形、天空和第一人称等场景输出。1.7.10 的天空以及后续宿主选择框、颗粒和特殊绘制仍依赖主帧缓冲，缩放时需要与原版投影及 Alpha 裁剪一致的深度。原分辨率可直接使用 RTX 深度。包含物理透明介质、动态实体、未覆盖地形或不兼容状态的帧保留同帧兼容路径。完整场景能在帧末由 RTX 提交后可移除 Forge 深度桥接。1.7.10 的 `RenderBlocks#drawCrossedSquares` 已生成正反方向的四边形及各自的 UV。`TerrainScene#prepareSurface` 保留 Forge 高草两侧原始数据，用现有原生实例的背面剔除选择可见的一面。这样延续高版本双面可见的行为，并保留旧版原有的镜像轮廓。公开 Runtime 的 `rtx_scene_manager.cpp` 与 `rtx_gpu_resident_scene.cpp` 描述 `doubleSided` 的剔除差异（[d454fd0814f84cfd92390469da998732fea20c02](https://github.com/NVIDIAGameWorks/dxvk-remix/commit/d454fd0814f84cfd92390469da998732fea20c02)）。
- **Tests** Gradle 正式构建和 168 项 JVM 测试通过（主项目 89，核心 79）。RTX 5070 的 `RenderOwnershipProbe#verifyScaledTerrain` 验证仅写深度的帧缓冲、颜色和深度的相对朝向、近处宿主遮挡、天空和状态恢复。兼容上下文和既有水、玻璃及边缘用例通过。GTNH 2.9.0 Forge、RTX 5070 实机同一机位验证 RTX 关闭、DLSS、原分辨率、切回 DLSS，累计接管帧数为 406 → 984 → 2670。DLSS 主深度 1280×696，RTX 颜色 2560×1392。两次 DLSS 分别采集 43 和 45 组相邻帧，高草及叶片区域相邻帧平均 RGB 的最大差值均为 0.51（0–255）。截图确认高草、树叶、天空、手持物和 HUD 可见。加入水和两种玻璃后切回晚期合成，日志记录 1550 帧水面及染色玻璃、1548 帧清玻璃，未覆盖透明段 0/2。结果位于 `.local/forge-opaque-qa/forge-client.log` 和 `.local/forge-opaque-qa/out/`。

### 装饰灯整面自发光

- **Upstream Reference** NVIDIA RTX Remix for Minecraft [d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/commit/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8)。已核对发行 `v0.1.1` 的 `rtxremix-java/native/remixbridge.cpp` 和 `MaterialInfo.Builder#emissiveColorConstant,emissiveIntensity`，沿用 `a00da12a` 与 C API `0.16.1`。
- **Reference Files** 公共 `texture/BlockTextureManager.java#buildAtlasOpaqueMaterialInfo` 为场景网格配置 RTX 自发光。 `sky/SkyRenderer.java#createStarMaterialInfo` 在上游使用常量颜色和强度构建整片自发光材质。 `light/BlockLightInfoFactory.java#build` 单独处理点光和面光。
- **Porting Strategy** B，使用同一个原生材质能力。 `BlockLights#read` 读取 Extra Utilities 纯色光屏、染色红石灯和 Chisel 纯色方块的调色及亮度。 `TerrainFaceLayers#splitDecorativeFaces` 按实际捕获的面分配 `TerrainAtlas#createMaterial` 创建的自发光材质。移除这三种方块原有的单面球光，复用区块网格、图集 UV 和材质场景生命周期。
- **Required Differences** 1.7.10 同一图块可被多个世界颜色共用，使用方块与可见面确定实际颜色。 `Extra Utilities 1.2.12` 的 `RenderBlockFullBright#renderWorldBlock` 提供全亮的外露面。GTNH 调色表和 Chisel 元数据按现有读取方式交给材质。全黑或关闭的变体继续使用普通材质。
- **Tests** 按用户本轮要求只构建正式 JAR 并核对安装，单元测试和游戏画面测试暂缓。

### Chisel 边框与 ProjectRed 灯罩

- **Upstream Reference** NVIDIA RTX Remix for Minecraft [d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/commit/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8)。原生接口延续 `v0.1.1` 与 `a00da12a` 的发行配对。
- **Reference Files** 公共 `texture/LabPBRConverter.java#blitEmissiveMask,buildEmissiveMaskPatch` 以贴图 UV 决定发光区域，并经 `BlockTextureManager#buildAtlasOpaqueMaterialInfo` 绑定发光、粗糙度与法线贴图。
- **Porting Strategy** B，复用本地图集通道和动画贴图上传。 `AtlasMaterials#emissionMask` 只选取 Chisel 纯色方块与 ProjectRed 亮灯贴图。Chisel 以实际像素保留黑边，ProjectRed 按原贴图比例保留一像素灰框。已识别亮灯通过几何表面发光，使用朝外的矩形面光提供直接照明。
- **Required Differences** Chisel 2.17.34-GTNH 的 `SubmapManagerAntiblock#registerIcons` 注册普通和 CTM 两种布局。ProjectRed 4.12.50-GTNH 的 `BlockLamp#getIcon` 根据 `TileLamp#isOn` 切换贴图，`TileLamp#readDesc` 通知区块重建，`RenderHalo#onRenderWorldLast` 绘制外层光晕。原始灯块贴图为不透明像素，因此由原有光晕、内区发光及平滑反射表现灯罩。
- **Tests** 核对实装模组的原始贴图像素和字节码。沿用本轮只构建、安装及核对包体的要求，实际游戏画面待确认。

### Chisel 与 ProjectRed 近景照明回归

- **Upstream Reference** NVIDIA RTX Remix for Minecraft [d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/commit/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8)，原生材质和矩形光源接口沿用 `v0.1.1` 与 `a00da12a`。
- **Reference Files** `light/BlockLightInfoFactory.java#build` 提交原生矩形光源的中心、正交基、尺寸、朝向及色彩。 `texture/BlockTextureManager.java#buildAtlasOpaqueMaterialInfo` 将材质发光贴图绑定到实际表面。
- **Porting Strategy** B，沿用 `BlockLights#describe` 的矩形光源及留驻机制。 `BlockLights#addLampFaces` 按外露面提供直接照明，`AtlasMaterials.EmissionMask` 提升两种灯的灯芯亮度，保留原 UV 遮罩。矩形光源朝外，继续使用局部光源选择，预留独立的面光源额度以保留机器指示灯。
- **Required Differences** GTNH 旧版模组原资产分别使用普通或 CTM 色块和亮灯纹理。沿用区块发布读取实际染色、灯开关和邻块状态。ProjectRed 的灯罩表现和宿主光晕继续由原资产及材质负责。
- **Tests** 用户报告回归时的日志从 234 增至 280 个发光遮罩，新增 46 个，静态光源条目数相同。正式包仅构建及核对安装，游戏照明对比待用户验证。
