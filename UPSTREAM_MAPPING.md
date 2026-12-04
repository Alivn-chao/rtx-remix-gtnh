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

在 Windows 仓库同级使用 `rtx-remix-minecraft-upstream`、`dxvk-remix-upstream`、`angelica-upstream` 和 `gt5-upstream`。分别以原仓库的 `origin/main`、`origin/main`、`2.2.43` 和 `5.09.54.265` 为检索入口。需要同时对照 NVIDIA 发行版时，可从同一个 Git 对象库用 `git show v0.1.1:<path>`，或创建分离的工作树。换任务时更新上游 refs，并将实际所读 SHA 记录进本文件或对应开发记录。上游工作树、依赖 JAR 与运行时二进制保存在项目仓库之外。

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

**渲染所有权、RemixSession 与 RendererFrameCoordinator。** 版本层 `mixin/WorldRendererMixin.java#rtxremix$skipVanillaTerrainLayer` 按 RTX 世界状态取消宿主地形 draw。该 Mixin 标识帧就绪；`mixin/GameRendererMixin.java#rtxremix$submitBeforeScreenOverlays,rtxremix$submitAtRenderWorldTail` 进入 `MinecraftClientRuntime.java#submitRemixFrameIfReady`。核心 `RendererFrameCoordinator.java#render` 顺序更新相机、灯、地形、实体、环境和图集，再提交一次场景。GTNH 的 `client/RemixSession.java#renderHostOpaqueTerrain,renderOpaqueEntities,beforeRenderLast,captureDeferredTranslucency,renderTranslucent` 和本地核心 `RendererFrameCoordinator.java#beginPrimaryTerrainCapture,beginOpaqueCapture,submitLateCapturedOpaque` 在宿主帧跨多个入口管理图像。主模式已有按层地形接管，后续仍用宿主颜色及深度保护实体、透明层与叠层。保持宿主钩子并将核心迁向一个场景事务。先将已证明覆盖的阶段变成整层所有权，在缺失或过期时运行原宿主层。待覆盖证明建立，再替换同层像素裁决。对照上游 `CanonicalArchitectureTest`、`RendererFrameCoordinatorTest`，本地 `RendererFrameCoordinatorTest`、`CompositeDepthFrameTest` 和 `RenderOwnershipProbe`。 [官方世界所有权入口](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java)

**TerrainComposite、GeometryDepthMask 与批次回放。** 上游 `MinecraftOpenGlGraphicsIntegration#compositeOutput` 通过 `gl/TextureOverlay.java#render` 输出已选定的 RTX 世界颜色，接着执行专用宿主效果。结合当帧选择及 [9fc4800b14898bbd926cceb323b0901eb3df15e0](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/commit/9fc4800b14898bbd926cceb323b0901eb3df15e0) 的未写入帧保护，正常世界颜色路径无 GTNH 式逐批次颜色核对。GTNH `client/TerrainComposite.java#draw,drawWater`、`GeometryDepthMask.java#renderPhysicalTranslucency,renderTranslucentFallback`、`TranslucentDepthReplay.java` 仍需要处理未知透明层、宿主深度、合成覆盖和视模型叠层。现有 `TessellatorColorHandoff.java` 实验还涉及同步读取与回放。待整层地形、实体及透明覆盖证实后，那些已完整接管的层应删除额外快照和重放。缺少全覆盖时保留必要的宿主兼容路径及回归，避免单独替换合成着色器导致漏画面。对照 [离屏所有权探针](tools/fixtures/RenderOwnershipProbe.java)、`TranslucentDepthReplayTest`、[透明实机记录](GEMINI_HANDOFF.md) 与[兼容矩阵](COMPATIBILITY.md)。

**Angelica 与 RTX 的绘制边界。** Angelica `src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer.java#drawChunkLayer` 按宿主阶段和已配置 pass 向 Section Manager 发起调用；其 `src/mixin/java/com/gtnewhorizons/angelica/mixins/early/celeritas/terrain/MixinRenderGlobal.java` 分派 solid、cutout-mipped、translucent，`MixinRenderRegionManager.java` 接收 `uploadMeshes`。GTNH `mixin/CeleritasTerrainDrawMixin.java`、`mixin/RenderRegionManagerMixin.java`、`terrain/CeleritasTerrainCoverage.java` 以可见区块版本及实际 mesh 判定是否可接管，避免替换其他模组要求的事件阶段。需要保留可见集合、构建世代、延迟上传、GLSM 和宿主回退；GL 状态回放和逐像素检查属于待约减的兼容实现。先在一种已确认层次组合验证职责，再覆盖 Forge 及另外的 Celeritas 顶点布局。现有证据见[离屏探针](COMPATIBILITY.md#渲染所有权离屏回归)和 [Gemini 遮罩回归](GEMINI_HANDOFF.md)。 [Angelica 渲染入口](https://github.com/GTNewHorizons/Angelica/blob/2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6/src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer.java)

### E · GTNH 特有适配

**工业玻璃、AE2 和状态发光。** 上游通用材质及提交作为基础。GTNH `terrain/TranslucentMaterialRegistry.java`、`Ae2ModelCapture.java`、`ModLampColors.java` 和 `AtlasMaterials.java#isLitHeatingCoil` 提供实际旧版模组的材质、叠层与颜色语义。例如 GregTech `gregtech/common/blocks/BlockCasings5.java#getTextures,getClientMeta` 按运行状态选择发光前景，`gregtech/api/net/GTCoilStatus.java#process` 同步活动元数据。上游有通用发光材质和留驻光源，无法从 Minecraft 1.21.1 方块状态推断这些 GTNH 专属规则。维持小范围的宿主选材，逐步共用公共的光源集成和材质生成。验证见 `Ae2ModelCaptureTest`、`IndustrialGlassOwnershipTest`、`BlockLightsTest`、`MachineEmissionTest` 与[灯具记录](LIGHT_SOURCES.md)。

## 复用候选与验收参考

[Angelica 职责与性能审计](ANGELICA_FUNCTION_AUDIT.md) 补充了 Angelica 2.2.43 内嵌 Celeritas `2.5.14-GTNH` 的具体提交、CPU 区块构建与 GL 上传边界、实体模板留驻，以及光栅可见性影响 RTX 构建范围的证据。后续所有权迁移先复用现有区块调度与模组求值，验证视锥外场景覆盖和同帧回退，再逐步省略独占层的 GL 绘制、上传和透明排序。

### Angelica 2.2.43 基础材质和地形颜色归属

- **Upstream Reference** NVIDIA Minecraft `d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8`，发行 ABI 仍用 `7d2ba9f18415a6b518b9824a3b8faa79da0d96ac` / `a00da12a`。Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6` 与 Celeritas `6b4f28a7b71a2048cd59c609b32b0131470d9329`。
- **Reference Files** NVIDIA `gl/TextureOverlay.java#renderTextureOverlay` 和 `gl/MinecraftOpenGlGraphicsIntegration.java#compositeOutput` 直接替换已由 RTX 绘制的颜色，再处理宿主叠层。Angelica `CTMUtils#getBlockIcon`、`TileLoader#registerOneIcon`、`AngelicaChunkBuildContext#copyRawBuffer` 提供实际图块及 UV。Celeritas `RenderRegionManager#uploadMeshes` 提供相同建造结果。 [NVIDIA 颜色输出](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/gl/TextureOverlay.java)
- **Porting Strategy** B。Angelica 使用 `TerrainAtlas` 和 `TerrainVertexFormat` 现有图集、UV 及动画输入。`MinecraftMixin` 在 FML 已发现模组的首次资源刷新决定是否提供旧材质档案。Angelica 路径停用附加法线、粗糙度、金属度及其 LabPBR 读入。`RemixSession#compositeOpaque` 和 `TerrainComposite#drawTerrain` 对 Angelica 主场景要求已覆盖的地形快照，匹配后显示 RTX 颜色，失败时保留宿主像素。水面、物理玻璃和机器运行发光使用既有提交路径。
- **Required Differences** 1.7.10 的未知叠层仍共享世界帧缓冲，暂用现有地形颜色及深度快照识别宿主覆盖。深度复制保持宿主实际格式，避免 D32F 目标进入早期合成时把已取得的覆盖快照切换成 D24 并失效。只改主场景颜色决定，当前仍绘制宿主以支持深度及回退。CTM 专用 LabPBR 以后从同一资源包查找并映射至 RTX 通道。
- **Tests** GTNH 2.9.0 依赖离线构建及 162 项 JVM 测试通过。发布 JAR 在 OpenGL 4.5 离屏验证两种覆盖策略与两种透明深度策略，以及缺覆盖、部分深度置信度、同深度叠层和缺 RTX 深度的表现。Compact、Vanilla-like、资源重载、CTM 直视及镜面反射待 RTX 5070 验收。 [回归场景](COMPATIBILITY.md#angelica-2243-连接纹理和颜色归属)

### Angelica 的 Chisel 连接纹理

- **Upstream Reference** NVIDIA Minecraft `d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8`、发行 `v0.1.1`（`7d2ba9f18415a6b518b9824a3b8faa79da0d96ac`），保持 C API 0.16.1 和 Windows Runtime `a00da12a` 配对。宿主为 Angelica 2.2.43（`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`）和 GTNH 的 Chisel 2.17.34。
- **Reference Files** NVIDIA `renderer-core/src/com/nvidia/rtxremix/minecraft/texture/BlockTextureManager.java#initialize,upload` 用 `RGBA8_UNORM` 和 `COLOR` 上传底色图集，`AtlasAnimationForwarder.java#flush,createPatch` 用同一底色格式更新。发行版对应代码位于 `src/main/java` 下同包。Chisel `SubmapManagerCTM#registerIcons` 注册基础及连接子图，`RenderBlocksCTM#side` 以四个四边形提交选片 UV。 [上游底色图集](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/renderer-core/src/com/nvidia/rtxremix/minecraft/texture/BlockTextureManager.java#L205) [上游动画更新](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/renderer-core/src/com/nvidia/rtxremix/minecraft/texture/AtlasAnimationForwarder.java#L184)
- **Porting Strategy** B。GTNH 的 `TerrainAtlas#acquire` 复用 Angelica 已拼接的底色像素。基线 `169bce4` 的诊断确认基础及连接子图的像素和 UV 正确。增加图集 UV 边界或用独立图块上传仍无法恢复网格。更换上传格式后，同机位恢复原有纹理。通过 `AtlasAnimations#bind,flush` 将同代底色格式用于动画上传。
- **Required Differences** GTNH 从宿主 OpenGL 图集读取底色，通过宿主的动画上传回调取得更新区域。此次接入范围是 Angelica 的方块底色图集。Forge 底色继续采用 `RGBA8_SRGB`，发光纹理保留自己的格式。
- **Tests** `test :renderer-core:test reobfJar --offline --no-daemon` 通过，86 项宿主测试和 76 项核心测试全部通过。GTNH 2.9.0、RTX 5070、Angelica Compact、OpenGL、1280×720、DLSS Auto、`primaryScene=true`。核对了单块、相连、跨区块、邻块移除、资源重载、RTX 开关、前景遮挡、手持物及水中倒影。原始截图与游戏日志存于 `.local/chisel-ctm-work/fix-compact/`。此次聚焦该场景，Vanilla-like、其他材质和底色动画效果未做实机复测。

### RTX 与原版风格云的绘制切换

- **Upstream Reference** NVIDIA Minecraft `d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8`、GTNH Angelica `2.2.43`（`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`）。
- **Reference Files** NVIDIA `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java#rtxremix$skipVanillaCloudDraw`、公共 `CloudRenderer#shouldSuppressVanillaClouds`。Angelica 的 VBO 和 NotFine `MixinRenderGlobal#renderClouds` 覆写 1.7.10 的同一入口，`CloudRenderer#supportsLayers` 识别模组自定义云层。 [NVIDIA 绘制入口](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java#L531) · [Angelica VBO 云入口](https://github.com/GTNewHorizons/Angelica/blob/2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6/src/mixin/java/com/gtnewhorizons/angelica/mixins/early/angelica/vbo/MixinRenderGlobal.java#L23)
- **Porting Strategy** B。`EntityRendererMixin#remixGtnh$skipVanillaClouds` 在 1.7.10 的 `EntityRenderer#renderCloudsCheck` 入口应用 `RemixClient#shouldSuppressVanillaClouds`，覆盖 Forge 和 Angelica 所共用的调用点。测试包日志确认 Angelica VBO 覆写使旧 `RenderGlobalMixin#remixGtnh$tintClouds` 的同优先级注入失败。移除旧注入后，关闭 RTX 恢复游戏云设置，自定义维度处理器和 Angelica 自定义云层由宿主处理。
- **Required Differences** NVIDIA 根据 RTX 云绘制状态选择回退。GTNH 此处按 RTX 开关决定标准云归属。RTX 体积云关闭或尚未就绪时，主世界可以暂时无云。
- **Tests** GTNH 2.9.0 / Angelica 2.2.43 VBO 云、RTX 3060 Laptop 621.47 的固定机位前后对照通过。旧构建重叠方块云与 RTX 体积云。新构建的 Mixin 加载无该冲突，开启 RTX 只画体积云，关闭可恢复方块云。NotFine、纯 Forge 和特殊维度按各自运行路径复测。

### Angelica 2.2.43 Celeritas Pass-1 透明网格版本归属（实验性）

- **Upstream Reference** NVIDIA Minecraft `d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8`、GTNH Angelica `2.2.43`（`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`）、Celeritas `2.5.14-GTNH`（`6b4f28a7b71a2048cd59c609b32b0131470d9329`）。
- **Reference Files** NVIDIA `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/terrain/capture/SectionBuildCapture.java#captureBlock,renderFluid,end`、`BlockQuadEmitter.java#emitBlock,emitFluid,finishSection`、`renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/capture/BlockDataQueue.java#beginCapture,enqueue,drain,isCurrent`。Angelica `com/gtnewhorizons/angelica/rendering/celeritas/AngelicaChunkBuilderMeshingTask.java#drawBlock,finalizeSection`、`ChunkBuildOutput`。GTNH 实现位于 `terrain/CeleritasTranslucentProvenance.java`、`terrain/CeleritasTranslucentBuild.java`、`mixin/CeleritasTranslucentBuildMixin.java`、`mixin/CeleritasTranslucentMeshingMixin.java`、`loading/RemixAngelicaLoader.java`、`mixin/RenderRegionManagerMixin.java`、`terrain/CeleritasTranslucentCapture.java`。
- **Porting Strategy** B。沿用 AE2 的不可变构建元数据通道。通过既有 `TessellatorAccessor` 确认 Pass 1 真正写入了顶点。工作线程及延迟绘制读取 Angelica `WorldSlice`，同步建造读取主线程 `ChunkCache`。保存方块身份、元数据和该区块段外一格的邻块数据。`finalizeSection` 将快照附到同一 `ChunkBuildOutput`。上传时，对每个候选方块核对中心和邻块，再按原有规则分类水、染色玻璃、冰及已支持的工业玻璃。版本或邻块不符时交回宿主。实验默认关闭，通过 `-Drtxremix.gtnh.celeritasTranslucentProvenance=true` 启用。
- **Required Differences** NVIDIA 在发射几何时持有现代 `BlockState`、`FluidState` 和 `BakedQuad`，并在同一个建造视图判断邻面对水高和遮挡的影响。1.7.10 继续让 Angelica 和模组生成实际顶点与连接纹理 UV。此轮复用构建期状态和邻面判定的流程，上传时仍靠四边形位置、UV 和面完整性验证归属。逐面身份、Pass 0 无色玻璃、特殊叠层和模组流体的覆盖需另行验证。原生透射材质沿用配对的 `v0.1.1` facade、JNI 和 Runtime，`main` 新增的原生水法线生成需要配套 JNI。 [上游流体及邻面发射](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/terrain/capture/BlockQuadEmitter.java#L605)
- **Tests** GTNH 2.9.0 离线发布构建及 166 项 JVM 测试通过。Compact 和 Vanilla-like 均验证稳定几何、旧方块与元数据、跨区块邻块变化、流水角点附近变化，以及缺少快照时的回退。发布 JAR 通过 OpenGL 离屏合成回归。实际 Mixin 加载及区块更新画面见 [RTX 5070 待验收场景](COMPATIBILITY.md#angelica-2243-透明网格版本校验)。

### Angelica 透明四边形的方块和贴图来源

- **Upstream Reference** NVIDIA Minecraft `d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8`、Angelica 2.2.43 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`、Celeritas `6b4f28a7b71a2048cd59c609b32b0131470d9329`。原生材质仍使用 NVIDIA `v0.1.1` 的发行配对。
- **Reference Files** NVIDIA `BlockQuadEmitter#stageBakedQuad,emitCustomBlock,emitFluidQuads` 在发出表面时携带当前方块和图块。Angelica `AngelicaChunkBuilderMeshingTask#prepareEncode,encodeTessellated,finishDeferred,finalizeSection` 提供实际来源格，`AngelicaChunkBuildContext#copyRawBuffer` 找到图块并调用 `QuadMaterialSelector#select` 和 `ChunkMeshBufferBuilder#push`。Celeritas `BakedChunkModelBuilder#getVertexBuffer`、`ChunkBuildBuffers#createMesh` 决定最终顶点分组和索引。 [上游四边形生成](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/terrain/capture/BlockQuadEmitter.java#L457) · [Angelica 编码入口](https://github.com/GTNewHorizons/Angelica/blob/2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6/src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/AngelicaChunkBuildContext.java#L125)
- **Porting Strategy** B。`CeleritasTranslucentFaceEncoderMixin` 与 `CeleritasTranslucentFaceBuffersMixin` 在宿主编码时记录实际来源格和图块，复用 Celeritas 分组。排序透明层的顶点顺序保持固定，未排序透明层按最终 `VertexRange` 的方向分组拼接。逐面数据附在同一网格版本，上传核对完整性，再走现有邻块和原生透射材质规则。额外或未知图块使该玻璃块回退，缺失或错位的记录使透明缓冲回退。实验沿用 `celeritasTranslucentProvenance` 开关。
- **Required Differences** 1.7.10 继续使用 Angelica 已求值的 CTM 图块和顶点。当前适配覆盖透明缓冲中的四边形；独立的 Pass 0 镂空边框及复用同一图块的覆盖层仍需各自的渲染阶段信息。透射区域和已有漫反射边框仍由原生材质按纹理 Alpha 处理。
- **Tests** GTNH 2.9.0 离线发布构建、167 项 JVM 测试和发布 JAR 的 OpenGL 离屏合成通过。Compact 和 Vanilla-like 的新用例覆盖方向分组、与几何中心不同的来源格、UV 相容但图块不匹配的覆盖面，以及数量失配回退。发行 JAR 字节码确认 `push` 调用处的参数及局部变量。Mixin 游戏内加载和 CTM 画面待 RTX 5070 验证。

### 天空光与宿主深度边缘回归

- **Upstream Reference** NVIDIA Minecraft `d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8`，发行配对 `v0.1.1` / `a00da12a`。从本项目已验证的 Forge `b8bf1c59888fc760122985fd175ba07fed3cb6e7` / `3369013be1ec3ae9ee9387d9ee19ec9add29ee3d` 恢复既有修复。
- **Reference Files** NVIDIA `renderer-core/src/com/nvidia/rtxremix/minecraft/sky/SkyLightRenderer.java#update,updateDistantLight` 使用保留的灯光槽更新天空方向光。NVIDIA `MinecraftOpenGlGraphicsIntegration#compositeOutput` 输出已选定的 RTX 世界颜色。本地对应 `RemixSession#prepareSky,updateAtmosphere`、`SkyAtmosphere#generate`、`RetainedLightRegistry#update` 和宿主兼容路径 `TerrainComposite#coveredPlaneMatchesRay`。 [NVIDIA 天空方向光](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/renderer-core/src/com/nvidia/rtxremix/minecraft/sky/SkyLightRenderer.java)
- **Porting Strategy** B/C。复用 Forge 已验证的天空光节奏、稳定的光源身份及原生句柄复用处理。分离可见云纹理和灯光环境贴图，开启云影时才让云纹理影响场景照明。Forge 的远处边缘采样无法解决本次近墙复现。斜视时，改为用已验证不透明平面的窗口深度斜率推导该 RTX 深度 texel 的实际采样范围。只有同一平面上的稳定深度斜率、低分辨率 RTX 深度及现有整层覆盖门槛同时成立时才使用此判定。
- **Required Differences** 高版本提交完整的 RTX 世界颜色，没有本项目基于宿主深度判断光栅叠层归属的边缘恢复。GTNH 仍需保护晚期宿主画面，RTX 色为 1280×720 时实际深度可为 640×360。此检查只在整层已获接管且像素没有宿主覆盖时生效，光学掩码仍有优先权，使用已匹配像素本来的 RTX 颜色。直接对整层输出 RTX 颜色后，可以去掉这段深度判断。1.7.10 保留原有的单活跃天体槽和世界时间过渡。
- **Tests** 离线发布构建、172 项 JVM 测试与 RTX 3060 Laptop 的 OpenGL 离屏合成回归通过。新增实际合成着色器用例，旧版误回退的同平面光线在新版输出 RTX 色，范围外的光线仍回退宿主。游戏内实测见 [兼容性记录](COMPATIBILITY.md#天空和掠射角黑边-dlss)。


### 草方块侧面静态贴花

- **Upstream Reference** NVIDIA Minecraft `d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8`，发行 `v0.1.1` / Runtime `a00da12a`。Angelica 2.2.43 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。
- **Reference Files** NVIDIA `DirectQuadWriter#detectOverlays,isCoplanarOverlappingDecal,flushBlock` 识别共面叠层并保留图块边界，`ColumnPublicationOrchestrator#installNextPage,blendExtForCategory` 按 `DECAL_STATIC` 配置 `textureTimesVertexColorAlphaBlend(1)`。Angelica `QuadMaterialSelector#select,demote` 可以把草方块的底图和草边分到不同缓冲。 [上游地形贴花识别](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/capture/DirectQuadWriter.java#L502) · [上游贴花提交](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/ColumnPublicationOrchestrator.java#L392)
- **Porting Strategy** B。GTNH `TerrainDecals#split,writeBounds` 在当前区块版本跨不透明／镂空缓冲匹配草边与同向、共面的底图。`TerrainScene#uploadLayer` 独立上传，`ChunkManager#draw` 与底图一起提交原生贴花，深度沿用底图。
- **Required Differences** 1.7.10 的上传输入是扁平顶点。本轮根据实际原版草边和底图的图块范围及四边形几何确认配对。未确认的 CTM 替换片、模组材质和其他叠层继续走旧路径。前向草边与底图同向，沿用本地单面网格。
- **Tests** 174 项 JVM 测试和 OpenGL 离屏回归通过。Forge、Compact、Vanilla-like 采集格式已验证正确配对、异向及异图块排除。GTNH 2.9.0 / Angelica OpenGL / RTX 3060 Laptop 固定机位开启 RTX，原构建 10 张有 8 张闪白，修复后 10 张检查图均未出现白边。纯 Forge、RTX 5070 和其他资源包的画面需另行验证。

### GregTech 矿斑静态贴花

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`，发行 Runtime `a00da12a` / C API `0.16.1`。GTNH GregTech `5.09.54.265`（`bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`）。
- **Reference Files** NVIDIA `DirectQuadWriter#detectOverlays,isCoplanarOverlappingDecal` 匹配透明贴花和不透明底面。`ColumnPublicationOrchestrator#installNextPage,blendExtForCategory` 以 `DECAL_STATIC` 和纹理 Alpha 混合提交。GregTech `GTBlockOre#cacheTextures` 将岩石底纹和矿斑放在同一方块面。`GTRenderedTexture#renderYPos` 等方法按同一组边界绘制。 [NVIDIA 贴花识别](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/05f76125bc0b0d89ffc8075e6097640c5ebef5b6/renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/capture/DirectQuadWriter.java#L502) · [GregTech 矿石材质](https://github.com/GTNewHorizons/GT5-Unofficial/blob/5.09.54.265/src/main/java/gregtech/common/blocks/GTBlockOre.java#L216)
- **Porting Strategy** B/C。沿用草边的原生贴花通道。由于旧版缓冲已经拆批，`AtlasMaterials` 根据实际图集补回矿斑图块和底纹不透明度。`TerrainDecals` 在已采集的四边形间匹配同方向、共面、等边界的不透明底纹，保留该底纹，并用对应图块边界提交矿斑。
- **Required Differences** 仅覆盖已在地形不透明或镂空批次采集的 GregTech 矿斑图块。Pass 1 上仍由宿主拥有的颜色叠层独立处理。
- **Tests** 三种顶点格式的匹配、无底纹回退和图块边界断言。RTX 5070、Angelica Compact、DLSS Performance、2560×1361 输出。用户存档副本 `(11.5,9.2,-14.55)` 下界 Soapstone 矿石固定机位复现并修正底纹漏绘。灰白 Pass 1 颜色仍可覆盖矿斑。 [开发记录](PROGRESS.md)

### 1.7.10 实心染色玻璃的透射

- **Upstream Reference** NVIDIA Minecraft `d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8`，发行配对 `v0.1.1`（`7d2ba9f18415a6b518b9824a3b8faa79da0d96ac`）与 Runtime `a00da12a`，GTNH 2.9.0 的 Minecraft 1.7.10 客户端纹理。
- **Reference Files** NVIDIA `BlockTextureManager#buildAtlasTransMaterialInfo` 将染色纹理绑定为原生透射纹理。GTNH 经 `TerrainAtlas#createGlassMaterial`、`TranslucentMaterialProfile#toMaterialInfo` 和 `TranslucentSurface#nativeExtension` 提交同一原生扩展，由 Runtime 根据光程求吸收。 [上游材质绑定](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/renderer-core/src/com/nvidia/rtxremix/minecraft/texture/BlockTextureManager.java#L608)
- **Porting Strategy** B。保留图集透射、1.50 折射率和闭合体积。只将 `TranslucentMaterialRegistry.Builder#registerBuiltIns` 中 `vanilla:stained_glass` 的默认透射测量距离由 0.35 格提高到 1.40 格。此参数随现有材质创建提交，一帧的绘制和采集次数与基线相同。
- **Required Differences** 1.7.10 染色玻璃纹理的红、蓝底色分别为 `#993333`、`#334CB2`。薄板与整格厚度的方块沿用 0.35 格时，同材质会沿整格光程持续吸收，红蓝正面趋近黑色。同机位仅通过现有材质配置改变测量距离，即恢复玻璃后的彩色图案。薄玻璃板沿用 0.35 格。
- **Tests** 174 项 JVM 测试及发布构建通过。新增断言覆盖 16 色方块与薄板各自的默认参数。 [RTX 5070 对照](COMPATIBILITY.md#实心染色玻璃透射)

### Angelica 主场景的地形颜色与面光

- **Upstream Reference** NVIDIA Minecraft `d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8`，发行配对 `v0.1.1`（`7d2ba9f18415a6b518b9824a3b8faa79da0d96ac`）、Runtime `a00da12a`、C API `0.16.1`。Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。本仓库 Forge 灯具提交 `8c9341d3ae1851d656ee7554ac16d52b7dec3d01`、`4ca20ab21451eeda06d653ed437f4e034ea7f8b1`、`55780677da1592ba39b37b09d8eb9d92414d986e`。
- **Reference Files** NVIDIA 1.21.1 的 `mixin/WorldRendererMixin.java#rtxremix$skipVanillaTerrainLayer` 在 RTX 主路径取消宿主地形颜色绘制，`versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/MinecraftClientRuntime.java#submitRemixFrameIfReady` 只有帧已就绪才提交。Angelica 的 `src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer.java#drawChunkLayer` 执行区块绘制，`glsm/src/main/java/com/gtnewhorizons/angelica/glsm/GLSMBlend.java#getColorMask,glColorMask` 维护状态缓存。本地 `CeleritasTerrainDrawMixin` 和 `RemixSession#drawAngelicaOpaqueTerrain` 在同一次区块绘制中关闭颜色写入。 [上游世界渲染入口](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java)
- **Porting Strategy** C。普通 OpenGL 主场景的实体遮挡、透明层和画面合成仍需要宿主深度，所以对 Celeritas 的不透明与镂空地形保留一次只写深度的绘制。区块网格未齐或图集等待重建时，RTX 缺失的颜色露出背景。水下特效、自定义透明层和 RTX 关闭时仍走各自的兼容路径。
- **Required Differences** 1.7.10 缺少高版本的场景接管入口。本地复用 `TerrainComposite#captureTerrainPreview` 的深度和颜色快照区分地形与稍后绘制的内容。灯具沿用 `renderer-core/src/com/nvidia/rtxremix/minecraft/texture/BlockTextureManager.java#buildAtlasOpaqueMaterialInfo`、`LabPBRConverter#blitEmissiveMask` 和 `light/BlockLightInfoFactory.java#build` 对应的图集发光与矩形光源流程。Forge 与 Celeritas 共用 `AtlasMaterials`、`TerrainFaceLayers`、`TerrainSurface` 和 `BlockLights`。常规地形凹凸关闭时，ProjectRed 仍可使用灯罩材质细节。 [灯具行为](LIGHT_SOURCES.md)
- **Tests** 173 项 JVM 测试、`reobfJar` 构建和 RTX 5070 上的 `RenderOwnershipProbe` 通过。实机范围见开发进度。

### Angelica 深度地形的树叶镂空与双面草所有权

- **Upstream Reference** NVIDIA Minecraft `c19ad3c` / `d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8`（含 `#111` `9fc4800b14898bbd926cceb323b0901eb3df15e0`），发行配对 `v0.1.1`（`7d2ba9f18415a6b518b9824a3b8faa79da0d96ac`）与 Runtime `a00da12a`、C API `0.16.1`。宿主为 Angelica `2.2.43`（`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`）。
- **Reference Files** NVIDIA `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java#rtxremix$skipVanillaTerrainLayer`、`gl/MinecraftOpenGlGraphicsIntegration.java#compositeOutput`、`gl/TextureOverlay.java#renderTextureOverlay` 直接输出已写入的 RTX 世界颜色，不依赖降分辨率深度逐像素回退宿主地形；`renderer-core/src/com/nvidia/rtxremix/minecraft/texture/BlockTextureManager.java#buildAtlasMaterials,buildAtlasOpaqueMaterialInfo` 仅在资源包提供 LabPBR `_s`/`_sss` 数据时创建 `MaterialInfoOpaqueSubsurfaceEXT`，默认原版灰度染色草叶使用无合成 SSS 的镂空不透明材质。
- **Porting Strategy** B/C。保留 `a670002` 的颜色归属（Angelica 不透明/镂空层仅写一次深度，不恢复原版地形颜色重绘）。`RemixSession#checkpointPrimaryTerrain` 仅在当帧已确认覆盖（`primaryTerrainCovered && target.equals(angelicaDepthOnlyTarget)`）时将 `hostTerrainDepthOnly` 传给 `TerrainComposite`；着色器仅在低分辨率 RTX 深度（`raySize < size`）下对已覆盖地形的镂空边缘放宽判定：射线落入更深处/天空时要求邻近射线命中同一宿主深度（`nearbyRayMatchesDepth`），射线命中更近前景时要求该深度属于邻近宿主地形预览（`hostPreviewMatches`），由此保留缺块留空与 IC2 宿主边框回退。清玻璃、染色玻璃与水面保留 `hitsAtOrBeyond` 前景遮挡保护。相邻 RTX 光线的取色条件见下节。草叶方面：`TerrainScene#prepareSurface` 保留 1.7.10 `RenderBlocks#drawCrossedSquares` 的正反双面四边形，避免单面提交裁掉 `minecraft:tallgrass`/`fern` 背面及与宿主镜像 UV 深度错位；`TerrainAtlas#foliageMaterial` 移除无顶点染色加权的合成中性灰 `MaterialInfoOpaqueSubsurfaceEXT`，解决逆光草叶呈灰白空壳的问题。
- **Required Differences** 1.7.10 仍保留实体、粒子、选框、手持物和未知透明层的宿主光栅保护，故 `TerrainComposite` 继续以 `terrainPreviewDepth/Color` 与 `beforeLate*` 隔离非地形像素，并保持 `traced <= 0.0` 对未写入预热帧、全分辨率前景命中及缺块留空的保护。1.7.10 的 `drawCrossedSquares` 已按正面/镜像背面分别输出反向绕序四边形，保留双面几何配合单面实例即可实现正反面无自相交且与 Angelica 深度严格一致，无需改全地形 `doubleSided`。
- **Tests** CPU：`test :renderer-core:test reobfJar --offline --no-daemon` 全部通过。离屏 OpenGL 4.5（RTX 5070）：`RenderOwnershipProbe` 全部 8 组 21 项（含全帧零深度预热）、4 组 21 项深度模式对抗用例（缺块防后景填充、清玻璃/染色玻璃/水面前景 RTX 命中保护、IC2 宿主镂空边框保护）及低分辨率缺块/树叶边缘/无关前景遮挡回归全部通过。RTX 5070 实机（GTNH 2.9.0 / Angelica 2.2.43 Compact / OpenGL / 1280×720）：原生与 DLSS Performance 均验证树叶白边显著收敛（DLSS Performance 异常白像素 3,314→333，-90%）、真实积雪保留、十字草正反两面贴图与群系染色（背面异常白像素 11,135→6 / 原生 46,204→1，深度匹配 99.76%）、前景箱子/石墙遮挡水与玻璃，以及 `F3+T` 重载期间缺块留空后恢复且无原版↔RTX 整屏跳变。证据目录：`D:\workmainGemini\rtx-remix-gtnh\.local\qa-foliage-ownership\`。

### 已覆盖的 Angelica 地形直接输出 RTX 颜色

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`，发行配对 `v0.1.1` / Runtime `a00da12a` / C API `0.16.1`，宿主 Angelica 2.2.43（`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`）。
- **Reference Files** NVIDIA `WorldRendererMixin#rtxremix$skipVanillaTerrainLayer` 按层交出颜色所有权，`MinecraftOpenGlGraphicsIntegration#compositeOutput` 经 `TextureOverlay#renderTextureOverlay` 输出重建后的 RTX 颜色。上游 `9fc4800b14898bbd926cceb323b0901eb3df15e0` 使用颜色 Alpha 跳过未输出的帧。 [上游地形入口](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/05f76125bc0b0d89ffc8075e6097640c5ebef5b6/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java#L498) · [上游输出](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/05f76125bc0b0d89ffc8075e6097640c5ebef5b6/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/gl/TextureOverlay.java#L64)
- **Porting Strategy** B/C，替代上一节由邻近射线重判不透明地形边缘的部分。`CeleritasTerrainCoverage#covers` 和 `ChunkManager#coversOpaque` 先核对当前可见不透明与镂空层的网格版本。`RemixSession#checkpointPrimaryTerrain` 只在覆盖成立且宿主只写深度时授予直接取色。随后 `TerrainComposite` 使用同一屏幕位置的完整 RTX 颜色，移除该路径逐像素匹配中心或邻近射线的要求。
- **Required Differences** 1.7.10 保留宿主天空和仅深度地形，以及现有深度与颜色快照来识别宿主叠层和透明层。未知不透明网格和 `HOST_CUTOUT` 仍使覆盖判定失败。水与玻璃在地形分支之前决定归属，未通过校验的前景透明不会交给不透明地形分支。保留本地零深度预热保护和地形雾，继承测试包的 Runtime 配对。
- **Tests** 发布构建与 184 项 JVM 测试通过。RTX 5070 的 `RenderOwnershipProbe` 新增原生和低分辨率深度上已覆盖镂空边缘的直接取色用例，旧 JAR 复现丢色。现有未知透明、遮挡、IC2 兼容叠层、天空和未输出帧检查通过。

#### 原版天空与 RTX 镂空边缘

- **Upstream Reference** 沿用上一节的 NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6` 与当前 Runtime 配对。`MinecraftOpenGlGraphicsIntegration#compositeOutput` 和 `TextureOverlay#renderTextureOverlay` 直接输出 RTX 颜色，宿主深度不决定 RTX 地形颜色覆盖。
- **Porting Strategy** B/C。河岸实机抓帧确认，宿主用远平面深度标记了部分 RTX 射线仍能命中地形的边缘像素。已确认当前层完整覆盖时，`TerrainComposite` 允许这些像素直接使用本位置的 RTX 颜色。保留水和玻璃的前景检查、宿主叠层快照检查与帧预热保护。
- **Required Differences** 1.7.10 的 `RemixSession#renderSky` 仍负责可见天空，包括不参与照明的体积云；两边均未命中地形时保留该天空。仅颜色接管，保留宿主深度。扩展使用同一张 RTX 深度，无新增绘制、复制或同步查询。待完全迁移可见天空和世界输出后，可取消该合成分界。
- **Tests** 低分辨率和原生深度的 `RenderOwnershipProbe` 覆盖宿主未写深度但 RTX 命中、两边均未命中、同深度颜色叠层和未输出帧。旧 JAR 在新增用例复现，新 JAR 全部通过。 [河岸实机对照](COMPATIBILITY.md#angelica-地形直接输出-rtx-颜色)

#### Angelica 部分区块就绪时的地形颜色

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`、发行配对 `v0.1.1` / Runtime `a00da12a` / C API `0.16.1`，宿主 Angelica 2.2.43（`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`）。
- **Reference Files** `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java#rtxremix$skipVanillaTerrainLayer` 和 `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/gl/MinecraftOpenGlGraphicsIntegration.java#compositeOutput`，沿用上一节的 RTX 世界取色路径。
- **Porting Strategy** B/C。复用 `CeleritasTerrainCoverage#covers` 与 `TerrainScene#coversOpaque`，在 `RemixSession#compositeOpaque` 对已经发布的场景重新核对可见区块网格版本。`SectionColorCoverage` 记录已就绪的 16³ 区块，`TerrainComposite` 从已存在的深度判断像素所在的区块，沿用完整覆盖时的 RTX 取色。已完整覆盖时直接走原快路径。
- **Required Differences** 1.7.10 仍保留宿主深度和透明、实体等叠层。主世界转头时，已就绪区块此前会随相邻区块一起恢复逐像素深度校验，在树冠露出宿主天空色。桥接只在部分区块就绪的帧上传一张 32 KiB 的区块表，复用同一次合成，无新增地形绘制或 GPU 读回。宿主叠层及物理透明先检查。待 RTX 拥有完整世界颜色和可见天空时，可去掉区块表。
- **Tests** 发布构建、185 项 JVM 测试和 RTX 5070 `RenderOwnershipProbe` 通过。新增用例覆盖相邻未就绪区块、低分辨率深度、宿主叠层与当帧预热。RTX 5070 主世界河岸转头实测记录了部分区块就绪帧。 [实机对照](COMPATIBILITY.md#angelica-地形直接输出-rtx-颜色)

### 低分辨率深度下的透明边缘取色

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`，发行配对 `v0.1.1`（`7d2ba9f18415a6b518b9824a3b8faa79da0d96ac`）、Runtime `a00da12a`、C API `0.16.1`。宿主为 Angelica 2.2.43（`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`）。
- **Reference Files** NVIDIA `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/gl/MinecraftOpenGlGraphicsIntegration.java#compositeOutput` 使用 RTX 的完整输出，`renderer-core/src/com/nvidia/rtxremix/minecraft/texture/BlockTextureManager.java#buildAtlasTransMaterialInfo` 提交原生透射。对照本地 `GeometryDepthMask` 的透明几何和 `TerrainComposite#recoverGlassEdge,visibleClearGlass,visiblePhysicalSurface,waterColor`。 [上游颜色输出](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/05f76125bc0b0d89ffc8075e6097640c5ebef5b6/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/gl/MinecraftOpenGlGraphicsIntegration.java#L93)
- **Porting Strategy** C。清玻璃和染色玻璃在中心光线命中更近的地形时，复用已有玻璃深度遮罩与宿主颜色、深度快照校验邻点。选中邻点必须属于同种透明层且深度接近，并且其 RTX 光线到达玻璃或后方。采样该邻点的颜色。水面沿用 `waterColor` 的有效同层邻点路径，移除只凭邻近宿主不透明深度便采用中心光线的分支。
- **Required Differences** 1.7.10 同帧保留宿主实体和特殊透明内容，需要验证透明像素归属后再写颜色。该邻点检查仅用于已证实完整覆盖的 Angelica 仅深度地形及更低分辨率的 RTX 深度，在宿主透明内容和遮挡已经参与判断后执行。物理透明层与兼容阶段仍有独立的归属检查。
- **Tests** 173 项 JVM 测试和 `reobfJar` 构建通过。RTX 5070 的 `RenderOwnershipProbe#verifyReducedPhysicalEdges` 覆盖水、染色玻璃及清玻璃，分别核对前景命中、有效邻点、不同透明层、中心或邻点上的未知透明与晚期颜色叠层。宿主写深度与不写深度两种模式共 42 个组合通过。新增探针在 `cf5ae27` 上复现错误。实机覆盖见开发进度。

### Angelica 透明层的颜色归属

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`，发行配对 `v0.1.1`（`7d2ba9f18415a6b518b9824a3b8faa79da0d96ac`）、Runtime `a00da12a`、C API `0.16.1`。Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，Celeritas 2.5.14-GTNH。
- **Reference Files** NVIDIA `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java#rtxremix$skipVanillaTerrainLayer,rtxremix$isVanillaTerrainLayer` 在 RTX 绘制世界时取消包括透明层在内的原版地形绘制。该版本层的 `gl/MinecraftOpenGlGraphicsIntegration.java#compositeOutput` 向宿主输出 RTX 颜色，再绘制保留的宿主叠层。Angelica `src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer.java#drawChunkLayer` 提供正在使用的地形 pass。 [上游世界渲染入口](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/05f76125bc0b0d89ffc8075e6097640c5ebef5b6/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java#L498)
- **Porting Strategy** C。实验开关 `-Drtxremix.gtnh.angelicaTranslucentDepthOnly=true`。在透明层调用前，`CeleritasTerrainCoverage#translucentDraw` 取得该 pass 的区块版本，`ChunkManager#ownsTranslucentColor` 确认每个区块都有应绘制的原生水或玻璃、深度几何及当前版本。宿主回退几何、禁用的材料和未就绪区块均保留现有兼容路径。
- **Required Differences** 1.7.10 同帧仍以宿主深度遮挡特殊内容。透明层读取当前目标已保存的不透明层深度快照，保留同一次透明层调用的深度写入，使用 GLSM 保存和恢复颜色掩码。合成复用透明层前后的已有快照验证深度及后续绘制，无需额外绘制或读取 GPU 像素。待 RTX 和宿主叠层可直接交换深度时，再按上游取消这次宿主深度绘制。
- **Tests** Gradle 单测和发布构建通过。CPU 用例覆盖混合宿主透明物、过时版本、错误宿主身份、空层及禁用材质。RTX 5070 OpenGL 探针验证宿主只写深度时，水、染色和清玻璃可取得已验证的相邻颜色，并保留遮挡与晚期叠层。GTNH 2.9.0 Compact 实机对照确认资源重载后恢复仅深度路径，以及加入传送门后的回退。 [实机验收](COMPATIBILITY.md#angelica-透明层仅写深度)

#### 仅深度透明层复用颜色快照

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`，发行配对 `v0.1.1`（`7d2ba9f18415a6b518b9824a3b8faa79da0d96ac`）、Runtime `a00da12a`、C API `0.16.1`。Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。
- **Reference Files** NVIDIA `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/gl/MinecraftOpenGlGraphicsIntegration.java#compositeOutput,copyHostFramebuffer` 分别输出 RTX 与附加宿主绘制、按最终呈现需求复制宿主帧缓冲。NVIDIA `WorldRendererMixin#rtxremix$skipVanillaTerrainLayer` 已停止原版透明层绘制。 [官方 OpenGL 集成](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/05f76125bc0b0d89ffc8075e6097640c5ebef5b6/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/gl/MinecraftOpenGlGraphicsIntegration.java#L93)
- **Porting Strategy** C。透明地形已经确认归 RTX 且宿主禁用颜色写入时，`TerrainComposite#captureDeferredTranslucency` 只保存绘制后的深度。着色器的前后两处颜色读取使用同一份绘制前快照，继续检查最后绘制的实体、粒子和手持物。
- **Required Differences** 1.7.10 的宿主叠层仍需要透明层前后的深度。透明层有宿主颜色时，保留两份不同的颜色快照，供水和玻璃与未知透明内容共存。
- **Tests** 173 项 JVM 测试和发布构建通过。RTX 5070 OpenGL 探针在 `GL_READ_BUFFER=GL_NONE` 下完成仅深度快照，覆盖水、染色玻璃、清玻璃、相邻低分辨率光线及随后绘制的内容。 [实机验收](COMPATIBILITY.md#angelica-透明层仅写深度)

#### Pass 1 工业玻璃的全透明像素

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`，发行配对 `v0.1.1`（`7d2ba9f18415a6b518b9824a3b8faa79da0d96ac`）、Runtime `a00da12a`、C API `0.16.1`。Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。
- **Reference Files** NVIDIA `renderer-core/src/com/nvidia/rtxremix/minecraft/texture/BlockTextureManager.java#createAtlasGlassMaterial` 使用图集 Alpha 控制漫反射表层，保留透明像素的原生折射。`WorldRendererMixin#rtxremix$skipVanillaTerrainLayer` 直接交给 RTX 整层输出。 [上游清玻璃材质](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/05f76125bc0b0d89ffc8075e6097640c5ebef5b6/renderer-core/src/com/nvidia/rtxremix/minecraft/texture/BlockTextureManager.java#L620)
- **Porting Strategy** C。GTNH 的 `TerrainComposite#visiblePhysicalSurface` 接受原生透明几何已覆盖的玻璃像素，即使 Angelica 在该处没有写入颜色及深度。仍要求玻璃位于已验证的宿主背景前方，且 RTX 光线到达玻璃或后方。
- **Required Differences** Celeritas 会裁掉宿主全透明像素，旧版合成仍保留实体、粒子和未支持透明物。以原生玻璃几何、宿主前后颜色和深度以及最终遮挡为证，保持水面的深度检查。旧构建的实机代表像素中，玻璃深度为 3.80 格，宿主在 Pass 1 前后深度均为 4.57 格，RTX 光线透过玻璃到达 4.82 格。原合成拒绝该像素，保留了背景色。
- **Tests** 173 项 JVM 测试、发布构建和 RTX 5070 离屏探针通过。新增回归覆盖透明像素无宿主写入、水、未知透明层和晚期颜色叠层。旧构建 `e607f05` 在同一探针的玻璃用例失败。RTX 5070 Compact、DLSS Performance 同机位截图确认顶面及正面恢复折射。 [实机验收](COMPATIBILITY.md#angelica-透明层仅写深度)

### 区块网格发布校验

- **Upstream Reference** NVIDIA Minecraft `d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8`，发行配对 `v0.1.1`（`7d2ba9f18415a6b518b9824a3b8faa79da0d96ac`）、Runtime `a00da12a`、C API `0.16.1`。宿主对照为 Angelica `2.2.43`（`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`）。
- **Reference Files** NVIDIA `renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/ColumnPublicationOrchestrator.java#installReadyMeshes,isStale` 对照场景世代、区块列身份和构建版本再安装网格。上游 `ColumnPublicationOrchestratorTest#staleResultRequiresExactOwnerGenerationAndEpochAcrossReload` 覆盖这些条件。 [上游源码](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/ColumnPublicationOrchestrator.java#L310)
- **Porting Strategy** B。GTNH `ChunkManager#update` 将当前采集快照的身份交给 `TerrainSectionStore#publish`，在原生上传完成后、替换正式场景网格和通知光源使用者之前，复查 `SectionCapture#isCurrent`、区块生命周期和场景世代。已被同位置的新采集取代的结果直接释放。
- **Required Differences** 上游在异步区块列结果和分帧安装之间验证构建世代。GTNH 从 Forge 或 Celeritas 捕获单个区块段，渲染线程经过宿主回调上传后才可发布，因此使用现有待上传快照作为身份。复用原有网格和深度销毁顺序。
- **Tests** `RendererSceneTest#chunksDiscardAnUploadSupersededByANewerSnapshotBeforePublication` 经真实的公共区块发布入口，模拟同一区块在上传回调中收到更新的快照。旧行为先发布旧网格再发布新网格，修复后只发布新网格且释放前一个未发布结果。原有资源重载及区块退役测试继续覆盖不同场景世代。

以下候选对应本次审计的快照。涉及重复光照或与其共用的渲染路径时，待 RTX 5070 电脑上的本地修复同步后，按最新实现核对差异和实际需求。

- **就绪帧与宿主输出。** 官方 #111 在交回 GL 帧后清零 Alpha，跳过未写入的共享图像，适用于排查 Runtime 尚未产生画面时的旧帧残留。如需移植，核对 `TerrainComposite` 的颜色及深度出口、GLSM 写掩码，以及 Native Present 的成品帧回拷。上游验收参考 `TextureOverlayShaderTest`、`RainRefractionShaderTest`，旧窗口与 JNI 交界可参考 `v0.1.1` 的 `LegacyGlInterop.java` 与 `ForgeRenderer.java#presentFrame`。
- **构建期的透明和不透明归属。** NVIDIA `SectionBuildCapture` 的数据流可用于评估 Forge 与 Angelica 如何保留材料语义和版本。对照水、清玻璃、染色玻璃、工业玻璃、未知透明和实体遮挡，并比较清玻璃漫反射表层的边框行为。
- **世界场景提交。** 上游帧末入口可用于评估已确认覆盖的地形、实体、TESR 和第一人称如何交出颜色所有权。验收参考 Forge 与 Angelica Compact、Vanilla-like 矩阵，包括宿主 HUD 和特殊效果、资源重载、区块及维度切换、Native Present 及 DLSS/RR/FG。

审计以基线的 162 项 JVM 测试和既有 [RTX 5070 及离屏记录](COMPATIBILITY.md) 为验证参考。文档中的替换机会尚未作为代码提交，须按 [AGENTS.md](AGENTS.md) 重新核对变更、由另一方交叉审查并记录测试。

### Angelica / Celeritas 视锥外与遮挡区块补采

- **Upstream Reference** NVIDIA Minecraft `d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8`（`ColumnPublicationOrchestrator#submitDirtyBuilds` 的已加载脏区与距离优先策略）；Angelica `2.2.43`（`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`）；Celeritas `2.5.14-GTNH`（`6b4f28a7b71a2048cd59c609b32b0131470d9329`）。
- **Reference Files** Celeritas `RenderSectionManager#updateChunks,submitRebuildTasks,rebuildListHasUpdates,isSectionVisible`、`VisibleChunkCollector#visit`、`ChunkJobCollector#canOffer`、`ChunkBuilder#scheduleTask`、`ChunkJobQueue` 的优先级队列；GTNH `CeleritasOffFrustumScheduler.java`、`CeleritasOffFrustumMixin.java`、`RemixClient#wantsOffFrustumTerrainCapture`、`RemixAngelicaLoader.java`。
- **Porting Strategy** B（最小差异移植）。仅在 `-Drtxremix.gtnh.celeritasOffFrustumTerrain=true` 时由 `RemixAngelicaLoader` 挂载 `CeleritasOffFrustumMixin`，并在主场景（`PRIMARY_SCENE`）、有效 RTX 采集、非 reload pending、非 shadow pass、非 `updateImmediately` 及 `canCheckpointWorldRaster()` 成立时启用。仅查询 `sectionByPosition` 已加载且 `!isSectionVisible(x,y,z)` 的近处区块，按共享 `maxQueuePerFrame` 与旋转 cursor 补进 stock `REBUILD`/`INITIAL_BUILD` 队列，复用同一 `deferredRebuilds` collector 与 stock `submitRebuildTasks`（含空队列跳过 `rebuildListHasUpdates` 提前返回的场景），输出继续走 stock `filterChunkBuildResults`、`uploadMeshes` 与 `RemixClient#capture`。
- **Required Differences** NVIDIA 直接发布 RTX 区块几何。GTNH 复用 Celeritas 的 GPU 上传入口采集结果，区块加载、版本、取消、透明排序和宿主绘制仍走 Celeritas。补采任务进入同一工作队列，按低于宿主任务的优先级分区，各分区内保留距离顺序。实验开关默认关闭。
- **Tests** GTNH 2.9.0 依赖离线构建和 169 项 JVM 测试通过，包含 `CeleritasOffFrustumSchedulerTest` 的 7 项调度回归。以 Angelica 2.2.43 发行 JAR 核对调度入口及队列优先级。Mixin 游戏内加载、镜后及墙后反射、阴影、Compact/Vanilla-like、转头、资源重载、维度切换与帧时间留待 RTX 5070 验收。
### BuildCraft 原油体积（B，旧版流体适配）

- **Upstream Reference** NVIDIA Minecraft [`05f76125bc0b0d89ffc8075e6097640c5ebef5b6`](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/commit/05f76125bc0b0d89ffc8075e6097640c5ebef5b6)，发行配对 `v0.1.1` / Runtime `a00da12a` / C API 0.16.1。公开 Runtime [`39bf13bf8ffe4305142dd84351f23ade8f7d8c07`](https://github.com/NVIDIAGameWorks/dxvk-remix/commit/39bf13bf8ffe4305142dd84351f23ade8f7d8c07) 对照 `rtx_materials.h` 中体积透射距离的编码。宿主对照 Angelica 2.2.43 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`、Forge 1.7.10 `9274e4fe435cb415099a8216c1b42235f185443e` 及 GTNH 2.9.0 的 BuildCraft 7.1.65 [`b711905ffce9867fa1c3d2e6154d95de6597f732`](https://github.com/GTNewHorizons/BuildCraft/commit/b711905ffce9867fa1c3d2e6154d95de6597f732)。
- **Reference Files** NVIDIA `SectionBuildCapture#renderFluid`、`BlockQuadEmitter#emitFluidQuads` 从建造视图取流体语义、静态与流动图块和邻格状态，生成朝外的边界。`BlockTextureManager#buildAtlasTransMaterialInfo,buildWaterMaterials` 通过原生扩展设置光学属性。Forge `BlockFluidBase#getRenderBlockPass,getRenderType` 和 `RenderBlockFluid#renderWorldBlock` 提供 1.7.10 的实际几何。BuildCraft `BuildCraftEnergy#preInit` 注册原油方块，`BlockBuildCraftFluid#getIcon,registerBlockIcons` 提供两种图块。 [NVIDIA 流体采集](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/05f76125bc0b0d89ffc8075e6097640c5ebef5b6/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/terrain/capture/BlockQuadEmitter.java#L602) · [Forge 流体绘制](https://github.com/MinecraftForge/MinecraftForge/blob/9274e4fe435cb415099a8216c1b42235f185443e/src/main/java/net/minecraftforge/fluids/RenderBlockFluid.java#L79)
- **Porting Strategy** 最小差异适配。Forge 利用 Tessellator 的逐方块范围，Angelica 复用 `drawBlock` 和 `finalizeSection` 捕获的网格版本、逐面来源、图块及邻格快照。两个入口共用 `TerrainOptics`、`TerrainScene`、`TerrainAtlas` 和现有原生体积材质上传。上传前去掉宿主对顶部和侧面发出的反向光栅四边形，保留流动坡度和朝外的底面。
- **Required Differences** Forge 的 `FluidRegistry` 名称可由其他模组抢先注册，因此同时验证实际方块类、渲染 ID、渲染层及正密度。1.7.10 复用宿主几何和图集 UV。默认光学参数使用常量透射和吸收，BuildCraft 原油 PNG 的 244/255 alpha 是宿主混合值。原油与水各有独立介质身份，和玻璃共用物理透明通路的遮挡及回退。原版 `BlockLiquid#shouldSideBeRendered` 会剔除同属 `Material.water` 的原油接触面，直接相接的原油先保留宿主绘制。
- **Tests** 见 [原油兼容记录](COMPATIBILITY.md#buildcraft-原油实验)。

### BuildCraft 原油光学外观（B，固定 C API 0.16.1 介质调优）

- **Upstream Reference** NVIDIA Minecraft `v0.1.1`（`7d2ba9f18415a6b518b9824a3b8faa79da0d96ac`）与 `main`（`d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8`），固定 C API `0.16.1` / Runtime `a00da12a`；公开 `dxvk-remix` `main`（`0f4d2788af8667965f3c417c3d79846e632cb53e`）用于对照透明材质打包与着色行为；BuildCraft `7.1.65`（`b711905ffce9867fa1c3d2e6154d95de6597f732`）。
- **Reference Files** 发行配对 `rtxremix-java/native/include/remix_c.h#remixapi_MaterialInfoTranslucentEXT` 与 `remixbridge.cpp#Java_com_nvidia_rtxremix_RemixBridge_allocTranslucentExt`、Java facade `MaterialInfoTranslucentEXT`；`dxvk-remix` `rtx_material_data.h#LIST_TRANSLUCENT_MATERIAL_CONSTANTS`、`rtx_materials.h#RtTranslucentSurfaceMaterial::writeGPUData,updateCachedData`、`translucent_surface_material.slangh#translucentSurfaceMaterialEvalVolumeTransmittance`、`translucent_surface_material_interaction.slangh#translucentSurfaceMaterialInteractionGetLobeInformation,translucentSurfaceMaterialInteractionCalcPSRReflectionSample`、`visibility.slangh`（厚体积 NEE 不做透射衰减）；本地 `TranslucentMaterialProfile#CRUDE_OIL_IOR,toMaterialInfo,beerLambert,fresnelDielectric`、`TranslucentMaterialRegistry.Builder#registerBuiltIns`、`TerrainAtlas#createGlassMaterial`、`TerrainOptics#volumeProfile`。
- **Porting Strategy** B（最小参数与常量适配）。保持现有 Minecraft 流体几何、`TerrainAtlas` 体积上传通道、`WaterMaterial` / `WaterWaveNormals` 水面与玻璃默认参数及 `TranslucentMaterialConfig` 用户覆写机制不变。将 `gtnh:buildcraft_oil` 默认参数从 `IOR 1.46`、`RGB 0.22/0.16/0.10`、测量距离 `0.65` 调优为重质原油 `IOR 1.55`（`TranslucentMaterialProfile.CRUDE_OIL_IOR`）、常量透射 `RGB 0.02/0.016/0.012`、测量距离 `0.12` 方块，并保持 `sampleAtlasTransmittance=false`、`sampleAtlasNormal=false`（平坦几何法线）、`useDiffuseLayer=false`。
- **Required Differences** 固定 C API `0.16.1` 的 `remixapi_MaterialInfoTranslucentEXT` 无独立粗糙度字段，透明表面始终为狄拉克镜面反射；为获得清晰的灯具与环境反射轮廓，原油不套用 `WaterWaveNormals` 高频波纹法线，而是保持平坦几何法线并通过提高单程 Beer-Lambert 吸收系数（$\sigma \approx 32.6/34.5/36.9\ \text{block}^{-1}$）补偿厚体积 NEE 阴影未衰减造成的底面亮光透出，同时各通道保持在 `>= 0.012`（远高于 fp16 次正规数并避免 `log(0)`）。
- **Tests** 离线 JVM 187 项全部通过（主模块 106，Renderer Core 81），新增 `TranslucentMaterialProfileTest`、`TranslucentMaterialRegistryTest` 与 `TerrainOpticsTest` 回归覆盖默认参数、Beer-Lambert 浅/深油衰减、菲涅尔反射曲线、平坦法线封送及用户配置覆写。RTX 5070 实机浅油/深油/上方白灯/直视与掠视角对照清单见 [原油兼容记录](COMPATIBILITY.md#buildcraft-原油实验)。
