# 上游源码映射与差异审计

## 2027-01-02 · 7b73527 独立复核

### Upstream Reference / Reference Files

- NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`，C API 0.19.0、实测 runtime remix-main+2555bbc3。renderer-core/src/com/nvidia/rtxremix 下 minecraft/texture/BlockTextureManager.buildAtlasSSS、AtlasAnimationForwarder、minecraft/terrain/BlockMeshBuilder、core/terrain/TerrainMaterialSet、minecraft/entity/RemixEntitySubmitter.endFrame 和 invalidateMaterialTexture。
- NVIDIAGameWorks/dxvk-remix `fd5615daa85c9710af4ceeeadaba1296958ce308` 为公开参考，src/dxvk/rtx_render/rtx_spatially_hashed_radiance_cache.h 的 queryForThinOpaquePrimaryView、shaders/rtx/pass/sharc/sharc_integrator_utilities.slangh 的 queryThinOpaquePrimaryRadiance。空间缓存可影响薄材质，配对二进制的具体历史行为尚未独立证实。
- GTNewHorizons/Angelica `dc59b57c7d7c4754f143da9f02713de65c066972` 的 rendering/celeritas/AngelicaChunkBuilderMeshingTask、celeritas/features/textures/MixinTextureMap 的 assignGutters、features/mipmaps/MixinTextureAtlasSprite 的 uploadPaddedFrame、utils/SpritePadding.uploadPadded。GTNewHorizons/GT5-Unofficial `ce34dd2936a93ef72e6e333b15e5cbf5508215d8` 的 gregtech/api/render/RenderOverlay.set、common/render/GTRenderedTexture 与 shader/ShaderHandle.use、uploadModel。
- GTNewHorizons/GTNHLib `3dc140a3503520a555db0fb6fb03620ed604caea` 的 client/renderer/vao/IndexedVAO.draw 和 IndexBuffer。GTNewHorizons/VendingMachine `d8c97f250a97609e653c4330ec5a465ebc718ff5` 的 blocks/MTEVendingMachine.getTexture、api/enums/Textures、util/OverlayHelper.setVMOverlay。GTNewHorizons/SimpleSkinBackport `a28893417b2c4a341fb6255a93937b9272699b07` 的 client/SkinLayers.draw、render。Nxer/Twist-Space-Technology-Mod `4ef8b496ce7c59f7d5ccaf3edd5c01550a9e36b9` 的 client/render/MiracleTopRenderer。

### Porting Strategy / Required Differences

B 类沿用上游图集、材质和资源释放顺序。C 类适配旧版压缩顶点、物品裁切深度和动画覆盖，无法证实覆盖时保留宿主回退。E 类处理 GT 目标格跨段、GTNHLib 自定义索引与动态着色、原版草自动散射。待宿主提供等效分层、深度、原生网格及材质信息后移除对应适配。后续售货机专用拼接是实验，尚未解决带边框上传，不能据此关闭问题。

### Tests

组合构建 JVM 245 + 440 全通过，reobfJar 成功。一次隔离客户端共十张图，夜草远近未见大面积黄亮，售货机三张仍有空洞。未复验用户原存档或 TST/GTNL 大型基地，未测性能。

> [本地七轮优化记录](LOCAL_2555BBC3.md)  ·  上游版本、复用范围和适配差异。

## 2027-01-02 P0-3 机器区段与动态模型同帧局部深度修复（`gemini/p0-mixed-depth-repair`）

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`（发行接口基线 `bf4d8711020e01953bed13fa0eb13122ae79190e`、Runtime `2555bbc3`、C API `0.19.0`）；GTNewHorizons/Angelica `dc59b57c7d7c4754f143da9f02713de65c066972`。本地基线：`origin/codex/gtnh-rtx-remix` `8d84d67a4aaf424b3c1f4fd10c29a4ee1cfab7d9`。
- **Reference Files**　上游 `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/RemixRenderer.java` 与 `renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/ChunkManager.java`（1.21.1 采用完整场景替换，不存在 1.7.10 宿主 OpenGL 几何深度遮罩层）；本地 `src/main/java/com/nvidia/rtxremix/gtnh/client/{GeometryDepthMask,ShapeDepthDamage,ShapeDepthRegion,RemixSession}.java`、`src/test/java/com/nvidia/rtxremix/gtnh/client/GeometryDepthMaskTest.java`、`tools/fixtures/RenderOwnershipProbe.java`。
- **Porting Strategy**　C 类（1.7.10 深度遮罩增量优化，直接复用既有基础设施）：
  1. 在 `GeometryDepthMask.renderShapes` 新增默认关闭的实验开关 `-Drtxremix.gtnh.mixedShapeDepthRepair=true`（同时受 `partialShapeDepth`、`reuseSectionDepthMasks`、`reuseShapeDepthMasks` 约束），复用现有 `includeChanges`、`ShapeBatch.collectPartial`、`ShapeDepthDamage`（最多 4 个分离矩形清除 + 单次合并重放）、`collectPartialSections` 与 `renderShapeLayer`，将同帧变化的机器区段旧/新包围盒与动态模型旧/新包围盒合入同一份 `ShapeDepthDamage`，清零脏区后按原顺序对所有潜在遮挡者各重放一次（跨多个脏区的静止模型不重复提交）。
  2. 混合局部修复成功返回后同步更新两份快照（`recordSectionLayer` 与 `cachedShapes.replaceChanged`），任一步返回 `0` 或抛错则立即 `invalidateCache()`，绝不留存半更新缓存；同时在 `RemixSession.status()` 补充混合修复计数（非零时显示）。
  3. 安全守卫与缓存身份不放松：继续保留最小可见对象数 `>= 32`、变化数上限 `<= 16`、清除面积 `<= 1/4` 与重放比例 `<= total / 2`；按对象身份与包围盒校验命中，永不按 GL 缓冲编号单独命中缓存；在 `includeChanges`（`recycledStandaloneBuffer`）与 `ShapeBatch.collectPartial`（`ShapeDraw.recycledBuffer`，覆盖同槽与跨槽）保守回退被复用的非分页/重命名 GL 缓冲句柄，同时放行 `SectionDepthBuffers.Page` 分页多绘制替换与不同缓冲句柄替换；保留无界/非有限变化的整帧回退与未变化无界对象的保守重放。
- **Required Differences**　上游 1.21.1 无需宿主 OpenGL 机器/实体深度遮罩；本改动严格限定在 GTNH 1.7.10 `GeometryDepthMask` 层，不修改画质、灯光、反弹次数、分辨率、合成策略或默认开关，也不引入售货机/夜草等其他分支改动。当 1.7.10 宿主深度遮罩层被全原生场景取代后可整体移除。
- **Tests**　JDK 25 离线 `:renderer-core:test :test :reobfJar` 共 658 项全通过（`renderer-core` 228 + root 430，含 4 项新增 `GeometryDepthMaskTest` 边界单测）；RTX 5070（`4.5.0 NVIDIA 621.24`）离屏 `MixedDepthBaseline` 与全量 `RenderOwnershipProbe`（Core 4.5 与 Compatibility 4.5 双配置，含 `verifyMixedSectionAndModelDepthRepair` 与 4 开关组合校验）全项通过且逐像素深度 `mismatch=-1`（详数见 [BENCHMARKS.md](BENCHMARKS.md#2027-01-02-p0-3-机器区段与动态模型同帧局部深度修复离屏验证)）。本轮未启动游戏，实机基地与帧率尚未验证。

## 2027-01-01 P0 深度复用、视觉选项和 GTSWN 缓存集成

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行接口基线 `bf4d8711020e01953bed13fa0eb13122ae79190e`，本地 Runtime `2555bbc3` 和 C API `0.19.0`。另核对 NVIDIAGameWorks/dxvk-remix `fd5615daa85c9710af4ceeeadaba1296958ce308`、GTNewHorizons/Angelica `dc59b57c7d7c4754f143da9f02713de65c066972` 和 CuteEthanLeo/rtx-remix-minecraft-ce `29722259c0629461bb63a9aaf8b825af46df2c0e`。
- **Reference Files**　NVIDIA `renderer-core/src/com/nvidia/rtxremix/` 下的 `core/JoinBurstHold.begin/onFrame`、`minecraft/terrain/PacedUnloadQueue.enqueue/drain`、`minecraft/logic/ConfLayerDriver.acquireAll`、`minecraft/asset/RemixMesh.doDestroy` 和 `minecraft/entity/RemixEntitySubmitter.endFrame`。对照 1.21.1 `weather/RemixWeatherRenderer.capture/renderDeferredDraws`、`benchmark/BenchmarkController.onFrameEnd` 和 Angelica `mcpatcherforge/renderpass/MixinEntityRenderer`。CE `src/main/java/com/nvidia/rtxremix/minecraft/` 下的 `texture/AutoPbr.surface`、`settings/CameraEffectsSettings.apply/onFrame`、`settings/VolumetricQualitySettings.apply` 及 `profiling/FrameTimeHistogram.percentileMillis` 提供视觉设置与采样参考。
- **Porting Strategy**　B 类适配将卸载队列接到 `TerrainSectionStore`，出队时复核区段是否仍已失效，防止清理同坐标的新对象。按 1.7.10 群系名与维度选择配置。CE 的曝光、体积雾和帧时间算法复用现有本地设置、`presentFrame` 与相机路线。保留原生 PBR 贴图优先级。P0 各路径的输入和回退见本文末尾对应提交。
- **Required Differences**　E 类 GTSWN 节点来自 GTNH 特有的事件和粒子回调。配对接口 `RemixAPI.sceneInstanceAdd/Remove`、`rtxremix-java/native/remixbridge.cpp` 与 `include/remix_c.h` 支持可撤销实例，直接绘制的网格无法在同批后续失败时撤回。缓存只保留网格，命中后仍走 `GtswnBatchCommitter.commitBatch`。在单一原生渲染路径可覆盖这些回调前保留宿主回退。C 类近场雨雪补充受光粒子，保留宿主降水、雪和雨折射，自定义天气与立体模式禁用补充层。公开 Runtime `src/dxvk/rtx_render/rtx_postFx.h` 将运动模糊、暗角、色差置于同一个父开关，`rtx_global_volumetrics.h` 定义雾网格与采样选项。按配对 DLL 可见的配置名和既有接口适配，实机生效情况仍需复测。
- **Tests**　`e6349a8`、`9f4bbb7`、`5ddbeaa` 集成后通过 654 项 JVM 测试和 `reobfJar`。场景图像、显存及 P95/P99 没有新的实机测量。

## 2027-01-01 上游 #172 块图集纹理持久化与重载显存优化（`gemini/atlas-reload-172`）

- **Upstream Reference** NVIDIA `rtx-remix-minecraft` PR #172（`aca09afafe4e779d940c80fcac97d4b5daa51996`，*Stop GPU memory growing on every resource reload (#172)*）；明确区分并排除后续 PR #173（`e5a631c5f42a6a4aa93e066a0a2f713827ea81b0`，分阶段降堆内存的 `BlockAtlasTextures` 不在本轮范围内）。本地独立基线：`51d6cde78b11160e087014ee490f89795361c953`（不依赖 GTSWN 分支或 Codex P0 分支）。
- **Reference Files**
  - 上游：`renderer-core/src/com/nvidia/rtxremix/minecraft/texture/PersistentTextures.java`、`OctahedralNormals.java`、`BlockTextureManager.java`、`renderer-core/test/com/nvidia/rtxremix/minecraft/texture/{PersistentTexturesTest,BlockTextureManagerAtlasLifetimeTest}.java`；本地原生桥契约核对：`rtxremix-java/native/remixbridge.cpp#Java_com_nvidia_rtxremix_RemixBridge_updateTextureFromMemory`。
  - 本地：`renderer-core/src/com/nvidia/rtxremix/core/{PersistentTextures,RemixTextureStore,RendererScene}.java`、`src/main/java/com/nvidia/rtxremix/gtnh/terrain/{TerrainScene,TerrainAtlas,AtlasMaterials,AtlasAnimations}.java`、`renderer-core/test/com/nvidia/rtxremix/core/PersistentTexturesTest.java`、`src/test/java/com/nvidia/rtxremix/gtnh/terrain/{AtlasAnimationsTest,ItemAtlasPbrTest}.java`。
- **Porting Strategy** B 类（按官方逻辑最小适配，范围严格限定为**块图集 8 通道**）：
  1. 在 `renderer-core` 移植 `PersistentTextures`，保留上游命名槽位（`atlas_albedo`、`atlas_normal`、`atlas_height`、`atlas_roughness`、`atlas_metallic`、`atlas_emissive`、`atlas_sss`、`atlas_sss_albedo`）的就地整图 `updateTextureFromMemory` 覆盖、`NORMAL_DX`/`NORMAL_OGL` 禁覆写规则、尺寸/格式/用途变更或覆写异常时安全回退新建、`releaseUnclaimed()` 释放本次重载不再上传的通道以及 `destroyAll()` 终态释放语义。
  2. `TerrainAtlas` 与 `AtlasMaterials`（仅块图集构造路径）在 `releaseAtlas()` / `close()` 时先失效动画并关闭全部地形材质，仅解除本地句柄引用而不销毁持久化块图集纹理；下一帧重建图集时复用现有槽位就地更新。
  3. 完整保留 GTNH 既有的 `OctahedralNormal`（`RG8_UNORM + NORMAL_OTH`，可直接就地覆写且无需额外转换）、LabPBR 动画、AutoPBR、Angelica（`RGBA8_UNORM`）与 Forge（`RGBA8_SRGB`）格式差异、mip 级别选择与 `>8192` 2x 降采样回退；**严格隔离** `AtlasMaterials.loadItems` / `loadHand` / `buildHand`（`persistentTextures == null`，保持原创建与关闭即销毁路径），不触碰实体、手持物、粒子、天空、GTSWN、P0 合成与 Runtime。
- **Required Differences**
  1. **逐场景所有权与四态生命周期区分（无全局静态状态）**：GTNH 将 `PersistentTextures` 挂在 `RendererScene` 实例（`scene.blockAtlasTextures()`）上，按上游 `BlockTextureManager.cleanup(false)` vs `cleanup(true)` 精确区分四种生命周期：
     - **普通换世界**（`RendererScene.clearWorld(host, false)`）：保留 `TerrainAtlas`、地形材质与持久化块图集句柄；
     - **资源重载**（`RendererScene.reloadResources(host)`，`F3+T` / 换包 / 切换 AutoPBR）：解除实体与地形材质绑定但保留持久化槽位，供下一帧就地 `updateTextureFromMemory` 覆写；
     - **显式停用**（`/rtxremix off` → `RemixClient.disable()` → `RemixSession.suspend()` → `RendererScene.clearWorld(host, true)`）：等旧帧、实体、地形网格、材质与动画全部解绑后，调用 `PersistentTextures.releaseUnreferenced()` 释放无活引用的块图集句柄并保留设备与会话（避免关停 RTX 切回 Iris 后仍长期占用上一套块图集；不在共享的 `releaseAtlas` 或 `reloadTerrain` 中无条件销毁，且若某句柄仍有活引用则不提前销毁，转入 `retiredHandles` 待引用归零后再释放；重复停用与重新开启安全）；
     - **最终关闭**（`RendererScene.close(host)`）：在 `closeTerrain` / `closeTerrainHostResources` 之后、`closeTextures` 之前执行 `destroyAll()`，保证每个纹理句柄恰好释放一次。
  2. **原始 SPDX/版权声明**：按 `AGENTS.md` 在移植自 NVIDIA PR #172 的 `PersistentTextures.java` 与 `PersistentTexturesTest.java` 保留原始 `SPDX-FileCopyrightText` / `Apache-2.0` 版权声明。
  3. **零额外整图堆拷贝**：上游 `PersistentTextures` 接收 `byte[]` 再经 `DirectBufferPool` 复制；GTNH 的 `TerrainAtlas` 与 `AtlasMaterials.Channels` 已直接输出 `MemoryUtil` 离堆直连 `ByteBuffer`，`PersistentTextures.SceneUploader` 直接以 `rowPitch = width * bytesPerPixel(format)`（`RGBA8*=4`、`RG8=2`、`R8=1`，与 `remixbridge.cpp` 完全一致）送入 `updateTextureFromMemory`，不增加整图 `byte[]` 堆拷贝。
  4. **显式引用计数与安全退役**：为 `RemixTextureStore` 增加 `isLive(long)` 与 `referenceCount(long)`。仅当句柄有效、尺寸/格式/用途匹配、非 `NORMAL_DX`/`NORMAL_OGL` 且 `referenceCount(handle) == 0` 时才允许就地覆写；若仍有活引用，拒绝就地覆写并记录告警，新建替换纹理且将旧句柄移入 `retiredHandles`，待引用归零后在 `drainRetired()` / `releaseUnclaimed()` / `releaseUnreferenced()` / `destroyAll()` 中安全销毁，避免触发 `IllegalStateException` 或覆盖在用纹理。
  5. **重载事务与未认领槽位释放时机**：新增 `beginReload()` / `abortReload()`。仅在 `TerrainAtlas.acquire` 完成所有块图集通道上传、`solid`/`cutout` 材质创建及 `AtlasAnimations.bind` 之后才调用 `releaseUnclaimed()` 销毁消失的通道；若中途任意步骤失败，`catch` 先关闭 `TerrainAtlas` 释放部分材质引用再调用 `abortReload()` 销毁本次失败新建槽位并清零旧槽位认领标记，确保不留可见半套新旧通道或脏认领状态；对 `>8192` 降采样探测失败保留已有降采样槽位以便 2x 回退时就地复用。
  6. **同句柄跨重载动画补丁隔离**：`AtlasAnimations` 增加单调 `bindGeneration` 并在 `invalidate()` 完整清零尺寸、绑定状态与 `lastUploaded` 缓存，防止就地复用相同纹理句柄后旧动画补丁串入或误把重载后首帧当作重复帧跳过。
- **Tests**
  - 集成版本 `a0e1b66` 使用 JDK 25 和 GTNH 2.9.3 依赖通过 `:renderer-core:test` 与 `:test`，共 638 项。未运行离屏探针或游戏。
  - **新增/更新单测（已通过）**：`PersistentTexturesTest`（连续重载就地覆写、通道消失与恢复、尺寸/格式/用途变更、`NORMAL_DX`/`NORMAL_OGL` 禁覆写与 `NORMAL_OTH` 覆写、覆写抛错回退、`>8192` 探测失败保留降采样槽位、仍有引用拒覆写与解引用后退役销毁、中途失败回滚、空释放不误删、`RendererScene.reloadResources` + `close` 精确单次释放、以及基于真实 `scene.blockAtlasTextures()` 的“初建 → 普通换世界保留 → F3+T 复用 → 显式停用释放 → 重复停用安全 → 重新开启新建并复用 → 最终关闭精确单次销毁”与“停用时仍有活引用不提前销毁”）、`AtlasAnimationsTest#sameHandleReloadDropsStalePatchesAndReuploadsIdenticalPixelsAfterRebind`、`ItemAtlasPbrTest`（物品/手部与 `blockAtlasTextures` 隔离断言）。
  - **显存说明**：本分支**尚未执行本机实机显存观测**，不引用上游 PR #172 的 MiB 数字作为本地结果；F3+T 连续重载显存趋势、资源包增删 PBR 通道/尺寸变化、`AutoPBR` 开关、`/rtxremix off/on` 及纯 Forge 与 Angelica 双路径表现仍待实机验证。

## 2027-01-01 GTSWN 原生 RTX 渲染所有权、同帧回退与长存档动画精度（`gemini/gtswn-ownership-fix`，基于 `7c07d35`）

- **Upstream Reference** NVIDIA `rtx-remix-minecraft` `main` `106a11a1be95714b9321a28eec35bbcdff5f9abe`（发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`、Runtime `2555bbc3`、C API `0.19.0`）；GTNH `GT-Simple-Wireless-Network` `gtswn-v2.2.31.jar`（实读字节码 `LinkNodeVisualHandler.render`、`QuantumVoxelParticleHandler.render`、`LinkNodeVisuals`、`LinkNodeInstallAnimation`、`Config`）；本地参考 `HeldTorchEffectsPass.publish`（基线 `51d6cde78b11160e087014ee490f89795361c953` / `7c07d35be2e921bd3af636aa7f0a0aa43ed30d97`）。
- **Reference Files**
  - 上游：`versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/entity/HeldItemFlame.java#worldTicks`（`gameTime + (double) partialTick`，防止 16.7M/33.5M tick 后 `float` 精度量化导致动画冻结或跳步）。
  - 宿主模组字节码：`gtswn-v2.2.31.jar` 内 `com.miaokatze.gtswn.client.LinkNodeVisualHandler#render(RenderWorldLastEvent),prepareParticles,withinDistance,texture`、`com.miaokatze.gtswn.client.QuantumVoxelParticleHandler#render(RenderWorldLastEvent),prepareParticles`、`com.miaokatze.gtswn.client.render.LinkNodeVisuals#usesEffects,phase,fillBrightness,writeFrame`、`com.miaokatze.gtswn.config.Config#tapRenderDistance,quantumRenderDistance`（有效范围 `[1, 256]`）。
  - 本地实现：`renderer-core/src/com/nvidia/rtxremix/core/{GtswnBatchCommitter,GtswnOwnershipPolicy,GtswnWirelessVisualMath,RemixMeshStore,RendererFrameCoordinator}.java`、`src/main/java/com/nvidia/rtxremix/gtnh/mixin/{GtswnLinkNodeMixin,GtswnQuantumParticleMixin}.java`、`src/main/java/com/nvidia/rtxremix/gtnh/client/{GtswnWirelessPass,RemixClient,RemixSession}.java`、`renderer-core/test/com/nvidia/rtxremix/core/{GtswnOwnershipPolicyTest,GtswnWirelessVisualMathTest}.java`。
- **Porting Strategy（A–E 分类）**
  - **B 类（逻辑适配）**：复用上游 `HeldItemFlame.worldTicks(long, float)` 与本地 `HeldTorchEffectsPass.publish` 的 `double` 时基公式至 `GtswnWirelessVisualMath.worldTicks/worldTimeSeconds`，统一驱动 `fillBrightness` 浮雕脉冲与 `writeFrame`/`TEXTURE_UPDATE_MIN_DT` 64×64 六边形贴图刷新；保留原提交 `7c07d35` 全部配置项、材质模式（`high` / `old` / `oldplus`）、粒子强度、颜色、光照与关停路径。
  - **E 类（GTNH 特有模组适配与所有权桥接）**：`GtswnWirelessPass`、`GtswnOwnershipPolicy` 与 `GtswnBatchCommitter`。实查 `EntityRenderer.renderWorld` 与 `TerrainComposite.drawPass0Fallback` 确认每批在同一帧必须严格保持单一可见绘制结果：
    1. 收集全量节点与粒子后再校验 `128` 节点、`24` 变体（缓存 + 新增）与共享 `512` 立方体名额，杜绝静默截断；灯光预算（`24` 节点面灯 / `12` 量子球灯）与几何完整性完全解耦。
    2. 变体贴图 `api.updateTextureFromMemory` 先行且失败时不推进 `lastTime`/`lastOpacity`/`pulseAvg`；网格上传全量暂存后经 `RemixMeshStore.Instance#showDoubleSided`（`sceneInstanceAdd` / `sceneInstanceRemove`）按批次独立提交（`GtswnBatchCommitter.publishBatches`）。逐项先关实例再退网格，**仅在每项释放成功后移除追踪记录**（`retireActive`/`discardStaged`/`commitBatch`），确保已成功释放项绝不重复销毁、失败项保留强引用以便重试；`publishBatches` 捕获 `retireActive` 或中段回滚失败（`PartialRollbackException`）时经 `discardStagedSuppressing` 保留原始异常与全部次级清理异常而不相互掩盖。当 `CleanupGuard.hasUnremovedInstances()` 为真时，`RemixSession.publishEntities` 立即调用 `worldFrame.invalidate()` + `composite.resetCoverage()` 中止当帧提交与合成（阻止地形推动 `RendererFrameCoordinator.renderScene` 叠加残留实例与宿主），并在后续帧头执行最多 `MAX_AUTO_CLEANUP_RETRIES = 3` 次有界自动重试（期间 `render`/`beginTerrainAssessment` 跳过原生采集让宿主完整绘制，不永久关闭 RTX、不引入阻塞查询或无限重试）；显式 `clearWorld`/`releaseTextures`/`close` 仍保留强引用执行清理；正常回滚成功时仍仅按批次回退且第二批失败或 `reconcileLights()` 抛错不清除已完整提交的批次。
    3. 提前 Pass 0（`submittingPass0`）区分 `gtswnPass0CandidateThisFrame` 与同步确认的 `gtswnCompositedThisFrame`：Pass 0 不再凭 `drawPass0` 返回 `true` 直接跳过宿主，而将原宿主回调包入既有 `composite.drawPass0Fallback(pass0Target, hostDraw)`（`GL_QUERY_WAIT_INVERTED` 无阻塞 GPU 判定），0 样本丢弃时自动在 GPU 执行宿主绘制，目标失配时退回无条件宿主绘制。
    4. 第一人称可见手部晚提交路径（`RenderWorldLastEvent` 早于 `afterForgeHand`/`checkpointBeforeHand` 及 `EntityRenderer.renderHand` 清世界深度，且清深度后无法在所有失败出口恢复原世界深度与手部前后顺序）不在回调中延迟宿主：在 `RenderWorldLastEvent` 回调时即判定 `lateRecoveryGuaranteed=false`，立即在完整世界深度/矩阵下执行原宿主绘制并调用 `forceHostFallbackForFrame(kind)` 禁止该批本帧原生几何；`prepareFrame` 对已确定只能走宿主的批次提前跳过纯几何粒子采集与 `nodesByVariant`/`neededNewVariants` 分组（仍保留解析光节点与 `quantumLights`，不影响另一批与 512 共用预算）；同时保留同步提前提交路径（Pass 0、`beforeRenderLast`、即时实体提交）的原生 RTX 接管与下一帧自动恢复，且不全局禁用 GTSWN。
    5. 可选 `@Pseudo` Mixin 采用 `GtswnBatchCommitter.MixinTracker`：`isMixinVerified` 优先检查 `runtimeMissing`，一旦发现某批运行时漏拦截（无论是否曾历史命中 `observedEver` 或反射检测到方法名），立即禁用该批原生几何，直到该批重新真正收到 Mixin 回调才清除 `runtimeMissing` 恢复。
    6. 移除上限为 128 的渲染距离硬截断，对齐 `Config` 实际 `[1, 256]` 范围；`clearWorld`/`releaseTextures`/`close` 经 `SceneCleanup.runAll` 先关闭全部 `activeInstances` 再退役 `activeMeshes`、关闭变体材质（失败项移入 `retiredVariants` 避免重用已释放离堆缓冲）与防双释放离堆缓冲。
- **Required Differences & 仍有限制的场景** 上游 1.21.1 无 1.7.10 `gtswn` 模组与 Forge `RenderWorldLastEvent` 晚期叠层；当前通过反射桥与 `@Pseudo` Mixin 接管 `gtswn-v2.2.31` 并保留 `-Drtxremix.gtnh.disableGtswnVisuals=true` 开关。**仍有限制的场景**：在默认第一人称可见手部且未走提前 Pass 0 的帧上，因 `EntityRenderer.renderHand` 必然在最终提交前清空宿主世界深度且本任务不修改 P0 合成/深度策略，该类帧上的 GTSWN 几何走安全宿主路径（仅单次宿主可见，零漏画、零叠画，彩色解析光仍可独立保留）；若 `sceneInstanceRemove` 持续失败耗尽 3 次自动重试，系统停止逐帧重试并保持纯宿主画面直至换世界、资源重载、停用或关闭时显式重试清理。未改动任何 P0 画质、深度策略或默认开关。
- **Tests** 集成版本已通过编译与 JVM 单元测试，离屏探针和实机画面尚待验证。已通过的用例包括 `GtswnOwnershipPolicyTest`（含真实 `RemixMeshStore` + `RendererFrameCoordinator` 假后端的可注入调用链与失败注入用例：第一人称清深度后提交失败与下一帧恢复、提前 Pass 0 零样本/非零样本/目标失配、第 2 个 draw 失败回滚、第 2 批失败保第 1 批、灯光失败保双批、命中过又缺失的可选 Mixin 拦截与恢复、连续两次 `remove` 失败后第 3 次恢复、正常换帧退役多实例仅失败一个、清理已提交批次同时丢弃另一批也抛错、持续 `remove` 失败有界重试及显式关闭释放）与 `GtswnWirelessVisualMathTest#preservesSubTickAnimationPrecisionInLongRunningWorlds`（详见 [GEMINI_HANDOFF.md](GEMINI_HANDOFF.md)）。

## 2026-12-20 上游大气散射倍率、sRGB 天体纹理与午夜水面合成修复

- **Upstream Reference** NVIDIA `rtx-remix-minecraft` `main` `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime `2555bbc3` / C API `0.19.0`）与 CE `CloudSkyCompositor.java`、`SkyRenderer.java`、`AtmosphericSkyGenerator.java`。
- **Reference Files** 上游 `AtmosphericSkyGenerator.java#atmosphereScatteringScale`（昼 `16×`、夜 `70×`）、`SkyRenderer.java#compositeClouds,renderCelestialMeshes`（云层日光/月光同步乘散射倍率与 `sunDiscTransmittance/moonDiscTransmittance`）；本地 `UpstreamSkyLights.java`、`SkyAtmosphere.java`、`SkyCloudDome.java`、`SkyCelestials.java`、`TerrainComposite.java`、`RemixSession.java`、`UpstreamSkyParityTest.java`、`RenderOwnershipProbe.java`。
- **Porting Strategy** A 类直接移植上游 `atmosphereScatteringScale(sunHeight)` 到大气与体积云光照并读回 `cloud_sky.comp` `(2, SKY_HEIGHT)` 的日月云遮挡透射；B 类适配 GTNH 原生合成：`SkyCelestials.loadTexture` 改用 `TextureFormat.RGBA8_SRGB` 正确解码原版 PNG 暗蓝月晕，`TerrainComposite.applyAerialPerspective` 与回退地平线按 `displayToneScale` 适配 `16×` 昼间大气 HDR 范围，`visiblePhysicalSurface` 仅在宿主半透明绘制括号内（`beforeWaterColor` vs `afterWaterColor`）保留完整 RGBA 对比以防午夜全黑 RGB 水面被误拒。
- **Required Differences** GTNH 无上游全场景替换路径，仍需通过 `visiblePhysicalSurface` 校验宿主 Pass 1 水面覆盖，同时在外部检查点保持 `.rgb` 对比以兼容 DH Pass 1 清零天空 alpha。
- **Tests** `320/320` JVM 单测、`RenderOwnershipProbe`（含 `verifyDarkNightWaterAlphaDelta`）、`NightCutoutProbe`（224/224）及 8 场景隔离 RTX 5070 实机（`skywater_v2`）全通过，详见 [实机基准](BENCHMARKS.md#2026-12-20-夜间水面纯黑月亮巨型蓝晕与清晨暗云修复)。

## 2026-12-20 天体顶点、阴云归属与 DH 雨雪/夜空修复

- **Upstream Reference** 基线 `2a755b0156f77176928e1b44b12b6243c8b37a57`，对照 NVIDIA `rtx-remix-minecraft` `main` `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime `minecraft-rtx2-2555bbc3` / C API `0.19.0`）与 Angelica `2.2.43`（`2b46b4f6`）。
- **Reference Files** 上游 `SkyRenderer.java`、`RemixMeshSurface.java`、`HardcodedVertex.java`、`remixbridge.cpp`、`remix_c.h`（`remixapi_HardcodedVertex` 步长 64 字节）；本地 `SkyCelestials.java`、`OvercastDome.java`、`RemixSession.java`、`TerrainComposite.java`、`DirectFrameProof.java`、`RemixWeather.java`、`rain_refraction.fsh`、`UpstreamSkyParityTest.java`、`RenderOwnershipProbe.java`。
- **Porting Strategy** A 类复用 `HardcodedVertex.writeTo` 写完整 64 字节天体顶点；B 类适配 GTNH `RendererScene.textures()` 阴云贴图引用计数、`HostColorIsComposite` 合成后雨滴折射取样及 `.rgb` 可见通道帧缓冲变更判定。
- **Required Differences** 上游无 DH 远景大气透视合成与 DH Pass 1 透明拷贝。GTNH 在原生天空有待画降水时按需把已完成合成的帧缓冲复制到 `rasterColor` 供 `rain_refraction.fsh` 折射取样（消除天空误取旧背景与 DH 远山黑白竖条纹，无降水零额外复制）；帧缓冲变更对比仅比较可见 `.rgb` 通道，避免 DH Pass 1 清零天空 alpha 误触发整帧直出拒绝与夜空回退。
- **Tests** `319/319` JVM 单测、`RenderOwnershipProbe`、`NightCutoutProbe`（224/224）及自定义预设 DH 开/关双轮 RTX 5070 实机复核全通过，详见 [实机基准](BENCHMARKS.md#2026-12-20-复核修复月旁红蓝三角雨天崩溃dh-远山雨滴条纹与-dh-夜空一致性)。

## 上游 1.21.1 全量天空、光照、时段配置层与 2555bbc3 对齐（2026-12-20）

- **Upstream Reference** NVIDIA `rtx-remix-minecraft` `main` `bf4d8711020e01953bed13fa0eb13122ae79190e` 配 Runtime `minecraft-rtx2-2555bbc3-win64-release`（C API `0.19.0`）。完整保留近期夜间樱花树冠修复（`cf37c4e`）、Codex 昼间镂空双面修复（`92f83b6`）及 `1.0` 天空穹顶与 `SKY_AMBIENT_RECT`（`ce3634d`）。
- **Reference Files** 上游 `renderer-core/src/com/nvidia/rtxremix/minecraft/sky/{SkyLightRenderer,SkyLightState,SkyRenderer,SkySettings}.java`、`logic/{ConfLayerDriver,LogicChannels}.java`、`packaging/rtx-remix/mods/minecraft-logic/confs/**`；本地 `UpstreamSkyLights.java`、`SkyCelestials.java`、`OvercastDome.java`、`UpstreamProfileDriver.java`、`SkyAtmosphere.java`、`sky_atmosphere.comp`、`TerrainComposite.java`、`RemixSession.java`、`GraphicsSettings.java`、`UpstreamSkyParityTest.java`。
- **Porting Strategy** A/B 类直接移植：
  1. **太阳/天空 1:1 光比与双独立平行光**（`UpstreamSkyLights.java`）：`SUN` 与 `MOON` 两盏独立平行光按上游 `directAtmosphereTransmittance` 与 `weatherSun/MoonDirectScale` 平滑交替，太阳/大气散射同为 `30.0`、月光 `0.06`、Mie 各向异性 `0.9`；`GraphicsSettings` 默认值对齐上游 `rtx.conf`（`LOW_LIGHT_EV = -2.5`、`SHADOW_TONE = 1.4`、`SUN_SOFTNESS = 0.53°`）。
  2. **3D 天体光追网格与雨天 HDR 阴天穹顶**（`SkyCelestials.java`、`OvercastDome.java`）：加载原版 `sun.png`、`moon_phases.png`（8 相）与 1,500 颗星空球网格，以 `InstanceCategoryBit.SKY` + `InstanceInfoBlendEXT` 加色混合绘制；雨/雷按 C API `0.19.0` `LightInfoDomeEXT.setOpacity` 叠加 `textures/overcast_thunderstorm_bc6u.dds` 并同步插值 `SKY_AMBIENT_RECT` 均值。`sky_atmosphere.comp` Pass 3 固定写 `alpha = 1.0`，避免 `0.19.0` 穹顶透明混合压暗体积云。
  3. **高版本原生 RTX 天空输出**（`TerrainComposite.java`）：在主世界大气场景且无 DH/水体/玻璃/实体/手部遮挡的开阔天空像素直接输出 `remixColor`（`-Drtxremix.gtnh.nativeRtxSky=false` 可一键回退），天空与地面共用同一套 ACES 曝光；同时保留 DH 远景、水体、玻璃、实体、雨雪粒子及自定义维度天空。
  4. **分时段、天气、洞穴与群系配置层**（`UpstreamProfileDriver.java` + 内置 11 份官方 `confs/`）：通过 C API `0.19.0` `acquireConfigLayer`/`setConfigLayerBlending` 驱动 `dawn/day/dusk/night`、`rain/thunder`、`volumetrics/settling`、`view_distance`（DH 开启时自动让出）、`zones/cave`（地下 `skyLight==0` 平滑启用）及 `biomes/*.conf`。
- **Tests** `315/315` JVM 单测通过；RTX 5070 离屏 `RenderOwnershipProbe` 与 `NightCutoutProbe`（224/224）全项通过；RTX 5070 隔离实机（Runtime `2555bbc3`）完成 `PARITY2_day_motion`（288 帧）、`PARITY2_night15`（400 帧，16 模式）与 `PARITY2_functional`（11/11 步含水面/玻璃/下界/重载），详见 [基准对照](BENCHMARKS.md#2026-12-20-上游-1211-全量天空光照与-2555bbc3-实机对照)。

## 上游 1.0 天空穹顶与高空矩形环境光（2026-12-20）

- **Upstream Reference** NVIDIA `rtx-remix-minecraft` `main` `bf4d8711020e01953bed13fa0eb13122ae79190e`（发行配对维持 `v0.1.1` / `7d2ba9f18415a6b518b9824a3b8faa79da0d96ac` / Runtime `a00da12a` / C API `0.16.1`）。另同步 Codex 的昼间镂空双面保留修复（`TerrainScene.java#prepareSurface` 使用 `TerrainFaceLayers.removeIdenticalQuads` 替代 `removeOpposingCoplanarCutoutQuads`）。
- **Reference Files** 上游 `renderer-core/src/com/nvidia/rtxremix/minecraft/sky/SkyRenderer.java#publishSkyDome,publishCombinedSkyAmbient,publishSkyAmbient,skyAmbientMultiplier`、`SkySettings.java`（`domeMultiplier = 1.0f`、`DEFAULT_DAY_AMBIENT_BOOST = 0.0f`、`DEFAULT_NIGHT_AMBIENT_BOOST = 2.5f`）、`SkyLightState.java#celestialVisibility`；本地 `SkyAtmosphere.java#queueReadback,pollDome,hasUpperMean`、`RemixSession.java#ATMOSPHERE_DOME_EXPOSURE,skyAmbientMultiplier,snapSkyAmbientCoord,buildSkyAmbientRect,updateSkyAmbient,uploadAtmosphere`、`SkyLightingCadenceTest.java`。
- **Porting Strategy** B 类（直接复用高版本架构）。将 RTX 照明穹顶（`skyDome` 与 `SkyAtmosphere` Pass 3）恢复为自然 `1.0` 曝光（移除此前 14.9× 昼间 / 3.36× 夜间穹顶过曝增益），改由 `SkyAtmosphere` 在同一异步 PBO 读回阶段读取 `sky_atmosphere.comp` 与 `cloud_sky.comp` 已写入 `(0, SKY_HEIGHT)` 的上半球大气均值辐亮度，并在 `RemixSession.directionalLights` 中按上游几何参数发布高空朝下矩形环境光 `SKY_AMBIENT`（`Y = 325.0`、`8000×8000`、`direction = (0, -1, 0)`、`volumetricRadianceScale = 1.0f`）。
- **Required Differences** GTNH 使用相机相对原点 `(originX, originZ)`，因此矩形环境光水平坐标按 `256` 格对齐 `snapSkyAmbientCoord(eyeX/Z) - originX/Z` 以支持大坐标世界且避免每帧抖动；昼间严格沿用高版本 `DEFAULT_DAY_AMBIENT_BOOST = 0.0f`（避免高倍率矩形光在水面和玻璃产生巨幅镜面反白与石台过曝），黄昏/夜间按 `SkyLightState.celestialVisibility` 平滑启用 `DEFAULT_NIGHT_AMBIENT_BOOST = 2.5f` 并响应本地 `SKY_FILL` 滑块比例；非大气或无天空维度（下界等）及切换世界时立即移除该矩形光。
- **Tests** 300/300 JVM 单测通过；RTX 5070 离屏 `RenderOwnershipProbe` 与 `NightCutoutProbe`（224/224）通过；RTX 5070 隔离实机（Runtime `a00da12a`）完成昼间方块-天空边缘（`SKY2_day_motion`，288 帧）、昼间水面/玻璃/下界切换（`SKY2_functional`）与夜间 16 模式树冠矩阵（`SKY_night15`，400 帧），详见 [基准对照](BENCHMARKS.md#2026-12-20-上游-10-天空穹顶与高空矩形环境光)。

## RTX Remix Runtime 2555bbc3 / C API 0.19.0 升级（2026-12-19）

- **Upstream Reference** NVIDIA `rtx-remix-minecraft` 目标提交 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Packman 锁定 `rtx_remix_runtime@minecraft-rtx2-2555bbc3-win64-release`，C API `0.19.0`，官方分发源 `d1oqksizpb0e3d.cloudfront.net`）；对照旧基线为 `v0.1.1`（`7d2ba9f18415a6b518b9824a3b8faa79da0d96ac` / Runtime `minecraft-rtx2-a00da12a-win64-release` / C API `0.16.1`）及 GTNH `codex/stone-mip-handoff` `da7ebb2490a7b1efd1433fd168347b344d681b2c`。另核对 `bf4d871` 的 1.21.1 夜空与合成路径；未将公开 `dxvk-remix` 源码冒充本次 `2555bbc3` DLL 对应源码。
- **Reference Files**
  - 上游包清单与原生桥：`packman/remix-sdk.packman.xml`、`packman/config.packman.xml`、`rtxremix-java/README.md`、`rtxremix-java/native/build_native.bat`、`rtxremix-java/native/include/remix_c.h`、`rtxremix-java/native/remixbridge.cpp`、`rtxremix-java/native/water_normals.cpp`、`rtxremix-java/native/water_normals.h`。
  - 上游 Java 绑定：`rtxremix-java/src/com/nvidia/rtxremix/{ErrorCode,InstanceCategoryBit,RemixAPI,RemixBridge,StructType,TextureFormat,TexturePurpose}.java`。
  - 上游夜空与合成对照：`versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/{MinecraftClientRuntime,RemixRenderer,gl/MinecraftOpenGlGraphicsIntegration}.java` 与 `renderer-core/src/com/nvidia/rtxremix/minecraft/sky/SkyRenderer.java#updateAtmosphericDomeLight,publishSkyDome`。
  - 本地适配：`renderer-core/src/com/nvidia/rtxremix/core/TranslucentRuntimeCapabilities.java`、`src/main/java/com/nvidia/rtxremix/gtnh/client/{RuntimeCompatibility,RemixSession}.java`、`tools/{Stage-RemixRuntime,Build-RemixBridge}.ps1`。
- **Porting Strategy（A–E 分类）**
  - **A 类（直接复用）**：逐文件同步 `bf4d871` 的 `rtxremix-java/native/*`（含 C API `0.19.0` 头文件、JNI 桥源码与程序化水面法线生成器）以及 `ErrorCode`、`InstanceCategoryBit`、`RemixBridge`、`StructType`、`TextureFormat`（改为 Vulkan `VkFormat` 枚举值：`R8=9`、`RG8=16`、`RGBA8_UNORM=37`、`RGBA8_SRGB=43`、`BGRA8_UNORM=44`、`BGRA8_SRGB=50`、`RGBA16F=97`、`R32F=100`、`RGBA32F=109`）、`TexturePurpose`。
  - **B 类（按官方逻辑最小适配）**：`RemixAPI.java` 在完整保留上游 `bf4d871` 方法集合的同时，新增 `resolveBridgeFile(String)` 禁止在自定义 SDK 路径缺少 `remixbridge.dll` 时静默回退 `System.loadLibrary("remixbridge")`（防止从 `PATH`/`java.library.path` 混载旧 ABI 桥）；`TranslucentRuntimeCapabilities` 保留 `PINNED_0_16_1`，新增并切换默认到 `PINNED_0_19_0`（实查 `remix_c.h` `0.19.0` 的 `remixapi_MaterialInfoTranslucentEXT` 仅新增 UV 变换字段，仍无粗糙透射字段，故维持 `roughTransmission=false`）；修正 `RetainedLightRegistryTest` 硬编码格式 `0` 为 `TextureFormat.RGBA8_UNORM`。
  - **E 类（GTNH 安装/加载安全边界）**：新增 `RuntimeCompatibility` 在 `RemixSession.open` 加载任何原生库前校验 `d3d9.dll` AMD64 PE 架构与 `.rsrc` `ProductName` 包含 `2555bbc3`、`usdg.dll` 存在且为 AMD64、`remixbridge.dll` 导出 `0.19.0` 专属 JNI 符号（`nativeSetWorldOrigin`、`nativeGenerateWaterNormals`、`nativeGetConfigVariable`、`nativeUpdateTextureFromMemory`），并记录 SHA-256；扩展 `tools/Stage-RemixRuntime.ps1` 保留旧 `v0.1.1` 官方 JAR 校验路径并新增 `-RuntimeProfile 2555bbc3` 原子切换与 `-RollbackFrom` 完整回滚；新增 `tools/Build-RemixBridge.ps1` 从固定上游源码可复现编译 `remixbridge.dll` 并生成来源清单（明确标为 `locally_built_from_upstream_source`）。
- **Required Differences & 兼容分支移除条件**
  - 上游 1.21.1 通过 `MinecraftClientRuntime`（WorldRender.END）→ `RemixRenderer.compositeHostOutput` → `MinecraftOpenGlGraphicsIntegration`（`textureOverlay.render`）做整帧输出，天空照明由 `SkyRenderer.updateAtmosphericDomeLight`/`publishSkyDome` 驱动；GTNH 1.7.10 仍将可见星月夜空与照明 dome 分离，并保留 `TerrainComposite` 与 `DirectFrameProof` 同帧回退。本次不改渲染策略，以保持纯 Runtime 升级对照。
  - `RuntimeCompatibility` 的 `2555bbc3` 版本串检查与 `Stage-RemixRuntime.ps1` 的 `v0.1.1` 双 profile 支持属于过渡期 ABI 防混载守卫；当主线全面迁至单一官方配套发布包（且官方正式 Release JAR 内嵌对应 `0.19.0`+ 桥）后，可移除旧 `v0.1.1` profile 或将 `RuntimeCompatibility` 目标版本提升至新官方发行版。
- **Tests & 待 Codex 复核项**
  - 离线：Gradle `test :renderer-core:test reobfJar` **307/307** 通过（含新增 `RemixBindings0190Test`、`RuntimeCompatibilityTest` 与更新后的 `TranslucentRuntimeCapabilitiesTest`）；`Stage-RemixRuntime.ps1` 离线 6 项失败安全/升级/回滚验收通过；RTX 5070 离屏 `RenderOwnershipProbe` 全通过、`NightCutoutProbe` **224/224** 通过；独立原生 `2555bbc3` 冒烟与 GPU 读回探针验证全部 8 种内存纹理格式、`13×7` 非方形、带 `rowPitch=96` 局部更新、RGBA/BGRA 通道无互换、RR 预设 `0/4/5/6` 与 `generateWaterNormals`。
  - 实机：独立隔离实例完成 `B_functional`（11 项功能回归全过）、15 档+FG 2× 夜间树冠与白天静止/转头/横移工业框架 A/B、`experimentalUpstreamColor` 对照、4 轮 A/B/B/A 性能与真实 B→A 回滚冷启动验收，详数据见 [2555bbc3 实机 A/B 对照](BENCHMARKS.md#2026-12-19-rtx-remix-runtime-2555bbc3-与-a00da12a-实机-ab-对照) 与 [交接记录](GEMINI_HANDOFF.md)。
  - 待 Codex 复核：`RemixAPI.resolveBridgeFile` 严格加载边界、`RuntimeCompatibility` `.rsrc` 扫描与 PE 导出解析、`Stage-RemixRuntime.ps1` 原子替换与回滚、以及 `2555bbc3` 在 720p 下约 +4.7%～+8.9% 稳态 P50 帧时间增量原因（如 `rtx.gpuResidentScene` / `rtx.sparseRendering` 差异）。

## DH 性能与渲染回归优化 Round 1（2026-12-13）

- **Upstream Reference** NVIDIA `rtx-remix-minecraft` `main` `40584e2c5b849806b9c63341bac8b919dbe71b93`、发行配对 `v0.1.1`（`7d2ba9f18415a6b518b9824a3b8faa79da0d96ac` / Runtime `a00da12a` / C API `0.16.1`）、Angelica `2.2.43`（`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6` / Celeritas `2.5.14-GTNH`）、Distant Horizons Forge17 `preview8-rple-biomes`。
- **Reference Files** 上游 `renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/ColumnPublicationOrchestrator.java#submitDirtyBuilds`、`TerrainAssetRetirementQueue`、`WorldRendererMixin#rtxremix$skipVanillaTerrainLayer`；本地 `DistantScene.java#draw,build,sameClip,surface`、`GeometryDepthMask.java#renderDistantWater`、`TerrainComposite.java#distantWaterFront,setSectionColorCoverage,draw`、`RemixSession.java#wantsAngelicaEntityDepthOnly,resetTerrainState`、`TerrainScene.java#upload,uploadLayer,uploadTranslucentFallback`。
- **Porting Strategy** B/C/E 混合。保留上游原子发布与退役预算边界，将 `DistantScene` 改为预算预检 + 过期实例即时隐藏 + 候选水面遮罩与网格原子交换（局部遮罩失败仅降级该瓦片远水），并引入扁平 `int[]` `PieceList`、仅待建队列排序与可复用离堆暂存区；将已验证的 `GeometryDepthMask.TranslucentMask` 复用扩展至 `renderDistantWater`（增加 `farPlane` 与对象身份失效）；在 `TerrainComposite` / `RemixSession` / `TerrainScene` 消除冗余同步 FBO 查询、`glActiveTexture` 保存、`glNamedBufferData` 重分配及多次上传流遍历。
- **Required Differences** 1.7.10 DH 缓冲与宿主深度分离，需保留圆形裁剪、远水独立深度遮罩、`distantWaterFront` 降分辨率 Y 翻转射线中心对齐及同帧 GPU 证明回退；所有原有 200 万面驻留、6.4 万源面预算、2048 格远平面与第 8/9 版修复保持不变。
- **Tests** `codex/gemini-dh-performance`（`52082cd`..`cd4eacf`）离线 `./.local/Run-DhChecks.ps1` 通过：290/290 JVM 单测通过（新增 7 项确定性 DH 生命周期/预算/失败/飞行测试），RTX 5070 OpenGL 4.5 Core & Compatibility `RenderOwnershipProbe` 全项通过（含远水遮罩 6 项失效回归）；80 帧高速飞行基准堆分配 −98.2%、CPU −16.9%。RTX 5070 游戏内实机帧时间与蓝点对照交由 Codex 复测，详见 [交接记录](GEMINI_HANDOFF.md)。

## 夜间镂空边缘与 GTNH 2.9.3

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft main `aa66389ca5bcabfb5cfaed12b9ce3f6c05cfaa19`，v0.1.1 `7d2ba9f18415a6b518b9824a3b8faa79da0d96ac` 配 Runtime `a00da12a`。公开 dxvk-remix `d454fd0814f84cfd92390469da998732fea20c02`。GTNewHorizons/Angelica `996fb54cb05e256ea6039f4e2c8457a221a179b7`。
- **Reference Files**　NVIDIA renderer-core 的 sky/SkyRenderer.updateAtmosphericDomeLight、versions/1.21.1 的 gl/MinecraftOpenGlGraphicsIntegration.compositeOutput。公开 Runtime src/dxvk/rtx_render/rtx_composite.cpp 设置 skyBrightness 和 skyUseProbeForPrimaryRays，不能据此推定发行 Runtime 对天空和照明提供独立曝光。Angelica render/WeatherRenderer.WeatherBatch.draw 和 glsm/ffp/WeatherInstancedAttribs，与发行 JAR 的字段及方法对照。
- **Porting Strategy**　B 类复用 2.2.46 天气分派。E 类宿主合成适配仅修改当前夜空附件上的降分辨率地形命中颜色。保留现有深度、附件、Alpha 和分层回退。上游整帧输出不需要把重建图中的照明穹顶与宿主可见天空拼接。
- **Required Differences**　原始帧在有效地形深度已有天空色，单纯丢弃未命中无法修复。在深度边界用同深度范围的较暗样本和天空未命中估计混色。相近颜色的真实高光有误判风险，密集镂空增加纹理采样。Runtime 提供与可见天空一致的重建背景或独立前景覆盖率后可移除 resolveCutout。
- **Tests**　见 [夜间镂空对照](BENCHMARKS.md#夜间镂空对照)。待 Gemini 交叉复核稀疏边缘、材质误判和开销，未合并。

## Pass 0 实体提前采集对照

### 基础机器和批次回退

- **Upstream Reference**　沿用下方 NVIDIA main / v0.1.1 发行配对及 Angelica 2.2.43，GTNewHorizons/GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。另核对本机 GregTech 5.09.54.265 与 Angelica 发行字节码。
- **Reference Files**　GregTech 的 `common/render/BaseMetaTileEntityRenderer.renderTileEntityAt` 仅为 IMTERenderer 分派特殊绘制。`api/metatileentity/implementations/MTEBasicMachineWithRecipe.newMetaEntity` 返回同类实例。`common/blocks/BlockMachines.canRenderInPass` 允许两个 pass，因此保留实际透明区段检查。Angelica 的 `ModelPartBatcher.partDraw` 和 `VanillaModelMeshes.renderChest` 排队后由 `net/coderbot/batchedentityrendering/impl/AngelicaBufferSource.drawLayer` 发出宿主绘制。
- **Porting Strategy / Required Differences**　E 类可选 GT 适配通过反射限制精确基础配方机、有效世界对象、非活动、无自定义 TESR 和已知分派器，复用已经发布的区段。B 类 Angelica 适配在实际批次上复用 Pass 0 同帧 GPU 条件绘制。宿主延迟批处理不能继承排队时的条件渲染。首次实验按对象同步读取当前帧查询，等待过长。只在宿主批次已验证且帧缓冲仍匹配时允许 GPU 回退。宿主提供原生对象级所有权接口后应移除该桥接。
- **Tests**　见 [实机对照](BENCHMARKS.md#实体直出首轮)。

### 实验直出

沿用下方 NVIDIA main、发行配对与 Angelica 版本。B 类适配复用 RemixEntitySubmitter.capture/publish 和 ChestScene.capture/submit，保持官方 RemixEntityPass 和 RemixBlockEntityPass 按对象发布的语义。1.7.10 的 Angelica ModelPartBatcher.partDraw 与 VanillaModelMeshes.renderChest 晚于地形。提前计算仅用于先经正常回调验证的同一对象和纹理，姿态每帧重新计算。通过组件计数和 TerrainComposite.drawPass0 的同帧 GPU 查询限制宿主跳过。原生证明失效保留宿主绘制，禁止沿用上一帧结果。EarlyEntityProbeTest 验证部件完整性，RenderOwnershipProbe.verifyEarlyPass0Fallback 验证实际 GPU 证明。见 [首轮实机](BENCHMARKS.md#实体直出首轮)。

### 可见性和纹理对照

沿用下列上游与发行配对。官方 RemixBlockEntityPass 在宿主分派时采集可见区段内的对象，RemixEntityPass 还可在结束阶段补充视锥外的对象。这里仅预测主视图的正常回调。B 类适配读取 Angelica 2.2.43 的 CeleritasWorldRenderer.isEntityVisible、getLastViewport 和 SimpleWorldRenderer.blockEntityIterator，核对 renderBlockEntities 与 dispatchTE 的列表、裁剪和距离路径。Forge 1.7.10 AbstractTexture.getGlTextureId 可能分配新编号，AbstractTextureAccessor 直接读取字段，避免改变首次加载。只检查纹理编号与猪的透明测试及混合状态，不声称验证 PBR、着色器或所有 TESR 材质。未改变 Runtime 调用。EarlyEntityProbeTest 覆盖可见性反例和互斥统计，实机结果见 [提前采集对照](BENCHMARKS.md#提前采集对照)。

### 几何与姿态

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft main `aa66389ca5bcabfb5cfaed12b9ce3f6c05cfaa19`，发行配对 `7d2ba9f18415a6b518b9824a3b8faa79da0d96ac` 与 Runtime `a00da12a`。GTNewHorizons/Angelica 2.2.43 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。公开 NVIDIAGameWorks/dxvk-remix `d454fd0814f84cfd92390469da998732fea20c02` 仅核对 `public/include/remix/remix_c.h` 的 DrawInstance 边界，本次不增加任何原生实例或改变发行配对。
- **Reference Files**　main 的 `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/` 下 `RemixRenderer`、`entity/RemixEntityPass.captureAndSubmit` 和 `entity/RemixBlockEntityPass.capture`，发行版的 `src/main/java/com/nvidia/rtxremix/minecraft/RemixRenderer`。Angelica 的 `rendering/tesr/ModelPartBatcher.templateFor` 和 `VanillaModelMeshes` 分离模型缓存和每帧姿态。1.7.10 核对 `RendererLivingEntity.doRender`、`ModelQuadruped.setRotationAngles` 和 `TileEntityChestRenderer.renderTileEntityAt`。
- **Porting Strategy**　B 类宿主时序适配。保留官方按对象采集和统一发布的边界。对照模式在 Angelica 首次不透明回调复用 WorldEntityCapture 的模型缓存和原版 ModelPig 角度计算，记录当前姿态。原有 Angelica 回调仍提供实际模型，按对象身份匹配，晚期 publishEntities 时统计，跨帧清除候选。未新增第二次渲染器调用。
- **Required Differences**　官方借助宿主分派时的 PoseStack 和 MultiBufferSource。1.7.10 Pass 0 早于 Forge 实体事件和 TESR 的 GL 变换，无法原样复用其分派。只在可选诊断中重建原版变换。模型替换、裁剪和事件取消均可能导致偏差。能够直接取得本帧宿主姿态后移除对应重建。不得用本统计授权跳过绘制。
- **Tests**　EarlyEntityProbeTest 检查偏航跨界及箱盖缓动。RTX 5070 实机用移动成年猪和单箱子对照，见 [实机记录](BENCHMARKS.md#提前采集对照)。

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

**透明材质、Celeritas 透明采集与水面。** 公共 `texture/BlockTextureManager.java#buildAtlasTransMaterialInfo,createAtlasGlassMaterial,buildWaterMaterials` 使用原生 Translucent 扩展。官方染色玻璃从图集读取透射纹理，清玻璃以透射材质叠原生漫反射表层，水另有视点介质。版本层 `terrain/capture/SectionBuildCapture.java#renderFluid` 与 `BlockQuadEmitter.java#emitFluid` 在流体绘制语义仍可读时采集。本地核心 `TranslucentSurface.java`、`TranslucentMaterialProfile.java`、`TranslucentRuntimeCapabilities.java` 和 GTNH `terrain/{TerrainAtlas,WaterMaterial,CeleritasTranslucentCapture,AngelicaCtmSprites}.java` 对应。Celeritas 上传时只能从平坦顶点、量化后的 UV 和世界方块归属推断材质，CTM 和覆盖层会造成歧义。优先在 `AngelicaChunkBuilderMeshingTask#drawBlock` 和 `finalizeSection` 保留原始归属及构建世代，沿已验证的 AE2 快照通道绑定结果，逐组替换上传后的逆推。优先用已验证的 Runtime 漫反射表层能力对照清玻璃的本地边框、体积、遮罩和回退。水下相机介质已接入，水面优先使用当前发行的法线翻页图。本地 `TranslucentGeometryPipelineTest`、`CeleritasTranslucentCaptureTest`、`TranslucentSurfaceTest`、`TerrainMediaSnapshotTest` 及[工业玻璃记录](TRANSLUCENT_MATERIALS.md) 提供回归对照。上游对照包括 `BlockTextureManagerWaterLifetimeTest` 和 `BlockMeshBuilderTest`。 [官方材质源码](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/renderer-core/src/com/nvidia/rtxremix/minecraft/texture/BlockTextureManager.java)

**PBR、动画和发光。** 公共 `texture/LabPBRConverter.java#blitNormal,blitRoughness,blitMetallic,blitEmissive,buildEmissivePatch` 经 `BlockTextureManager` 与 `AtlasAnimationForwarder` 处理通道和更新。对应 GTNH `terrain/AtlasMaterials.java#load`、`AtlasAnimations.java#flush`、`SurfaceRelief.java`。本地由旧版图集读像素并生成旁路贴图，包含部分重复的颜色与粗糙度计算。可以先将像素读取适配到上游的接口，按相同像素比较通道和 Alpha 约定后替换通用转换。自定义机器面板、线圈及模组色表继续提供宿主输入，动画期间的原生光源与材质是否同步需独立检查。对照上游 `LabPBRConverterTest`、`BlockTextureManagerEmissionTest`、`AnimatedSpritePlaybackTest` 和本地 `MachineEmissionTest`、`SurfaceReliefTest`、`BlockLightsTest`。

**Native Present、DLSS、RR、FG。** 版本层 `gl/MinecraftOpenGlGraphicsIntegration.java#compositeOutput,present,copyHostFramebuffer` 将 HUD 等宿主绘制后的 FBO 经 GL/Vulkan 信号量送回原生窗口，`RemixRenderer.java#presentHostFrame` 通过官方会话调用。GTNH 对应 `client/RemixSession.java#presentFrame,presentNativeFrame`、`src/main/java/com/nvidia/rtxremix/minecraft/gl/GlInterop.java`、`client/GraphicsSettings.java`。宿主留有 OpenGL 和 Native Present 两个出口。本地兼容分支处理共享图像不可用、窗口和帧生成状态。可优先复用信号量和图像准备语义，并核对早退时是否释放。对应原生模式及高倍率 FG 仍须 RTX 5070 验证。对照上游 `QualityPresetTest`、`RemixRendererSessionTest`、[历史窗口及 FG 修复](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/commit/96a03ea3f3eb6c844490ab1d970d26570b042dc4) 和本地 `GraphicsSettingsTest`、`RemixFrameStateTest`。

### D · 世界渲染架构存在明显差异

**渲染所有权、RemixSession 与 RendererFrameCoordinator。** 版本层 `mixin/WorldRendererMixin.java#rtxremix$skipVanillaTerrainLayer` 按 RTX 世界状态取消宿主地形 draw。该 Mixin 标识帧就绪；`mixin/GameRendererMixin.java#rtxremix$submitBeforeScreenOverlays,rtxremix$submitAtRenderWorldTail` 进入 `MinecraftClientRuntime.java#submitRemixFrameIfReady`。核心 `RendererFrameCoordinator.java#render` 顺序更新相机、灯、地形、实体、环境和图集，再提交一次场景。GTNH 的 `client/RemixSession.java#renderHostOpaqueTerrain,renderOpaqueEntities,beforeRenderLast,captureDeferredTranslucency,renderTranslucent` 和本地核心 `RendererFrameCoordinator.java#beginPrimaryTerrainCapture,beginOpaqueCapture,submitLateCapturedOpaque` 在宿主帧跨多个入口管理图像。主模式已有按层地形接管，后续仍用宿主颜色及深度保护实体、透明层与叠层。保持宿主钩子并将核心迁向一个场景事务。先将已证明覆盖的阶段变成整层所有权，在缺失或过期时运行原宿主层。待覆盖证明建立，再替换同层像素裁决。对照上游 `CanonicalArchitectureTest`、`RendererFrameCoordinatorTest`，本地 `RendererFrameCoordinatorTest`、`CompositeDepthFrameTest` 和 `RenderOwnershipProbe`。 [官方世界所有权入口](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java)

**TerrainComposite、GeometryDepthMask 与批次回放。** 上游 `MinecraftOpenGlGraphicsIntegration#compositeOutput` 通过 `gl/TextureOverlay.java#render` 输出已选定的 RTX 世界颜色，接着执行专用宿主效果。结合当帧选择及 [9fc4800b14898bbd926cceb323b0901eb3df15e0](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/commit/9fc4800b14898bbd926cceb323b0901eb3df15e0) 的未写入帧保护，正常世界颜色路径无 GTNH 式逐批次颜色核对。GTNH `client/TerrainComposite.java#draw,drawWater`、`GeometryDepthMask.java#renderPhysicalTranslucency,renderTranslucentFallback`、`TranslucentDepthReplay.java` 仍需要处理未知透明层、宿主深度、合成覆盖和视模型叠层。现有 `TessellatorColorHandoff.java` 实验还涉及同步读取与回放。待整层地形、实体及透明覆盖证实后，那些已完整接管的层应删除额外快照和重放。缺少全覆盖时保留必要的宿主兼容路径及回归，避免单独替换合成着色器导致漏画面。对照 [离屏所有权探针](tools/fixtures/RenderOwnershipProbe.java)、`TranslucentDepthReplayTest`、[透明实机记录](GEMINI_HANDOFF.md) 与[兼容矩阵](COMPATIBILITY.md)。

**Angelica 与 RTX 的绘制边界。** Angelica `src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer.java#drawChunkLayer` 按宿主阶段和已配置 pass 向 Section Manager 发起调用；其 `src/mixin/java/com/gtnewhorizons/angelica/mixins/early/celeritas/terrain/MixinRenderGlobal.java` 分派 solid、cutout-mipped、translucent，`MixinRenderRegionManager.java` 接收 `uploadMeshes`。GTNH `mixin/CeleritasTerrainDrawMixin.java`、`mixin/RenderRegionManagerMixin.java`、`terrain/CeleritasTerrainCoverage.java` 以可见区块版本及实际 mesh 判定是否可接管，避免替换其他模组要求的事件阶段。需要保留可见集合、构建世代、延迟上传、GLSM 和宿主回退；GL 状态回放和逐像素检查属于待约减的兼容实现。先在一种已确认层次组合验证职责，再覆盖 Forge 及另外的 Celeritas 顶点布局。现有证据见[离屏探针](COMPATIBILITY.md#渲染所有权离屏回归)和 [Gemini 遮罩回归](GEMINI_HANDOFF.md)。 [Angelica 渲染入口](https://github.com/GTNewHorizons/Angelica/blob/2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6/src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer.java)

### E · GTNH 特有适配

**工业玻璃、AE2 和状态发光。** 上游通用材质及提交作为基础。GTNH `terrain/TranslucentMaterialRegistry.java`、`Ae2ModelCapture.java`、`ModLampColors.java` 和 `AtlasMaterials.java#isLitHeatingCoil` 提供实际旧版模组的材质、叠层与颜色语义。例如 GregTech `gregtech/common/blocks/BlockCasings5.java#getTextures,getClientMeta` 按运行状态选择发光前景，`gregtech/api/net/GTCoilStatus.java#process` 同步活动元数据。上游有通用发光材质和留驻光源，无法从 Minecraft 1.21.1 方块状态推断这些 GTNH 专属规则。维持小范围的宿主选材，逐步共用公共的光源集成和材质生成。验证见 `Ae2ModelCaptureTest`、`IndustrialGlassOwnershipTest`、`BlockLightsTest`、`MachineEmissionTest` 与[灯具记录](LIGHT_SOURCES.md)。

## 复用候选与验收参考

### 终帧 RTX 深度回填与宿主遮罩复用

- **Upstream Reference** NVIDIA Minecraft `40584e2c5b849806b9c63341bac8b919dbe71b93`，公开 Runtime `ac8b958717d8514e24eb0fb67475fca859a343c5`，实际发行配对仍为 `v0.1.1` / `a00da12a`。Angelica 2.2.43 对应 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。
- **Reference Files** [`RemixWeatherRenderer.DepthSeeder#seed`](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/40584e2c5b849806b9c63341bac8b919dbe71b93/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/weather/RemixWeatherRenderer.java#L300) 在延迟天气前将 RTX 主深度写入 GL 深度。 [`MinecraftOpenGlGraphicsIntegration#compositeOutput`](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/40584e2c5b849806b9c63341bac8b919dbe71b93/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/gl/MinecraftOpenGlGraphicsIntegration.java#L93) 通过 `TextureOverlay#renderTextureOverlay` 输出世界颜色，之后执行宿主叠层，参照上游 `TextureOverlayShaderTest` 和 `9fc4800` 的无效帧保护。
- **Porting Strategy** 最小移植深度点采样及 GL 深度状态恢复，在 `TerrainComposite#drawTerrain` 的同一次终帧着色写入 `gl_FragDepth`。`RendererFrameCoordinator#renderScene` 将已验证的目标传给 `RemixSession#publishTerrain`，宿主绘制前后仍校验 FBO。`GeometryDepthMask#renderShapes` 复用同尺寸、同网格及变换的箱子和实体遮罩，移动和网格变更时继续回放。
- **Required Differences** 1.7.10 仍有宿主独占的实体、TESR、透明层及第一人称绘制。配对 JNI 的 `InteropInfo` 提供颜色和主深度，缺少逐像素对象归属。因此实验只对确认使用 RTX 颜色的原生分辨率不透明像素写入深度，保留水、玻璃及宿主绘制的已有深度。低分辨率深度、原版手部背景和仍需宿主深度的早期合成不启用。开关 `-Drtxremix.gtnh.seedRemixDepth=true` 默认关闭，不能与跳过 Pass 0 绘制的实验同时启用。
- **Tests** `build :renderer-core:test reobfJar` 离线 251/251 JVM 用例通过，RTX 3060 Laptop GPU 的 OpenGL 4.5 `RenderOwnershipProbe` 验证深度写入、宿主遮挡、低分辨率回退、GL 状态恢复及实体遮罩复用。已完成独立源码复审。游戏内 RTX 5070 遮挡和帧时间 A/B 待验证。

### 箱子和实体深度遮罩的实例化提交

- **Upstream Reference** NVIDIA Minecraft `40584e2c5b849806b9c63341bac8b919dbe71b93`，公开 Runtime `ac8b958717d8514e24eb0fb67475fca859a343c5`，发行配对 `v0.1.1` / `a00da12a`。Angelica 2.2.43 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。
- **Reference Files** NVIDIA [`WorldRendererMixin#rtxremix$captureEntityInPlace`](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/40584e2c5b849806b9c63341bac8b919dbe71b93/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java#L356) 按采集结果决定是否运行宿主绘制，保留宿主描边。Angelica [`InstancedTemplateRenderer#drawTemplates,uploadStaging,bindRingTo`](https://github.com/GTNewHorizons/Angelica/blob/2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6/src/main/java/com/gtnewhorizons/angelica/rendering/tesr/InstancedTemplateRenderer.java#L76) 将同模板的变换打包后按组执行 `glDrawArraysInstanced`，参见历史提交 `b446968e` 和 `InstancedFFPDrawGLTest`。
- **Porting Strategy** 最小移植同模板共用一次实例化提交的方式到 `GeometryDepthMask#drawShapeModels`。连续使用同一位置 VBO 和顶点范围的遮罩批次保持原遍历顺序。每批最多 32 个经 `SceneCamera` 计算的裁剪空间矩阵，小批或不同顶点范围维持单独绘制。上轮的静止遮罩复用仍在实例化之前判断。
- **Required Differences** Angelica 的完整实例数据包含固定功能着色所需属性并走自己的环形缓冲。GTNH 合成遮罩只需要 RTX 已提交网格的位置和裁剪空间矩阵，沿用遮罩的纯深度着色器和位置 VBO。现有宿主透明阶段先于 RTX 终帧合成，需要已有实体深度做遮挡。此阶段减少遮罩提交，在对应宿主依赖迁移前保留深度测试和覆盖校验。
- **Tests** `build :renderer-core:test reobfJar` 离线 251/251 JVM 用例通过。RTX 3060 Laptop GPU 的 OpenGL 4.5 Core 和 Compatibility 探针用 70 次单独深度绘制作基准，实例化后实际发出 5 次绘制，逐像素深度完全相同，覆盖跨批次和同一 VBO 的不同顶点范围。实际游戏帧时间和 RTX 5070 验收待测。

### 静止透明地形遮罩复用

- **Upstream Reference** NVIDIA Minecraft `40584e2c5b849806b9c63341bac8b919dbe71b93`，公开 Runtime `ac8b958717d8514e24eb0fb67475fca859a343c5`，发行配对 `v0.1.1`（`7d2ba9f18415a6b518b9824a3b8faa79da0d96ac`）/ Runtime `a00da12a`。Angelica 2.2.43 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6` / Celeritas 2.5.14-GTNH。
- **Reference Files** NVIDIA `WorldRendererMixin#rtxremix$skipVanillaTerrainLayer` 将透明地形交给 RTX，`MinecraftOpenGlGraphicsIntegration#compositeOutput` 在世界颜色输出后再运行宿主叠层。GTNH 复用 `GeometryDepthMask#renderShapes` 已有的网格身份和 GL 状态检查方法。 [上游世界绘制](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/40584e2c5b849806b9c63341bac8b919dbe71b93/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java#L499)
- **Porting Strategy** C。混合路径在相同尺寸、相机矩阵、宿主渲染坐标和标准 GL 深度状态下，按有序网格对象身份复用水深度及染色玻璃分类纹理。对象身份能区分 GL 缓冲名被回收后重用的区块构建。相机在移动时跳过缓存专用的 GL 状态查询和网格清单拷贝。
- **Required Differences** 当前 GTNH 的合成仍读取宿主阶段快照处理遮挡。清玻璃遮罩直接读取当帧地形深度，照常重画。未知透明层、未就绪区块和宿主颜色归属仍用原有帧内校验。完整透明层的宿主遮挡能从 RTX 世界深度直接取得后，可取消该地形遮罩回放。
- **Tests** 257 项 JVM 测试、发布构建、RTX 5070 OpenGL 4.5 Core 与 Compatibility 离屏验证通过。离屏对照验证遮罩逐像素一致，以及深度范围、替换网格、相机移动、窗口尺寸和清玻璃宿主深度变化。GTNH 2.9.0 实机四轮对照中，复用开启的 1,035 帧全部命中，移除染色玻璃后恢复 Pass 0。 [实机计时](BENCHMARKS.md#2026-12-11-静止透明地形遮罩)

### 整帧 RTX 颜色与深度直出的第一轮实验

- **Upstream Reference** NVIDIA Minecraft `40584e2c5b849806b9c63341bac8b919dbe71b93`、公开 Runtime `ac8b958717d8514e24eb0fb67475fca859a343c5`、发行 `v0.1.1` / Runtime `a00da12a`、Angelica 2.2.43 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。
- **Reference Files** `MinecraftOpenGlGraphicsIntegration#compositeOutput`、`TextureOverlay#renderTextureOverlay`、`RemixWeatherRenderer.DepthSeeder#seed`，及 NVIDIA [9fc4800](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/commit/9fc4800b14898bbd926cceb323b0901eb3df15e0) 的共享图像 Alpha 标记与天气采样保护。统计沿用上游 `AtmosphericSkyGenerator#consumeCompletedReadback` 的零超时 fence 查询方式，本地实现见 `DirectFrameProof#queueResult,pollResults`。
- **Porting Strategy** 原生分辨率下按像素直接输出 RTX RGB 和主深度，Native Present 在交还共享图像前标记 Alpha。帧末复查 Celeritas 区块版本，`DirectFrameProof` 在 GPU 上对照已有地形和终帧宿主快照。所有工作组完成且检测通过才执行整帧直出。检查失败的同一帧继续原合成，GPU 独立选择合成路径。
- **Required Differences** 首版仅允许 Angelica 的受支持主世界、Native Present 和原生分辨率候选。宿主颜色和深度以及合成快照仍用于失败回退、识别未知叠层与证明输出正确，暂未停止宿主场景绘制。渲染了实体、水、玻璃或天气的场景仍走兼容合成。直出共享现有 `applyAerialPerspective`，有效宿主表面优先提供雾距离，天空像素保持 RTX 天空输出。`DirectFrameProof` 的判定只由合成着色器消费，已移除统计专用复制、fence 和读回，状态中的候选帧与宿主回退计数来自 CPU。
- **Tests** 离线 `test :renderer-core:test reobfJar` 与 OpenGL 4.5 离屏探针覆盖直出 RGB 和深度、直出与混合雾色一致、宿主颜色与深度叠层、无效 Alpha、低分辨率回退与 GL 绑定恢复。移除统计读回后的 RTX 5070 帧时间待复测。

### NVIDIA 水面与水下介质移植

- **Upstream Reference** NVIDIA Minecraft `40584e2c5b849806b9c63341bac8b919dbe71b93`、水面法线生成 `3e09f37e82c721b3b9c948d4120d5d7ad81e8485`、发行 `v0.1.1`（`7d2ba9f18415a6b518b9824a3b8faa79da0d96ac`）。公开 Runtime `ad3e9e99fd2295235fd97bb0bf40fc8499a656c1`，发行 Runtime `a00da12a` / C API `0.16.1`，Angelica 2.2.43 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。
- **Reference Files** `BlockTextureManager#buildWaterMaterials,generateWaterNormalTexture`、`RemixRenderer#updateCameraMedium`、`ConfLayerDriver#buildStaticLayerTable,update`、`packaging/rtx-remix/mods/minecraft-logic/confs/water.conf`。核对发行 JNI 的 `SetCameraMediumMaterial` 和配置层函数。 [水面材质](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/40584e2c5b849806b9c63341bac8b919dbe71b93/renderer-core/src/com/nvidia/rtxremix/minecraft/texture/BlockTextureManager.java#L706) · [水下配置](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/40584e2c5b849806b9c63341bac8b919dbe71b93/packaging/rtx-remix/mods/minecraft-logic/confs/water.conf)
- **Porting Strategy** 普通水复用上游折射率、透射颜色、测量距离与 10 格法线贴图比例。优先读取发行配套的 12×10、20 FPS NVIDIA 法线翻页图。水下使用独立的中性相机介质和 NVIDIA 水下体积配置层。入水时以实际相机位置和水面角点计算归属，出水、世界切换和关闭时清除介质并撤销配置。主场景继续合成水下及出水方向的水面，成功接管后跳过宿主水下纹理叠层。
- **Required Differences** 发行版 JNI 包含相机介质和配置层导出，`generateWaterNormals` 从 `3e09f37` 起新增，需要配套 JNI。本轮使用该发行原有 DDS 与程序法线回退。Minecraft 1.7.10 用 `RenderBlocks#getLiquidHeight` 的角点高度、网格对角线和当前相机坐标替代 `Camera#getFluidInCamera`，按注册的原版静水和流水判断。冷水、沼泽水保留独立透射参数。水下继续通过混合合成验证实际覆盖。
- **Tests** 独立源码复核确认水面三角形、介质激活及清除顺序。发布构建和 252 项 JVM 测试通过，新增用例覆盖斜流水面、叠层水、油和关闭原版水捕获。核对配对 JNI 导出、DDS 尺寸及发布 JAR 中的资源和叠层 Mixin 映射。实际着色与进出水待 RTX 游戏验收。 [兼容性记录](COMPATIBILITY.md#高版本水面与水下介质)

### 远景紫纹与颜色图集

- **Upstream Reference** NVIDIA Minecraft `40584e2c5b849806b9c63341bac8b919dbe71b93` 与图集过滤修复 `e88eb50257c2e288136e43d4d850b44e968b9bdc`。GTNH 配对发行仍为 `v0.1.1` / Runtime `a00da12a`，测试使用 Angelica 2.2.43（`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`）。[NVIDIA #114](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/pull/114)
- **Reference Files** NVIDIA `LabPBRSidecarFilter#run,isSidecar` 在现代 `SpriteSourceList` 中删除同域、同基名的 `_n`、`_s`、`_sss` 项，原始资源仍供 PBR 读取。Forge 1.7.10 `TextureMap#loadTextureAtlas` 遍历已注册的精灵。Angelica `MixinTextureMap_ParallelLoad` 和 `AtlasLoadSession` 复用注册集合，`AtlasPBRLoader#createPBRSprite` 另读伴随图。GTNH `TerrainAtlas#acquire,dilateTransparentRgb` 读取宿主颜色图集并在精灵内部填充透明 RGB，`AtlasMaterials#load,read` 单独读取伴随图。 [上游过滤代码](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/e88eb50257c2e288136e43d4d850b44e968b9bdc/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/texture/LabPBRSidecarFilter.java)
- **Tests** 离线扫描复现包的 250 个模组 JAR 和启用的 5 个资源包，唯一同归档的方块贴图配对为 GregTech `MACHINE_COIL_TRINIUM_FOREGROUND_s`。在独立 QA 实例的标题画面读取实际上传的 `4096×4096` 颜色图集及 24,224 个精灵。线圈基图存在，`_s` 伴随图未拼入。图集中共有四个带 `_n` 或 `_s` 后缀的独立精灵，分别是 Automagy 的方块方向图和 Modern Markings 的字母图。
- **Porting Strategy** 保留 1.7.10 的按注册项拼接与独立 PBR 读取。NVIDIA #114 的过滤入口针对现代 Minecraft 图集的目录枚举，本次复现包未触发它解决的故障。未修改渲染或材质代码。
- **Required Differences** 在实际 mip 0 图集上做离线盒式降采样，`stone` 邻域有紫色的 Thaumcraft 污染草贴图，`minecraft:stone` 邻域也检出紫色 CTM 图块。两张石头基图均为灰色，降采样已能在其边缘采样邻域产生紫色样本。这证明共享图集存在跨精灵采样的条件，游戏远景紫纹还需通过原生 RTX 输出与终帧的同机位对照归因。配对的 `TextureFromMemoryInfo` 接收单级像素，mip 由 Runtime 生成。NVIDIA #114 也记录了 UV bounds looping 无法限制低级 mip 的取样范围。

#### 独立石头 mip 链实验

- **Upstream Reference** NVIDIA Minecraft `40584e2c5b849806b9c63341bac8b919dbe71b93`，公开 Runtime `ad3e9e99fd2295235fd97bb0bf40fc8499a656c1`，配对 `v0.1.1` / `a00da12a`，Angelica 2.2.43 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。
- **Reference Files** NVIDIA `BlockTextureManager` 的颜色图集上传、`LabPBRSidecarFilter` 和配对头文件的 `TextureFromMemoryInfo`。GTNH 使用 `TerrainAtlas#acquire`、`AtlasMaterials#load`、`StoneSpriteTexture` 及 `TerrainScene#uploadLayer`。
- **Porting Strategy** C。接着沿用 Runtime 的纹理上传和 mip 生成。读取原版石头实际绑定的已上传精灵，单独上传方形、全不透明的 mip 0 区域，并把完全落在该精灵内的普通实心四边形映射到独立纹理。网格仍由原有地形流程提交。
- **Required Differences** 配对 ABI 从内存接收单级像素。当前包的普通相邻精灵也能在共享图集的低 mip 互相污染，剔除 LabPBR 伴随图不能解决这类邻接。仅隔离静态且没有有效法线、镜面或其他 PBR 侧图的石头。动态图、相邻材质、跨界 UV、PBR 石头以及从低级 mip 开始读取的图集沿用原材质。核对原生调用、图集上传和重载后网格、材质、纹理的释放顺序。

- **Tests** 254 项 JVM 测试、发布打包和 RTX 5070 OpenGL 离屏探针通过。独立复核确认上游上传复用、实际精灵匹配、PBR 回退和资源释放顺序。原生 720p Pass 0 实机对照确认石头网格使用独立材质。远处红线经深度和射线对齐定位为 GregTech 红色花岗岩。隔离保持实验开关，原始紫纹待复现。[对照结果](COMPATIBILITY.md#远景石头-mipmap-隔离实验)

### Angelica Pass 0 提前交付颜色和深度

- **Upstream Reference** NVIDIA Minecraft `40584e2c5b849806b9c63341bac8b919dbe71b93`，公开 Runtime `ad3e9e99fd2295235fd97bb0bf40fc8499a656c1`，当前配对 `v0.1.1` / `a00da12a`，Angelica 2.2.43 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。
- **Reference Files** NVIDIA [`WorldRendererMixin#rtxremix$skipVanillaTerrainLayer`](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/40584e2c5b849806b9c63341bac8b919dbe71b93/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java#L499) 与 `RemixWeatherRenderer.DepthSeeder#seed`。Angelica `CeleritasWorldRenderer#drawChunkLayer`、`AngelicaRenderSectionManager#renderLayer` 和 `GLSMDraws#glMultiDrawElementsBaseVertex`。
- **Porting Strategy** 最小适配。`RemixSession#tryAngelicaPass0` 在第一层不透明宿主地形进入前提交一次当前原生帧。`TerrainComposite#drawPass0` 核对原生输出尺寸、Alpha、深度后直接输出颜色和深度。既有固体和镂空层绘制进入 GL 反向条件绘制，当 RTX 画面未写入或深度无效时在同帧按原顺序绘制。结果只由 GPU 消费。此路径省去地形预览和终帧全屏快照，宿主提交和兼容资源仍用于当帧回退。
- **Required Differences** 原版 1.7.10 的后续宿主阶段需要地形深度。首版只针对受支持、无遮挡模式的 Angelica 主世界，要求第一人称、无额外加载实体或方块实体、无降水、无可见透明层，以及对应 GPU 网格版本完整。Native Present、颜色和主深度原生分辨率是启用条件。在 `-Drtxremix.gtnh.directRtxOutput=true` 下默认尝试提前接管，可用 `-Drtxremix.gtnh.angelicaPass0Handoff=false` 单独关闭。`early pass-0 candidates` 表示已送入 GPU 决策的帧。下一步验证游戏内混合内容、回退与条件绘制的实际成本。
- **Tests** 发布构建、251 项 JVM 用例和 CPU Shaderc OpenGL 目标编译通过。离屏夹具覆盖连续两层宿主绘制的跳过，以及前一帧成功后当前帧未写入时颜色和深度的同帧回退。RTX 3060 Laptop 游戏内确认纯不透明场景的原生直出，3 个截图帧的 GPU 判定通过。测试模组仅在这三帧读取查询，发布包内没有这段读取。远处细紫纹、混合场景回退、帧时间与 RTX 5070 实机验收待完成。 [实机记录](COMPATIBILITY.md#angelica-地形直接输出-rtx-颜色)

#### 远墙与区段覆盖

- **Upstream Reference** NVIDIA RTX Remix Minecraft main 347c394e0753360540daa7724cc373cb57aff98e、v0.1.1 7d2ba9f18415a6b518b9824a3b8faa79da0d96ac / Runtime a00da12a，公开 dxvk-remix d454fd0814f84cfd92390469da998732fea20c02，Angelica 2.2.43 2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6。
- **Reference Files** NVIDIA versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin#rtxremix$skipVanillaTerrainLayer，renderer-core/src/com/nvidia/rtxremix/core/RendererFrameCoordinator#beginPrimaryTerrainCapture 和 ChunkManager#coversOpaque。Angelica src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer#drawChunkLayer。
- **Porting Strategy** B。复用原地形版本与资产检查。431d210 的特效底色请求提前返回 false，跳过整层验证。改为保留底色并继续验证。验证成功后宿主地形使用完整覆盖路径，共用的区段表只过滤宿主天空位置的额外射线。真正缺少区段时保留逐区段验证。
- **Required Differences** E。GTNH 先绘制机器背景，低分辨率主深度可能在夜间远墙内留下孤立天空样本。原有单侧轮廓修复只处理相邻天空的像素。内部漏采增加反方向同平面检查，使用已验证的临近射线，再判断量化边界。未写入帧、宿主叠层和待处理区段仍受保护。当运行时提供与宿主一致的可见面和全分辨率深度后可移除。
- **Tests** 265 项 JVM 测试和 RTX 5070 RenderOwnershipProbe 通过。包括墙内中心漏采、区段交界、待处理前景和完整地形叠加天空区段过滤。离屏用例验证合成逻辑，不能由截图直接确定实机白点的深度。

#### 低分辨率深度与机器背景

- **Upstream Reference** NVIDIA RTX Remix Minecraft main 347c394e0753360540daa7724cc373cb57aff98e、v0.1.1 7d2ba9f18415a6b518b9824a3b8faa79da0d96ac / Runtime a00da12a，公开 dxvk-remix d454fd0814f84cfd92390469da998732fea20c02，Angelica 2.2.43 2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6。
- **Reference Files** NVIDIA versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin#rtxremix$skipVanillaTerrainLayer，renderer-core 的 RendererFrameCoordinator#beginPrimaryTerrainCapture。Angelica src/main/java/com/gtnewhorizons/angelica/rendering/celeritas 下 CeleritasWorldRenderer#drawChunkLayer、AngelicaChunkBuilderMeshingTask 的 globalBlockEntities 和 culledBlockEntities 分流。核对发行 JAR 的 RenderSectionManager#getSectionsWithGlobalEntities 和 ChunkRenderList#getSectionsWithEntitiesCount。
- **Porting Strategy** B。复用已有逐区段路径。直出实验在非水下、深度尺寸与目标不匹配且存在全局或可见方块实体时保留 Angelica 底色。即使所有区段更新完成也继续用同一覆盖表，避免宿主动画底色从地形换成天空，以及开放天空处的额外 RTX 几何突然出现。原生深度仍走原来的校验。
- **Required Differences** E。1.7.10 中宿主特效可以混合颜色而不写深度。全局实体列表是保守判断，可能增加颜色写入。待特效由上游场景完整接管后移除。降分辨率时，远处平台紧邻天空的末行缺少双侧深度梯度。沿反方向检查三个像素的窗口深度是否共面，再验证候选射线、区段、透明遮挡和叠层。没有可靠来源时保留原回退。等运行时提供匹配的全分辨率深度后可移除。
- **Tests** AngelicaBackgroundTest 覆盖入口及跳过列表检查的路径。RenderOwnershipProbe 在 RTX 5070 模拟远处斜面末端命中和未命中交替，旧版断言失败，新版通过。另测近景、特效、待更新和已完成区段。离屏测试模拟降分辨率深度，不运行 DLSS 或帧生成。现场仅观察旧版，未对新版本作实机结论。

#### 动画叠层与背景闪烁

- **Upstream Reference** NVIDIA RTX Remix Minecraft main 347c394e0753360540daa7724cc373cb57aff98e、v0.1.1 7d2ba9f18415a6b518b9824a3b8faa79da0d96ac / Runtime a00da12a，公开 dxvk-remix d454fd0814f84cfd92390469da998732fea20c02，Angelica 2.2.43 2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6。
- **Reference Files** NVIDIA versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin#rtxremix$skipVanillaTerrainLayer，Angelica src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer#drawChunkLayer，GTNH RemixSession#checkpointPrimaryTerrain、TerrainComposite#draw 和 DirectFrameProof#pixelUncovered。
- **Porting Strategy** B。上游取消已覆盖的地形层。GTNH 仍保留颜色用于同帧回退。整帧校验被动画叠层拒绝时，继续对已覆盖且未被覆盖绘制修改的像素使用 RTX 地形着色。
- **Required Differences** E。旧实现把保留颜色误判为未确认覆盖，深度不同的背景随整帧校验和局部覆盖状态换色。快照分别记录是否确认地形和是否保留颜色。保留颜色时禁用实体仅深度优化。局部覆盖仍查询区段表，未写入像素和叠层保留原有检查。宿主不再参与混合绘制后可移除。
- **Tests** 2ce77de 在 RTX 5070 RenderOwnershipProbe 的远处区段就绪及原生分辨率动画回退两项均出现背景换色。新版通过两项及 263 项 JVM 测试。原生测试交替 32 帧，分别断言背景、叠层及深度。离屏测试未运行 DLAA 和帧生成，未确认实机该机器是否还有独立动画问题。

#### 夜间叶缝与天空

- **Upstream Reference** NVIDIA RTX Remix Minecraft main 347c394e0753360540daa7724cc373cb57aff98e、v0.1.1 7d2ba9f18415a6b518b9824a3b8faa79da0d96ac / Runtime a00da12a，公开 dxvk-remix d454fd0814f84cfd92390469da998732fea20c02，Angelica 2.2.43 2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6。
- **Reference Files** NVIDIA versions/1.21.1/minecraft/main/ 下 resources/assets/rtx-remix-renderer/shaders/sky_atmosphere.comp#reduceAndComposeSky、java/com/nvidia/rtxremix/minecraft/sky/AtmosphericSkyGenerator#atmosphereScatteringScale 和 mixin/WorldRendererMixin#rtxremix$skipVanillaTerrainLayer。Angelica src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer.java#drawChunkLayer。
- **Porting Strategy** B。沿用现有大气计算、环境照明和星月绘制。GTNH 在地形之前绘制可见天空。普通合成的异步查询确认地形后才允许 Angelica 提前直出，避免一直跳过确认步骤。
- **Required Differences** E。GTNH 的同一帧缓冲还承担 Angelica 裁剪层和条件回退。仅 SkyAtmosphere 已绘制且太阳高度分量低于 -0.04 时记录本帧目标和颜色附件。直出遇到远平面，或混合路径在边缘恢复后仍未命中时，保留已有像素。整帧无命中仍允许宿主绘制。跨帧、换附件、水下及无大气时不继承该标记。等 Runtime 可提供相同的可见天空且不再与宿主分阶段合成时移除此桥接。
- **Tests** RenderOwnershipProbe 使用白色环境贴图验证叶缝、地形深度、叠层、颜色附件替换、跨帧重置和全空帧条件回退。实机范围见 [兼容性记录](COMPATIBILITY.md)。

#### 水下叠层与 Angelica 绘制

- **Upstream Reference** NVIDIA RTX Remix Minecraft main 347c394e0753360540daa7724cc373cb57aff98e、v0.1.1 7d2ba9f18415a6b518b9824a3b8faa79da0d96ac / Runtime a00da12a，公开 dxvk-remix d454fd0814f84cfd92390469da998732fea20c02，Angelica 2.2.43 2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6。
- **Reference Files** NVIDIA versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft 下 RemixRenderer#updateCameraMedium 和 mixin/WorldRendererMixin#rtxremix$skipVanillaTerrainLayer、发行 rtxremix-java/native/remixbridge.cpp 的 SetCameraMediumMaterial。Angelica src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer#drawChunkLayer。配对 JNI 和 Runtime 不变。
- **Porting Strategy** B。水下介质由视点决定。ItemRendererOverlayMixin 仅在本帧成功合成、相机介质生效、存在地形快照和已提交的地形、合成器曾确认地形像素，且全覆盖或识别出有效局部覆盖时抑制原版水下叠层。每帧重置局部状态，不跨帧延迟出水。未识别的列表、无可用地形或失败帧仍保留宿主叠层。
- **Required Differences** C。GTNH 仍需 Angelica 构建网格并提供实体和水面的遮挡深度。水下无法整帧直出，已完整覆盖且共享图像就绪时省去宿主地形颜色。兼容合成中仅跳过已识别且确实为空的透明列表。原生分辨率直出实验沿用已有 Pass 0 资格、当帧 GPU 校验和条件回退。实体、透明层及未覆盖内容仍限制提前接管。完整场景接管后可移除宿主深度桥接。
- **Tests** 263 项 JVM 测试通过，包含 UnderwaterLookTest 的部分覆盖、失败回退和出水用例。RTX 5070 离屏验证条件回退、透明归属和深度。实机见 [水下转向对照](BENCHMARKS.md#水下转向与区块更新)。待 Gemini 交叉复核。

#### Pass 0 资格条件与全屏复制审计

源码审计沿用本节同一组上游提交。NVIDIA `RemixRenderer#compositeHostOutput` 调用 `MinecraftOpenGlGraphicsIntegration#compositeOutput`，由 `TextureOverlay#render` 显示 RTX 颜色后执行宿主后置绘制。`RemixWeatherRenderer.DepthSeeder#seed` 为天气一次性写入 RTX 深度。`MinecraftOpenGlGraphicsIntegration#present` 的 `copyHostFramebuffer` 仍承担最终含宿主叠层画面的跨 API 提交。

| 本地资格条件 | 用途与后续放宽边界 |
| --- | --- |
| `tryAngelicaPass0` 核对 Native Present、共享图像标记、前一帧尺寸 | 当前帧在 `compositeOpaque` 复查颜色及主深度全尺寸，`DirectFrameProof#check` 在 GPU 上核验整帧。缩放模式需要可供后置宿主使用的目标尺寸深度，不能只放宽比较。 |
| `CeleritasTerrainCoverage#covers` 核对可见绘制列表、实例、网格版本与纹理覆盖 | `coversOpaqueWithoutOptics` 和 `hasEmptyTranslucentDraw` 共同排除 Pass 0 镂空玻璃、Pass 1 水和未知层。未来可以接受已作为同帧 RTX 场景提交且不需要宿主颜色的透明层，仍需检查所有可绘制区块的覆盖。 |
| 第一人称、同一相机实体、无额外加载实体或方块实体 | 现有实体及 TESR 捕获发生在宿主后续绘制阶段。在 RTX 世界提交前取得完整实体数据和变换之后，才可按对象的实际颜色归属放宽。仅按视锥放行会漏掉参与阴影、反射的场景对象。手持物另有采集及相机约束。 |
| 主世界、无自定义天空、无降水 | 当前早期输出只验证原生颜色和深度交付。允许降水或自定义天空前，先按上游顺序明确后置绘制和深度来源。 |
| `TerrainComposite#drawPass0` 核对主帧缓冲附件、活动查询、裁剪距离与多边形模式 | 当前帧无法完成整屏写入时，条件绘制应继续执行两层 Celeritas 宿主绘制。该检查应与共享图像 Alpha 校验一起保留。 |

| `TerrainComposite` 全屏复制 | 早期直出覆盖时的处理 |
| --- | --- |
| `captureTerrainPreview` 地形 RGB 和深度，各 1 次 | `renderHostOpaqueTerrain` 看到 `pass0Target` 后不拍地形快照。低分辨率、部分覆盖、尚需 Clear Glass 覆盖证据的混合路径仍使用。 |
| `checkpointLateRaster` 宿主后置阶段前的 RGB 和深度，各 1 次 | 早期已消费帧，`afterEntities` 没有待延后的场景。混合路径使用这份数据保护实体和其他宿主叠层。 |
| `draw` 的终帧 `rasterColor` 和 `depthCopy`，各 1 次 | `EARLY_PASS0` 分支直接采共享颜色和深度。普通的终帧直出候选仍需两份快照供 GPU 检查及同帧混合回退。 |
| `captureDeferredTranslucency` 与手持背景 | 透明颜色仍由宿主绘制时有最多 4 次透明阶段复制。仅写深度已省下绘制后的颜色复制。全透明层由 RTX 同帧拥有后才可省去这些快照。手持背景有独立颜色和深度检查。 |
| `GlInterop#copyFromFramebuffer` | 当前 Native Present 仍需要把包含 HUD 和兼容层的最终 GL 帧交还 Runtime。上游也执行这一步。 |

现有 Pass 0 路径省去前三组每组两份的全屏快照，具体收益取决于同机位对照帧原来命中哪些混合阶段。下一项源码实现可先将资格检查按输出、场景和宿主 GL 状态拆成直接可诊断的分支，沿用 CPU 已有信息和现有 GPU 判断。场景优先接入一个能在提交前保证采集完整的对象类别，再扩大覆盖。此审计只核对源码及调用顺序。

#### Pass 0 混合场景的回退顺序

沿用本节记录的版本。NVIDIA 的 `WorldRendererMixin#rtxremix$skipVanillaTerrainLayer` 和 `RemixRenderer#renderBlockEntityInPlace` 依赖该版本的世界绘制与实体采集流程。GTNH 1.7.10 继续以 Angelica `CeleritasWorldRenderer#drawChunkLayer` 为地形入口，借实际绘制列表和客户端世界状态判断早期提交资格。

1. `CeleritasTerrainDrawMixin` 在固体和镂空地形原本绘制之前调用 `RemixSession#tryAngelicaPass0`。水与染色玻璃主要由 `CeleritasTerrainCoverage#hasEmptyTranslucentDraw` 处理，只允许受支持且实际为空的 Pass 1 列表。驻留区块的清玻璃可来自 Pass 0，此时 `ChunkManager#coversOpaqueWithoutOptics` 仍检查区块版本、具有有效覆盖的网格及光学材质或回退网格。箱子由 `loadedTileEntityList` 检查，范围是客户端已加载对象。
2. 场景资格未满足时，早期调用在 `submitCapturedOpaque` 之前返回。原生尺寸下 `drawAngelicaOpaqueTerrain` 保留 Celeritas 的地形颜色与深度，`checkpointPrimaryTerrain` 拍摄这两份数据。`EntityRendererMixin` 随后执行宿主实体和方块实体绘制。箱子的已有采集路径在此收集模型，参与后续场景发布。`afterEntities` 在晚期检查点成功时保留待提交场景。
3. `drawAngelicaTranslucency` 用实际 Pass 1 列表记录半透明区块版本和绘制前后数据。`publishTerrain` 在版本、覆盖和材质可用时提交水和染色玻璃，并用地形预览提交清玻璃。`publishEntities` 提交箱子。`beforeRenderLast` 通常在宿主后置阶段之前触发 `submitCapturedScene(true)`，由 `compositeOpaque` 使用透明遮罩、已提交箱子的模型深度及宿主快照合成。缺少覆盖时保留对应的宿主绘制。晚期检查点失败时仍有 `afterEntities` 的兼容提交。
4. GPU 拒绝早期输出是另一条路径。已进入早期候选的帧可通过 `TerrainComposite#drawPass0Fallback` 条件执行宿主地形绘制。`early pass-0 candidates` 记录提交候选，GPU 结果仍由 GPU 消费。水、玻璃和箱子的验收针对第 1 步的场景资格，以及第 2 至 3 步的画面连续性。 [验收清单](COMPATIBILITY.md#angelica-pass-0-混合场景回退验收)

**验证** `RendererFrameCoordinatorTest` 与 `RendererSceneTest` 共 30 个 JVM 用例通过，覆盖晚期提交、目标切换、区块版本与清玻璃排除早期覆盖。GTNH 2.9.0 的混合场景画面与计数变化待实机补录。

#### Native Present 分段计时

- **Upstream Reference** NVIDIA RTX Remix Minecraft main 347c394e0753360540daa7724cc373cb57aff98e、发行 v0.1.1 7d2ba9f18415a6b518b9824a3b8faa79da0d96ac / Runtime a00da12a、公开 dxvk-remix d454fd0814f84cfd92390469da998732fea20c02。LWJGL3ify 3.0.42 9de770ffe669b1b3912ae7e972e9da3bc0ac8653，Angelica 2.2.43 2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6。
- **Reference Files** 上游 versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft 下 gl/MinecraftOpenGlGraphicsIntegration#present、gl/GlInterop#copyFromFramebuffer 和 profiling/ProfileScope#begin。发行 rtxremix-java/native/remixbridge.cpp 的 RemixBridge_present 将 Java 等待选项写入 native/include/remix_c.h 定义的 PresentInfo。公开 Runtime 头文件未给出配对实现。LWJGL3ify src/main/java/me/eigenraven/lwjgl3ify/client/MainThreadExec#runOnMainThread,futureGet 在 Future 完成后返回。
- **Porting Strategy** B。保留上游 GL 成品帧交接和 Present 顺序，复用每个会话的呈现回调。裁剪和 sRGB 已关闭时跳过相应的禁用调用，恢复逻辑不变。测试夹具核对等待选项后，正式包沿用上游 0。
- **Required Differences** E。旧版 SDL 父窗口和 Vulkan 子窗口需要主线程同步派发。上游 ProfileScope 的 Remix.Present 使用 JFR/Tracy 作用域，未区分跨线程派发和返回。NativePresentTiming 在同步调用两端及内部取四次时间，仅记录成功的可见窗口提交。分位数在请求状态时计算。若宿主与上游统一为同线程呈现，可移除派发和返回计时。
- **Tests** 260 项 JVM 测试通过，含时间分段、滚动覆盖及异常传播。RTX 5070 离屏回归通过。实机换序对照见 [基准](BENCHMARKS.md#2026-12-12-native-present-分段计时)。待 Gemini 交叉复核。

#### 独立水面与箱子合成

- **Upstream Reference** NVIDIA RTX Remix Minecraft main 347c394e0753360540daa7724cc373cb57aff98e、v0.1.1 7d2ba9f18415a6b518b9824a3b8faa79da0d96ac / Runtime a00da12a，公开 dxvk-remix d454fd0814f84cfd92390469da998732fea20c02，Angelica 2.2.43 2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6。
- **Reference Files** NVIDIA versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft 下 mixin/WorldRendererMixin#rtxremix$skipVanillaTerrainLayer 和 gl/MinecraftOpenGlGraphicsIntegration#compositeOutput,present。发行 rtxremix-java/src/com/nvidia/rtxremix/RemixAPI#present 与公开 public/include/remix/remix_c.h 的 PresentInfo 分开核对。Angelica early/celeritas/terrain/MixinRenderGlobal 分层提交地形。
- **Porting Strategy** B。上游先接管地形再追加宿主绘制。GTNH TerrainComposite#draw 中独立水面直接输出或丢弃，独立箱子仅在形状匹配后独占颜色。两者跳过宿主颜色快照和纹理单元 6 的操作。整帧校验通过时只读取直出所需的 RTX 深度。
- **Required Differences** C。旧版宿主实体和透明几何未全部接管，继续比较实体前深度、当前深度及遮罩。若以后引入宿主混色，须恢复颜色采集。晚期混合、地形预览、手部、天气和同帧回退保持现有输入，待场景覆盖完整后移除独立路径。保留发行信号量和呈现顺序。
- **Tests** JVM 257 项通过。RenderOwnershipProbe 在 RTX 5070 验证可见与遮挡像素以及原始白色快照，旧包在快照断言失败，新包 D24、D32F 均通过。另测 1440p 离屏和 GTNH 720p Native Present，见 [基准](BENCHMARKS.md#2026-12-12-独立箱子和水面合成)。待 Gemini 交叉复核后再合入。

#### 同帧地形调度与深度快照复用

- **Upstream Reference** NVIDIA Minecraft `40584e2c5b849806b9c63341bac8b919dbe71b93`、公开 Runtime `ad3e9e99fd2295235fd97bb0bf40fc8499a656c1`、发行配对 `v0.1.1` / `a00da12a`，Angelica 2.2.43 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6` / Celeritas 2.5.14-GTNH。
- **Reference Files** NVIDIA `ChunkManager#updateVisibleChunks` 推进一次地形帧并调用 `ColumnPublicationOrchestrator#beginFrame,installReadyMeshes`。`WorldRendererMixin#rtxremix$skipVanillaTerrainLayer` 在宿主地形开始前决定归属，`MinecraftOpenGlGraphicsIntegration#compositeOutput,present` 保留后置宿主绘制与跨 API 呈现。
- **Porting Strategy** B。GTNH 在外层世界绘制开始时重置地形预算，覆盖检查和场景发布共享各 4 个上传、异步准备和补采名额，并共用一轮到期网格释放。Pass 0 资格只在首个宿主不透明绘制前判定，Pass 1 查询遇到首个有效绘制就返回。宿主深度在合成前后相同时，当前合成、天气与后续实体和透明层共用一次写入，保留宿主的深度格式。
- **Required Differences** 兼容合成仍需分阶段观察宿主深度。会改变深度的树叶绘制以及手部背景继续按阶段留存，后续阶段使用独立的暂存纹理。区块卸载及构建世代在两处原有入口继续核验。Pass 0 保留提交时的区块版本复查和 GPU 同帧回退。
- **Tests** 257 项 JVM 测试通过，回归覆盖两个入口共用预算、异步准备、补采以及下一帧的网格退役。RTX 5070 OpenGL 离屏探针覆盖 D24、D32F、晚期深度更新和 Pass 0 同帧回退。GTNH 2.9.0 原生 720p 同一机位验证纯不透明场景、染色玻璃回退和移除后的直出恢复。 [实机记录](COMPATIBILITY.md#angelica-地形直接输出-rtx-颜色)

### Angelica 直出实验在低分辨率下的颜色归属

- **Upstream Reference** NVIDIA Minecraft `40584e2c5b849806b9c63341bac8b919dbe71b93`、公开 Runtime `ad3e9e99fd2295235fd97bb0bf40fc8499a656c1`、发行配对 `v0.1.1` / `a00da12a`、Angelica 2.2.43 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。
- **Reference Files** `WorldRendererMixin#rtxremix$skipVanillaTerrainLayer` 按当前渲染路径确定宿主地形颜色归属，`RemixWeatherRenderer.DepthSeeder#seed` 提供后续绘制用的深度。上游 `9fc4800` 的共享图像 Alpha 标记同时保护合成和天气。本地沿用 `TerrainComposite#drawTerrain` 已有的镂空边缘和部分覆盖分支，包括 `c2206c8` 与 `923263b`。
- **Porting Strategy** 兼容桥接。`RemixSession#drawAngelicaOpaqueTerrain` 在区块覆盖不全、共享图像预热或颜色和深度尺寸允许尝试直出时保留宿主颜色。完整覆盖的低分辨率帧复用既有地形深度绘制及颜色归属。`checkpointPrimaryTerrain` 记录本帧实际绘制模式，`compositeOpaque` 仅在已经保留完整回退颜色时尝试终帧直出。已标记的共享图像继续通过 GPU 校验 Alpha，包含低分辨率混合合成和天气。
- **Required Differences** GTNH 1.7.10 的兼容合成仍依赖宿主深度。Angelica Pass 0 的原生尺寸校验和 GPU 同帧回退继续独立于低分辨率混合。GTNH 2.9.0 用户日志两次显示 `early pass-0 candidates = 0`，DLSS Quality 的主深度分别为 377×291、362×291，直出开关仍使已覆盖的地形恢复宿主上色并绕过既有镂空边缘路径。
- **Tests** 交叉审查核对了区块覆盖不全时的宿主颜色以及 Alpha 保护。离线发布构建和 251 项 JVM 用例通过。离屏夹具已编译，增加检查低分辨率地形启用 Alpha 防护后仍保留镂空边缘取色，并拒绝共享图像中未写入的颜色。游戏内 DLSS Quality 昼夜复测通过大面积植被亮边项，清晨坡面细亮线待定位。 [复测记录](COMPATIBILITY.md#angelica-地形直接输出-rtx-颜色)

[Angelica 职责与性能审计](ANGELICA_FUNCTION_AUDIT.md) 补充了 Angelica 2.2.43 内嵌 Celeritas `2.5.14-GTNH` 的具体提交、CPU 区块构建与 GL 上传边界、实体模板留驻，以及光栅可见性影响 RTX 构建范围的证据。后续所有权迁移先复用现有区块调度与模组求值，验证视锥外场景覆盖和同帧回退，再逐步省略独占层的 GL 绘制、上传和透明排序。

### 手持、实体及瞬时 RTX 光源

- **Upstream Reference** NVIDIA Minecraft `40584e2c5b849806b9c63341bac8b919dbe71b93`，公开 Runtime `51cd562e745ad7ff7951e4e3e93eaad7b0227cb0`，仍使用 `v0.1.1` / `a00da12a` 发行配对。Angelica 2.2.43 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。
- **Reference Files** NVIDIA `LightManager#updateEntityLights,itemLightSpec,submitEntityLight`、`light/RetainedLightRegistry#touch,endFrame,draw`，配对头文件的 `LightInfoSphereEXT`、`CreateLight` 和 `DrawLightInstance`。Angelica `DynamicLights#getLuminanceFromItemStack,updateAll,processChunkRebuilds`。 [上游实体光源](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/40584e2c5b849806b9c63341bac8b919dbe71b93/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/light/LightManager.java)
- **Porting Strategy** B。保留上游按实体槽登记、更新球形灯并在帧末退役缺席槽的顺序。GTNH 的 `EntityLights` 使用现有 `RetainedLightRegistry`，在 `RemixSession#prepareEnvironment` 和原生提交之间发布状态。Angelica 的纯物品发光查询提供元数据及模组接口，灯光更新只经过原生 RTX。
- **Required Differences** 1.7.10 的实体列表、手部位置和 Origin Rebase 由宿主适配。瞬时光使用客户端 `Explosion#doExplosionB` 与 `EntityLightningBolt` 的活跃状态。熔炉矿车适配从服务端同步的 DataWatcher 槽读取状态，跳过客户端 tick 为原版燃料计数更新同一槽的回调。已核对 GTNH 2.9.0 的 Extra Utilities 1.2.12、Et Futurum 2.6.65-GTNH 和 Angelica 2.2.43 JAR。 `AngelicaDynamicLightsMixin` 保留原有重建抑制。
- **Tests** 离线构建及 251 项 JVM 测试通过。RTX 5070 在 GTNH 2.9.0、Angelica 2.2.43 及 2560×1440 原生输出下通过 22 项客户端场景检查。包括移动和换手、远端玩家模型、矿车服务端状态同步、爆炸和闪电点亮及退役。各检查点均为 89 个驻留区块段和 0 个排队区块段。 [实机记录](LIGHT_SOURCES.md#动态光源)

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

### BuildCraft 原油与原版水直接接触（B，流体身份边界闭合）

- **Upstream Reference** NVIDIA Minecraft `main`（`d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8`）与发行配对 `v0.1.1`（`7d2ba9f18415a6b518b9824a3b8faa79da0d96ac`，C API `0.16.1` / Runtime `a00da12a`）；公开 `dxvk-remix` `main`（`0f4d2788af8667965f3c417c3d79846e632cb53e`）核对单比特 `insideMedium` 介质切换语义；Angelica `2.2.43`（`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`）、Forge `1.7.10-10.13.4.1614` 与 BuildCraft `7.1.65`（`b711905ffce9867fa1c3d2e6154d95de6597f732`）。
- **Reference Files** NVIDIA `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/terrain/capture/BlockQuadEmitter.java#emitFluidQuads`（按流体身份 `!neighborFluid.isSame(fluid)` 决定顶、底及四侧朝外面）；`dxvk-remix` `path_state.slangh#PathState`、`translucent_surface_material_interaction.slangh#translucentSurfaceMaterialInteractionCalcRelativeRefractiveIndices,translucentSurfaceMaterialInteractionCalcSpecularTransmissionSample`、`integrator.slangh#evalMediumChange`、`geometry_resolver.slangh` 与 `integrator_indirect.slangh`（无嵌套介质栈，外部光线启用 `RAY_FLAG_CULL_BACK_FACING_TRIANGLES`，介质内关闭背面剔除以退出体积）；1.7.10 `BlockLiquid#shouldSideBeRendered`、`RenderBlocks#renderBlockLiquid,getLiquidHeight`；Forge `BlockFluidBase#shouldSideBeRendered`、`RenderBlockFluid#renderWorldBlock,getFluidHeightForRender`；BuildCraft `BuildCraftEnergy#preInit`（原油方块使用 `Material.water`）。本地对应 `WaterOilContactFaces`、`TerrainOptics#touchesUnsupportedVanillaWater,modFluidLayer`、`TerrainScene`、`TerrainSurface`、`WorldRendererMixin`、`CeleritasTranslucentCapture`、`CeleritasTranslucentProvenance`、`CeleritasTranslucentMeshingMixin`、`RenderRegionManagerMixin`、`RemixClient`。
- **Porting Strategy** B（最小差异适配）。固定 C API `0.16.1` / Runtime `a00da12a` 仅有单比特 `insideMedium` 与单个 `mediumMaterialIndex`，无法安全表达“一侧开口的单共用界面”；但可安全表达彼此分离的闭合介质体积（与现有水/玻璃、水/冰、异色染色玻璃共用 `TerrainMediaSnapshot` + `TranslucentMediaBoundary.separateMedia`）。保留宿主 `BlockLiquid#shouldSideBeRendered` 不变，新增纯逻辑 `WaterOilContactFaces` 复用上游流体身份邻面规则，仅为接触 BuildCraft 原油的原版水方块补发缺失的单面朝外水侧边界（水平面沿用 `0.001` 内缩与 `RenderBlocks#getLiquidHeight` 角点高度，与原油 `0.001` 内缩朝外面形成 `0.002` 格间隙；上下堆叠顶/底面经 `TranslucentMediaBoundary` 分离 `MEDIA_GAP`，与原油底/顶面形成 `0.001244` 格间隙）。将 `TerrainOptics` 回退门槛收窄为 `touchesUnsupportedVanillaWater`（仅当接触的原版水被禁用或配置为 `host_raster` 时回退；Celeritas 仍要求开启来源校验并验证 `buildTime` 与 3×3×3 邻域一致）。
- **Required Differences** 1.7.10 仍由宿主 `RenderBlocks` 绘制水面顶面，故合成水侧面的角点高度必须与 1.7.10 `RenderBlocks#getLiquidHeight`（按 `Material.water` 采样）严格一致，才能与宿主水顶面无缝焊接。合成面带 `synthesized=true` 标记：`RemixClient` 核对 Celeritas 透明缓冲字节完整性时排除合成面；`TerrainScene#uploadLayer` 在同区块存在宿主水几何时将合成面设为 `includeInDepth=false`，避免 `GeometryDepthMask` 在高水面邻接低流动原油露边处与宿主光栅深度失配导致 `TerrainComposite` 丢弃；若水方块被原油与实心块完全包围（0 宿主水四边形），则由 `CeleritasTranslucentMeshingMixin` / `WorldRendererMixin` 仍为其保留来源与合成边界并允许 `includeInDepth=true` 以满足 `ChunkManager` 深度契约。Celeritas 关闭 `celeritasTranslucentProvenance` 时原油与油水接触继续安全回退宿主。
- **Tests** 离线 JVM 196 项全部通过（主模块 115，Renderer Core 81），新增 `WaterOilContactTest`（7 组，覆盖静止/流动水平四向、上下堆叠双向、隔玻璃、水平与垂直区块边界、全包围 0 宿主面水体、以及禁水/配置禁用/关闭 provenance/过期 buildTime/邻格修改/未知图块回退，并在 `FORGE`/`COMPACT`/`VANILLA_LIKE` 校验无重叠面与无开口）及 `TerrainOpticsTest#oilTouchingVanillaWaterRequiresEveryTouchingWaterNeighborToBeRtxEnabled`。RTX 5070 实机对比清单见 [原油兼容记录](COMPATIBILITY.md#buildcraft-原油实验)。

### GregTech 输入/输出总线与仓室面板静态贴花（B/C，原生贴花扩展）

后续修正（基于 `fdbb1d7`）：[NVIDIA `05f76125` 的 `DirectQuadWriter#detectOverlays`](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/05f76125bc0b0d89ffc8075e6097640c5ebef5b6/renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/capture/DirectQuadWriter.java#L502) 以材质和共面底图判断贴花。旧版适配需要在已分类的 `MACHINE` 批次执行同样的匹配，因为 `CeleritasTranslucentCapture#captureOpaque` 和 Forge 的 `WorldRendererMixin` 都先重标记 `gt.blockmachines`。沿用现有 `DECAL_STATIC` 和配对 `v0.1.1` Runtime。以 GregTech `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5` 的 `MTEHatchInputBusME#getTexturesActive/Inactive` 及随包 PNG 核对 ME 正面图块。JVM 回归在原实现分别复现机器批次漏分流与 ME 图块漏识别，再验证 Forge、Angelica Compact 和 Vanilla-like 三种布局。

- **Upstream Reference** NVIDIA Minecraft `main`（`d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8`）与发行配对 `v0.1.1`（`7d2ba9f18415a6b518b9824a3b8faa79da0d96ac`，C API `0.16.1` / Runtime `a00da12a`）；公开 `dxvk-remix` `main`（`0f4d2788af8667965f3c417c3d79846e632cb53e`）核对贴花混合与排序；Angelica `2.2.43`（`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`）与 GregTech `5.09.54.265`（`bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`）。
- **Reference Files** NVIDIA `DirectQuadWriter#detectOverlays,isCoplanarOverlappingDecal`、`BlockTextureManager.SpriteEntry#hasTransparency`、`ColumnPublicationOrchestrator#installNextPage,blendExtForCategory`（以 `InstanceCategoryBit.DECAL_STATIC` 与 `textureTimesVertexColorAlphaBlend(1)` 提交）；`dxvk-remix` `resolve.slangh`（`numDecalResolveBins = 4`，按 `decalSortKey` 的 `primitiveIndex` 自底向上叠合，次级光线对 `opacity > 0.95f` 贴花确定保留、半透明边缘蓄水池采样）；GregTech `MTEHatch#getTexture`、`MTEHatchInputBus#getTexturesActive,getTexturesInactive`、`MTEHatchOutputBus#getTexturesActive,getTexturesInactive`、`GTOptionalBlockIconContainer#run`、`SBRWorldContext#renderPositiveZFacing` 等、`GTRenderedTexture#render*`；Angelica `QuadMaterialSelector#select,demote`、`MixinTextureAtlasSprite#celeritas$classifyFrames`；本地 `AtlasMaterials#indexDecalSprite,classifyDecalSprite,isGregTechHatchOverlay`、`TerrainDecals#split,writeBounds`、`TerrainScene#splitSurfaces`。
- **Porting Strategy** B/C。核对 `gregtech-5.09.54.265.jar` 字节码与原始 PNG 确认：`MTEHatchInputBus` 正面按序发射机壳底图（`MACHINE_*_SIDE`，256/256 像素 `A=255`）、`OVERLAY_PIPE_IN`（中心 6×6 为合法不透明深炭黑 RGB `34..81` / `A=255`、1 px 边框 `A=128`、外围 192 像素 `A=0`）、可选 `OVERLAY_PIPE_COLORS[color+1]`（未染色时 `OVERLAY_PIPE_COLOR_NONE` 解析为 `INVISIBLE_ICON` 零绘制；染色时 28 像素边框 `A=128`、228 像素 `A=0`）及 `ITEM_IN_SIGN`（24 像素橙色箭头 RGB `239,121,18` / `A=255`，中心 8×8 全为 `A=0`）。`SBRWorldContext` 仅对 `double` 边界做 `Math.nextUp`/`nextDown`（约 `2.22e-16`），在 `float` / Celeritas `COMPACT` 下完全共面；Angelica 将不透明机壳降级至 `SOLID` 而将叠层留在 `CUTOUT`，导致未进入 `Layer.DECAL` 的叠层与 `FORCE_OPAQUE` 机壳在 `Tlas::Opaque` 的同一 `DrawGroup.OPAQUE` 网格中共面竞争，使 `OVERLAY_PIPE_IN` 在 BVH 平局中丢失而 `ITEM_IN_SIGN` 仍可单独胜出。沿用 `ef5870d` 与 `be28edf` 的原生 `DECAL_STATIC` 通道，在 `AtlasMaterials#classifyDecalSprite` 结合图集真实 RGBA Alpha 将 GregTech 管道口、管道色环与输入/输出标识（`iconsets/{overlay_pipe,overlay_pipe_in,overlay_pipe_out,overlay_pipe_color_*,*_sign}`，需同时存在 `A < 255` 透明像素与 `A > 1` 可见像素）归为 `OVERLAY`，由 `TerrainDecals` 保持原绘制顺序迁至 `Layer.DECAL` 并归一化 `-0.0f` 区块边界平面。
- **Required Differences** 仅扩展 `SOLID`/`CUTOUT`/`GRASS_BLOCK` 批次中匹配到同向、共面、等边界不透明底面的 GregTech 管道口/色环/仓室标识图块；严格保持既有草边、矿斑、加热线圈（`Layer.MACHINE` + `offsetCoilForeground`）、`_glow` 机器指示灯（`collectLamps` 矩形光源）、其他机器的 `CUTOUT` Alpha 语义，以及 Forge `WorldRendererMixin` 将 `gregtech:gt.blockmachines` 路由至 `Layer.MACHINE`（`TerrainFaceLayers.separate` + `visibleMachines` 深度）的行为不变，避免非发光前置叠层移入 `DECAL` 后遮盖仍在 `CUTOUT` 的 `_glow` 叠层。次级光线行为沿用 `dxvk-remix` `DECAL_STATIC` 规则：`OVERLAY_PIPE_IN` 中心 6×6 与 `ITEM_IN_SIGN` 箭头均为 `A=255` 且空间不相交，间接/反射光线稳定可见；半透明 1 px 边框（`A=128`）在主光线精确混合、在次级光线按蓄水池近似采样。
- **Tests** 离线 JVM 198 项全部通过（主模块 117，Renderer Core 81），在 `TerrainFaceLayersTest` 新增真实 RGBA 像素分布分类回归（含不透明深炭黑与纯黑 `0,0,0,255` 开口、半透明边框、有色标识、真正透明区域、全透明占位图、动画资源包及矿斑/线圈/`_glow`/通用机器语义保护）与三格式（`COMPACT`、`VANILLA_LIKE`、`FORGE`）输入总线/染色输入总线/输出总线/关闭 Pass 优化/`-0.0f` 边界/Forge `Layer.MACHINE` 隔离回归。RTX 5070 实机对照见 [输入/输出总线兼容记录](COMPATIBILITY.md#gregtech-输入输出总线前面板贴花)。

### GregTech 单方块机器面板与发光贴花

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`、公开 Runtime `39bf13bf8ffe4305142dd84351f23ade8f7d8c07`、发行 JNI/Runtime 配对 `v0.1.1` / `a00da12a`。宿主为 Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6` 与 GregTech `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。
- **Reference Files** NVIDIA `DirectQuadWriter#detectOverlays,isCoplanarOverlappingDecal`、`ColumnPublicationOrchestrator#blendExtForCategory` 及 Runtime `geometry_resolver.slangh` 中的 `decalEmissiveRadiance`。Angelica `AngelicaChunkBuildContext#copyRawBuffer` 和 `QuadMaterialSelector#demote` 可把不透明机壳分到单独的网格。GregTech `MTEBasicMachine#getTexture`、`MTEBasicMachineWithRecipe` 和实际 UV 电路组装机的图块提供机壳、面板和发光层证据。 [上游贴花识别](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/05f76125bc0b0d89ffc8075e6097640c5ebef5b6/renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/capture/DirectQuadWriter.java#L502)
- **Porting Strategy** B。沿用 `TerrainDecals#split` 跨批次匹配共面机壳及面板。只有 GregTech 标准单方块机器的面板路径和有实际透明区域的图块参与匹配。发光层在贴花队列保持原顺序，由原有图集发光纹理及 `TerrainFaceLayers#collectLamps` 提交。
- **Required Differences** 1.7.10 构建结果已经分批，`AtlasMaterials#classifyDecalSprite` 先恢复真实图块含义，再把命中正面、顶部、侧面或底面机壳的普通／发光面板转入已有原生贴花。两个输入总线的既有贴花规则继续使用。
- **Tests** 在旧版先复现机壳与面板独立批次没有分流，再用 Forge、Angelica Compact 和 Vanilla-like 顶点格式检查不透明机壳与原顺序面板。查看 [实机验收项](COMPATIBILITY.md#gregtech-单方块机器面板)。

### 染色玻璃体积吸收与光屏接触

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`、公开 `dxvk-remix` `cfb378d93f35559a31fcb076961565f4c20342d6`、当前发行 JNI/Runtime `v0.1.1` / `a00da12a`。宿主为 Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`、Forge 1.7.10 和实际安装的 Extra Utilities `1.2.12`。
- **Reference Files** NVIDIA `BlockTextureManager#buildAtlasTransMaterialInfo` 绑定透射图集。Runtime `RtTranslucentSurfaceMaterial#writeGPUData` 分别写入常量和纹理。`translucentSurfaceMaterialEvalVolumeTransmittance` 从常量计算体积吸收，`geometry_resolver.slangh` 与 `integrator_indirect.slangh` 都调用它。`visibility.slangh` 的无序直连光照查询只对薄壁材质逐面计入吸收。`ray.slangh#rayOffsetSurfaceOriginHelper` 将透射起点移动到命中面另一侧。 [体积吸收](https://github.com/NVIDIAGameWorks/dxvk-remix/blob/cfb378d93f35559a31fcb076961565f4c20342d6/src/dxvk/shaders/rtx/concept/surface_material/translucent_surface_material.slangh#L45)
- **Porting Strategy** B/C。继续使用 `MaterialInfoTranslucentEXT` 的原生体积和纹理。`StainedGlassVolumes` 从活跃图集读取各染色块及薄板正面的线性透射色，由 `TerrainMediaSnapshot` 找回顶点所属的染色元数据。`TerrainAtlas` 按染色和厚度复用体积材质。模组光屏接触处复用现有介质边界分离。
- **Required Differences** GTNH 1.7.10 的实体积路径需要颜色进入常量。图集中的 Alpha 用于取样权重，衰减距离和折射率仍由已有配置控制。用户关闭图集透射时继续使用配置中的常量。Extra Utilities `BlockGreenScreen#isOpaqueCube` 返回 false，`RenderBlockFullBright#renderWorldBlock` 使用 `Block#shouldSideBeRendered` 并提交整个方块面。相邻实心染色玻璃可在同一平面提交朝向相反的退出面。只内收染色玻璃的接触边界，给透射光线留下到光屏的距离。
- **Tests** 203 项 JVM 与 OpenGL 4.5 离屏合成通过。JVM 覆盖染色图集像素、原生材质常量、方块与玻璃板按元数据分批，以及跨区块光屏接触。原生 Runtime 在 RTX 3060 Laptop 上验证相邻及隔空光屏。 [实机记录](COMPATIBILITY.md#染色玻璃与白色光屏)

### 原版萤石矩形灯

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`、公开 Runtime `cfb378d93f35559a31fcb076961565f4c20342d6`、发行 JNI/Runtime `v0.1.1` / `a00da12a`。宿主为 Forge 1.7.10 和 Angelica 2.2.43 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。
- **Reference Files** NVIDIA `BlockLightInfoFactory#build` 的 `RECT` 分支使用两条切线、尺寸及朝向构造 `LightInfoRectEXT`。高版本 `BlockLightDefaults#create` 没有萤石的独立解析规则，默认资源包提供 `glowstone_s.png`。公开 Runtime `rtx_remix_api.cpp#toRtLight` 将矩形扩展交给 `RtRectLight::tryCreate`。 [官方矩形灯工厂](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/05f76125bc0b0d89ffc8075e6097640c5ebef5b6/renderer-core/src/com/nvidia/rtxremix/minecraft/light/BlockLightInfoFactory.java#L49)
- **Porting Strategy** B。`BlockLights#read,addGlowstoneFaces,describe` 共用现有矩形灯、图集取色和灯光驻留。方块方向作为光源槽位。同类接触面及被实心邻块挡住的面不提交。萤石矩形使用常规世界照明预算。
- **Required Differences** 旧版原版萤石没有每面灯位字段。由 1.7.10 的方块位置与相邻面可见性得到六个候选灯面。每面辐射强度按六个无遮挡矩形的总面积换算，使孤立萤石的标称总发光功率与旧球灯一致。
- **Tests** 204 项 JVM 通过，覆盖遮挡、面身份、朝向、旧功率标定和常规距离预算。RTX 3060 Laptop 的离屏原生探针成功创建和销毁六面的矩形灯。游戏内亮度与阴影对照见 [灯具记录](LIGHT_SOURCES.md#rtx-5070-对照)。

### AE2 共面镂空叠层与发光贴图

本节末尾的复审修订记录取代初版的几何处理范围与供电判定。

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6` / `d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8`、发行 JNI/Runtime 配对 `v0.1.1` / `a00da12a`（C API `0.16.1`）、公开 `dxvk-remix` `0f4d2788af8667965f3c417c3d79846e632cb53e`；宿主为 Angelica `2.2.43`（`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`）与 GTNH 2.9.0 随包 Applied Energistics 2 `rv3-beta-1095-GTNH`。
- **Reference Files** NVIDIA `DirectQuadWriter#detectOverlays,isCoplanarOverlappingDecal`、`ColumnPublicationOrchestrator#blendExtForCategory` 与 `BuiltinEmissionPolicy`（保留资源包 LabPBR `_s` 优先）；`dxvk-remix` `opaque_surface_material_interaction.slangh`（有效的发光贴图覆盖常量，两者都进入实例的纹理颜色运算和 `gammaToLinear`）；AE2 `PartCableSmart#renderStatic`、`PartDenseCable#renderStatic`、`AbstractPartDisplay#renderStatic`、`RenderSpatialPylon#renderInWorld`、`RenderBlockController#renderInWorld`、`RenderDrive`、`RenderBlockChest` 与 `appliedenergistics2:textures/blocks/**` 原始 PNG；本地 `TerrainFaceLayers#splitDecorativeFaces`、`AtlasMaterials#EmissionMask,isAe2Overlay,tintedEmissiveAt,hasAuthoredEmission`、`TerrainAtlas#DecorativeMaterial,createDecorativeMaterial`、`BlockLightColor#encodeSrgb`、`TerrainScene#CapturedTerrain`。
- **Porting Strategy** B/C。不启用实验性的 `captureAe2`（其未覆盖部件回退至 `HOST_CUTOUT`，在 Angelica 仅深度模式下会留空），而是在默认地形管线中按成因分两路治理：
  1. **同层共面镂空叠层**：`MESmart_<Color>.png` 中间通道槽有 50 像素 `alpha=0` 镂空，AE2 `PartCableSmart`、`PartDenseCable`、`AbstractPartDisplay`（终端/监视器/发光面板）及 `RenderSpatialPylon` 在 `Layer.CUTOUT` 发射 2～4 层完全共面的镂空四边形，在 RTX Remix BVH 共面平局中整块消失。`TerrainFaceLayers#splitDecorativeFaces` 先对 `Layer.CUTOUT` 执行 `removeIdenticalQuads` 与沿外法线 `+1/2048` 格的 `separate` 叠层分离，再分流装饰/发光面，保留 `a670002` 的 RTX 颜色归属与 Angelica 单次深度绘制。
  2. **跨层不透明底面叠层与两类发光贴图**：AE2 `BlockController*Lights/Conflict/Powered`、`PartMonitorSidesStatus*`、`BlockIOPort*`、`BlockInterfaceStatusLights`、`BlockSpatialIOPortSideStatusLights`、`BlockQRing*Light`、`BlockWirelessOn`、`BlockMEChestItems_*`、`BlockMESecurityOn_*` 与 `BlockCraftingMonitorFit_*` 在 Angelica 下底面被降级为 `SOLID`、灯层留在 `CUTOUT`，通过 `AtlasMaterials#isAe2Overlay` 接入既有原生 `Layer.DECAL` 贴花通路；带固有色或含黑底的 AE2 发光贴图（`MECableSmart01..04/11..14`、`BlockIOPortTopLights`、`BlockWirelessOn`、`BlockEnergyCell1..7`、`BlockSpatialPylon_*red/dim`、`BlockMolecularAssemblerLights`、`BlockController*Conflict`、`BlockQRing*Light`、`BlockIdentityAnnihilationPlaneOn`）接入 `AtlasMaterials` 内置自发光通道（保留资源包 LabPBR `_s` 优先，且黑底通道槽保持不发光）；纯白顶点染色灯层（`Part*_Bright/_Dark/_Colored`、状态灯、屏幕灯、成型面板等）通过 `AtlasMaterials#tintedEmissiveAt` 在 `TerrainFaceLayers` 按实际顶点色拆分并由 `TerrainAtlas` 以 `encodeSrgb` 编码 `emissiveColorConstant` 提交（暗黑/未通电顶点保持不发光，`Layer.DECAL` 保持 Alpha 混合）。
- **Required Differences** 1.7.10 AE2 使用单图集内混合预着色与纯白顶点染色两种贴图，而现有旧版提交路径已分别使用贴图和常量，对含黑色未亮槽的通道贴图用图集 `emissiveTexture` 精确遮罩亮像素，对 100% 白色前景的屏幕/状态灯按顶点色拆分 `DecorativeMaterial` 并写 `emissiveColorConstant`；同时保持 `-Drtxremix.gtnh.captureAe2` 默认关闭及既有 `TerrainFaceLayers.splitDecorativeFaces` 双参签名兼容。
- **Tests** 206 项离线 JVM 测试通过（主模块 125，Renderer Core 81），`TerrainFaceLayersTest` 新增共面镂空叠层分离、AE2 顶点染色发光拆分（含暗顶点不发光与 `DECAL` Alpha 混合）及预着色/通道掩码/资源包 `_s` 优先/不透明底面贴花回归；RTX 5070 OpenGL 4.5 离屏 `RenderOwnershipProbe` 全套通过；RTX 5070 实机（Angelica 2.2.43 Compact、1280×720 原生、`captureAe2=false`）同机位前后对照与 `F3+T` 资源重载确认智能/致密线缆中间通道与全系 AE2 终端/控制器/空间塔恢复实体并按染色发光，深度匹配率由 `78.52% / 88.41% / 96.78%` 提升至 `99.85% / 99.90% / 99.89%`（重载后 `99.92%`），`rayFarther` 缺面像素减少 `99.43%～99.69%`。

#### AE2 复审修订

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`，公开 Runtime `ff26e24a436d031f11a49098d090bd463f4b0fdc`，发行配对 `7d2ba9f18415a6b518b9824a3b8faa79da0d96ac` / `a00da12a` / C API `0.16.1`。GTNH AE2 `b61ed2ce5254b4608d365ebf62dfbd54ad13f760`，Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。
- **Reference Files** NVIDIA `DirectQuadWriter#detectOverlays` 限定同一批次内透明层与底面的关系，`BlockTextureManager#buildAtlasMaterials` 优先采用有发光数据的 LabPBR 贴图。AE2 `AbstractPartDisplay#renderStatic`、`AbstractPartReporting#getLightLevel`、`TileCableBus#getPart` 与 `RenderDrive#renderInWorld` 提供 1.7.10 的实际状态。 [上游叠层判定](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/05f76125bc0b0d89ffc8075e6097640c5ebef5b6/renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/capture/DirectQuadWriter.java#L502)
- **Porting Strategy** B/C。普通地形直接沿用捕获几何。共享的四边形偏移仅处理识别到的 AE2 共面叠层及驱动器灯面。区块发布时按灯面定位已加载的 AE2 部件，读取客户端亮灯状态。断电时，材质关闭该面的发光贴图和常量。Atlas 在 Angelica 下独立读取 AE2 `_s` 发光通道。
- **Required Differences** 旧网格没有现代渲染层语义，从已捕获的图集坐标和单格内几何恢复灯面与部件关系，在区块发布期间缓存查询。顶点染色经每通道 4 位量化，限制旧版常量材质键的变化。现有发光图集格式和配对 Runtime 中贴图与常量的定量标定另行验证。
- **Tests** 207 项 JVM 单测通过，新增同平面非 AE2 几何保持、断电时内置及资源包发光关闭、通电资源包优先的检查。RTX 5070 OpenGL 离屏 `RenderOwnershipProbe` 通过。
- **Game QA** RTX 5070、GTNH 2.9.0、Angelica 2.2.43 Compact、`captureAe2=false`。三个 1280×720 稳定机位与初版匹配率一致，分别为 99.85%、99.90%、99.89%。资源重载后的首张抓帧仍在预热，后续完整展台恢复至 99.89%。拆除和放回创意能源元件后，同机位红色终端区域的显示亮度均值为 122.4 → 96.3 → 122.0（满量程 255）。装盘的驱动器、第三方资源包和发光贴图与常量的定量对照尚待独立实机验证。

### 光屏、切割件与萤石表面发光

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`、发行配对 `v0.1.1` / Runtime `a00da12a` / C API `0.16.1`、公开 `dxvk-remix` `cfb378d93f35559a31fcb076961565f4c20342d6`、Angelica 2.2.43（`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`）、ForgeMultipart 1.7.18（`b42613eca8fe16a30e4a4d27bfcf23decf40be59`）与实际安装的 Extra Utilities 1.2.12。
- **Reference Files** NVIDIA `BlockLightInfoFactory#build`、`TerrainLightReconciler#create,update`、`BlockTextureManager#buildAtlasMaterials` 和 `BuiltinEmissionPolicy`，以及 1.21.1 内置 `assets/minecraft/textures/block/glowstone_s.png`。公开 Runtime 的 `rtx_remix_api.cpp#toRtLight` 将尺寸、朝向和辐射值传给 `RtRectLight::tryCreate`。ForgeMultipart `TileMultipart#jPartList`、`Microblock#getIMaterial`、`BlockMicroMaterial#getLightValue,renderMicroFace`、`MicroblockRender#renderCuboid` 给出旧版宿主的切割件材质和四边形来源。 [原生矩形灯](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/05f76125bc0b0d89ffc8075e6097640c5ebef5b6/renderer-core/src/com/nvidia/rtxremix/minecraft/light/BlockLightInfoFactory.java#L49) · [切割件绘制](https://github.com/GTNewHorizons/ForgeMultipart/blob/b42613eca8fe16a30e4a4d27bfcf23decf40be59/src/main/scala/codechicken/microblock/MicroblockRender.scala#L62)
- **Porting Strategy** B/C。整块光屏和染色红石灯与萤石共用 `BlockLights#addBlockFaces,rectangle,describe`、世界灯预算和区块驻留生命周期。`MicroblockLights` 读取实际切割材质，`TerrainFaceLayers#splitDecorativeFaces` 用已捕获的矩形、局部形状和图集 UV 确定面归属，提交按实际长宽缩放的原生矩形灯。光屏取回自身染色后复用原有面发光材质。萤石在现有图集通道按纹理发光，优先采用资源包已有的 LabPBR 发光。
- **Required Differences** Extra Utilities `FullBrightMicroMaterial#getLightValue,getColour` 用切割件元数据覆盖 ForgeMultipart 的通用材质逻辑。兼容层读取实际材质的发光值以及 `BlockGreenScreen#getRenderColor`，只为已捕获且可确认归属的矩形加灯。现有通用多部件点灯跳过已接入的部件。无新增宿主绘制或 GPU 查询。若以后能从宿主网格直接取得材质元数据，可移除反射与图集归属匹配。
- **表面亮度校正** 同一上游版本的 `BlockTextureManager#buildAtlasMaterials` 以 UNORM 图集传递发光颜色，`LabPBRConverter#blitEmissive` 读入 `glowstone_s.png` 的 Alpha 120。公开 Runtime `opaque_surface_material_interaction.slangh` 还会对取样或常量发光颜色调用 `gammaToLinear`。旧版 `TerrainAtlas#createMaterial` 据此用 sRGB 提交光屏的材质颜色，解析矩形灯继续用线性颜色。萤石按 1.7.10 贴图的亮度从石底 Alpha 36 过渡到亮斑 Alpha 120，保留纹理明暗。在写入旧版共享 sRGB 图集时抵消其额外的硬件解码。这个转换只用于萤石的默认发光，在共享发光图集统一迁为上游 UNORM 格式后可移除。
- **Tests** 发布构建、206 项 JVM 与 RTX 5070 离屏合成通过。JVM 回归覆盖三种捕获格式的半高矩形尺寸、实际放置位置、染色、相邻实心遮挡、重复四边形与其他图块隔离，以及萤石的贴图发光和资源包优先级。Angelica Compact 实机验证整块灰光屏、原版萤石、绿色半高光屏和黑色半高光屏。 [灯具记录](LIGHT_SOURCES.md#rtx-5070-对照)

### 未来玻璃与匠魂染色玻璃

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`、公开 `dxvk-remix` `cfb378d93f35559a31fcb076961565f4c20342d6`、配对 `v0.1.1` / Runtime `a00da12a` / C API `0.16.1`。核对 GTNH 2.9.0 的 GalaxySpace `1.1.144-GTNH` 安装 JAR、匠魂 `1.14.123-GTNH`（`73e2f7b15d54a5cf2bd6390ca0e490ce5f6380f7`）与 Angelica 2.2.43。
- **Reference Files** NVIDIA `BlockTextureManager#buildAtlasTransMaterialInfo,createAtlasGlassMaterial` 绑定原图集、法线、透射色和漫反射表层。Runtime `translucent_surface_material_interaction.slangh` 使用原贴图 RGB 和 Alpha 作为漫反射表层的颜色和覆盖率。GalaxySpace `GSBlocks`、`BlockStainedFutureGlass#getIcon` 与匠魂 `TinkerSmeltery`、`GlassBlockConnectedMeta#getIcon`、`GlassBlockConnected#getConnectedBlockTexture,shouldSideBeRendered` 确定方块身份、Pass 1 与连接图块。 [NVIDIA 材质入口](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/05f76125bc0b0d89ffc8075e6097640c5ebef5b6/renderer-core/src/com/nvidia/rtxremix/minecraft/texture/BlockTextureManager.java#L591) · [匠魂连接玻璃源码](https://github.com/GTNewHorizons/TinkersConstruct/blob/73e2f7b15d54a5cf2bd6390ca0e490ce5f6380f7/src/main/java/tconstruct/smeltery/blocks/GlassBlockConnectedMeta.java)
- **Porting Strategy** B/C。沿用现有玻璃合成、按染色分批和介质边界路径。图集 RGB 和 Alpha 继续负责可见纹路与接缝，体积由同一染色变体的半透明像素估色，以较浅吸收保留玻璃后方轮廓。匠魂每个元数据的 16 张连接图块纳入现有 UV 校验。同族相邻方块沿用宿主剔除后的闭合边界。
- **Required Differences** 配对 Runtime 不提供独立的透明粗糙度参数。原生漫反射表层和法线采样用于近似表现雾面。`GlassFinish#writeNormal` 在缺少资源包法线时按原贴图覆盖率生成表面起伏，保留原贴图颜色和透明度。未来玻璃淡蓝中心 Alpha 140、深纹 Alpha 251，匠魂淡灰中心 Alpha 130、边框 Alpha 204。

### 匠魂染色连接板与 Chisel 同色玻璃表面

- **Upstream Reference** 沿用上节 NVIDIA Minecraft、公开 Runtime 和发行配对。Chisel `2.17.34-GTNH` 为 `d08e48b73ba53d50817cccd9e655be659373be24`，匠魂 `1.14.123-GTNH` 为 `73e2f7b15d54a5cf2bd6390ca0e490ce5f6380f7`。
- **Reference Files** Chisel `Features#GLASS_STAINED.addBlocks` 注册每种染色下的气泡、普通边框、花边、无边框和 Forestry 样式，`BlockCarvableGlass#shouldSideBeRendered` 按方块及元数据剔除相邻面，`CTMRenderer#renderWorldBlock` 提交原始方块几何。匠魂 `TinkerSmeltery`、`GlassPaneConnectedMeta#getPaneConnectedTexture,getTopIcon,getBottomIcon` 与 `PaneConnectedRender#renderWorldBlock,renderTopOrBottom` 定义薄板的纹样、分段端盖与连接关系。 [Chisel 样式注册](https://github.com/GTNewHorizons/Chisel/blob/d08e48b73ba53d50817cccd9e655be659373be24/src/main/java/team/chisel/Features.java) · [匠魂玻璃板绘制](https://github.com/GTNewHorizons/TinkersConstruct/blob/73e2f7b15d54a5cf2bd6390ca0e490ce5f6380f7/src/main/java/tconstruct/smeltery/model/PaneConnectedRender.java)
- **Porting Strategy** B/C。继承上游 `createAtlasGlassMaterial` 的原图集漫反射表层和原生透射。Chisel 的同色变体共用染色及折射率，分别以吸收距离和法线表现透光、起伏和原纹样，区块内继续按介质分批。匠魂方块和板共用染色，玻璃板沿用宿主实际几何及厚度。资源包法线优先。
- **Required Differences** Forge 的两个自定义 Pass 1 渲染器限定注册 ID、类型与 UV 范围后复用现有捕获。Angelica 从已捕获的区块读取同一组连接图块和端盖。匠魂板的端盖由模组按段剔除，沿用原网格。所有表面保留原始 RGB、Alpha 和 UV。
- **Tests** 本轮仅构建发布 JAR。跳过单测、离屏探针及游戏实测。
- **Tests** JVM 覆盖两族 32 种变体的材质和贴图绑定、按染色体积分批、半透明色样与法线。实机验收见兼容性记录。

### AE2 控制器互补叠层与驱动器三层局部匹配

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`，发行配对 `v0.1.1` / Runtime `a00da12a` / C API `0.16.1`。GTNH AE2 `b61ed2ce5254b4608d365ebf62dfbd54ad13f760`（`rv3-beta-1095-GTNH`），Angelica `2.2.43`（`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`）。
- **Reference Files** NVIDIA `DirectQuadWriter#detectOverlays,isCoplanarOverlappingDecal`（同向、共面、2D 投影范围重叠判定）；AE2 `RenderBlockController#renderInWorld`、`ControllerLightTexture`、`RenderDrive#renderInWorld`；本地 `AtlasMaterials#isMachineIndicator,isAe2Overlay,ae2Face`、`Ae2FaceLighting#state`、`TerrainFaceLayers#splitDecorativeFaces,overlapsAny`。
- **Porting Strategy** B/C。保留 `captureAe2=false` 默认路径与已有玻璃/灯光改动：
  1. **控制器**：将 `BlockController*Powered`（含单块、直列、创意及染色 `controller/*Powered*`）从 `isAe2Overlay` 移出，标为 `CONTROLLER_BASE`；将静态及 `ControllerLightTexture` 运行时注册的 `BlockController*Lights_<ordinal>_<AEColor>` 与 `Conflict` 标为 `CONTROLLER_OVERLAY` 并纳入 `isMachineIndicator`（同步驱动颜色与发光动画图集，保留资源包 LabPBR `_s` 优先）。在 `TerrainFaceLayers#splitDecorativeFaces` 跨 `SOLID`/`CUTOUT` 预扫描后，对同方块、同向、共面、投影重叠的 `CONTROLLER_OVERLAY` 沿外法线偏移 `+1/2048` 格，彻底消除互补镂空面的 BVH 共面丢层与透视孔洞。
  2. **驱动器**：将 `DirectQuadWriter#isCoplanarOverlappingDecal` 的局部投影重叠判定移植并限定在 AE2 `TileDrive` 所有者：在 `TerrainFaceLayers#splitDecorativeFaces` 跨层匹配 `DRIVE_CHASSIS`（`BlockDriveFront`）、`DRIVE_SLOT`（`MEStorageCellTextures`）与 `DRIVE`（`White` 状态灯），保持 `机箱 (0) < 槽位 (+1/2048) < LED (+2/2048)` 顺序，兼顾空槽、有盘、断电/复电及多朝向，不改变普通草叶、矿石、GT 面板与玻璃的判定。
- **Required Differences** 1.7.10 区块上传按 `SOLID`/`CUTOUT` 拆批，需在 `TerrainFaceLayers#splitDecorativeFaces` 跨批预扫同一区块的控制器底图与驱动器机箱/槽位，并通过 `Ae2FaceLighting#state` 将 `DRIVE_CHASSIS`/`DRIVE_SLOT`/`DRIVE` 限定到真实 `TileDrive`（非 `TileDrive` 返回 `UNRELATED`）。
- **Tests** 离线 `test :renderer-core:test reobfJar --offline --no-daemon` 全量通过（`TerrainFaceLayersTest` 新增控制器动画/染色分类与跨层偏移、驱动器三层局部重叠分离及非驱动器 `White` 隔离用例）。RTX 5070 实机（GTNH 2.9.0 / Angelica 2.2.43 Compact / Native 1280×720 / `captureAe2=false`）前后对照确认：控制器通电/列/自定义 `WAVE` 蓝色动画/断复电的 `rayFarther` 由 4,289（`raySky=1,621`）降至 13（`raySky=0`），深度匹配率 100.00%；驱动器 South/West 朝向与 `F3+T` 重载后 `rayFarther` 由 52,238（`raySky=17,701`）降至 2（`raySky=0`），深度匹配率 100.00%。

### 服务器远距区块稳定与天空剪影边缘去白边

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`、发行配对 `v0.1.1` / Runtime `a00da12a` / C API `0.16.1`。宿主为 Angelica `2.2.43`（`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`）。
- **Reference Files** NVIDIA [`ColumnPublicationOrchestrator#submitDirtyBuilds,removeColumn`](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/05f76125bc0b0d89ffc8075e6097640c5ebef5b6/renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/ColumnPublicationOrchestrator.java)、[`MinecraftOpenGlGraphicsIntegration#compositeOutput`](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/05f76125bc0b0d89ffc8075e6097640c5ebef5b6/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/gl/MinecraftOpenGlGraphicsIntegration.java) 与 `TextureOverlay#render`。本地 `ChunkManager#coversOpaque`、`RemixSession#compositeOpaque`、`CeleritasTerrainCoverage#covers`、`TerrainComposite#sectionOwnsColor,skyEdgeBleed,recoverEdge`。
- **Porting Strategy** C。沿用按世代发布和整幅 RTX 输出的设计，局部颜色归属由旧版宿主桥接处理。
  1. **远距区块**。全景和局部覆盖都核对当帧宿主与 RTX 已发布的同一构建世代。局部区块表记录已就绪和待更新两种状态。深度重建在边界附近检查双向量化区间，可能属于待更新区块的前景保留原缓冲，跨到已就绪区块需要匹配的 RTX 表面深度。局部接管遇到覆盖不足直接保留背景。
  2. **天空剪影**。外侧抑制需同时看到开阔天空射线和邻近匹配的宿主表面。剪影内侧在低分辨率 RTX 射线打到天空时复用本地 `recoverEdge`，接受深度和宿主地形检查点都匹配的邻近样本。没有可信表面时保留背景。邻域采样只在候选边缘运行。
- **Required Differences** 发行配对提供重建颜色与可降分辨率的光追深度。1.7.10 的 Angelica 保留地形深度、宿主星空和特效，RTX 区块与宿主网格异步发布，因此需要相同世代与量化边界检查。完成世界、天空和后期叠层的上游式整帧接管后可移除此桥接。
- **Tests** Java 25 离线 `test :renderer-core:test reobfJar --offline --no-daemon` 和 RTX 5070 OpenGL 4.5 离屏通过。覆盖低分辨率剪影内外侧、树冠内部补色、160 格垂直边界、`Y=64` 掠射地面和待更新前景隔离。另保留物理水、清玻璃及染色玻璃的离屏回归。
- **Runtime verification** GTNH 2.9.0、Angelica 2.2.43 Compact、`captureAe2=false`、DLSS Performance（原始深度 640×360，输出 1280×720）和 `skyFillPercent=300`。隔离存档完成河岸、夜间剪影及 317 tick 的墙面与地面反复更新。18 张抽样图的未修改远墙区域平均 RGB 在 128.288–128.802 / 255，抽样未见整片闪烁。树冠仍可见少量蓝色细边。合成前的 RTX 重建颜色也有该现象，匹配深度的像素可保留边缘染色。真实多人服务器待同场景复测。

### 雨雪折射、遮挡与天气观感

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`，发行配对 `v0.1.1`、Runtime `a00da12a`、C API `0.16.1`。Angelica `2.2.43` 对照 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。
- **Reference Files** NVIDIA `WorldRendererMixin#rtxremix$beginWeatherCapture,rtxremix$captureWeatherDraw`、`RemixRenderer#renderAdditionalHostPasses`、`RemixWeatherRenderer#render,renderDeferredDraws`、`rain_refraction.fsh`、`RainRefractionShaderTest`。天气参数来自 `packaging/rtx-remix/mods/minecraft-logic/confs/weather/{rain,thunder}.conf`。Angelica `WeatherRenderer#drawRange` 与 `InstancedGlslHelpers#weatherPrologue` 给出实例缓冲和顶点逻辑。
- **Porting Strategy** B/C。复用 NVIDIA 雨滴屏幕空间折射、反射及未写入帧检查，将宿主的雨雪批次在同帧地形合成之后绘制。复用 Angelica 实例位置、VAO 和顶点展开代码，Forge 的旧版四边形从 Tessellator 取值。雪沿用雪贴图与光照贴图混合。按雨与雷暴强度依次叠加上游雾和曝光配置，晴天恢复基准。
- **Required Differences** 1.7.10 的雨雪调用出现在主地形合成前，且 Angelica 会接管天气并使用实例绘制。桥接同时测试宿主与 RTX 深度。双方都看见天空时使用已有宿主颜色检查点，保留玩家真正看到的天空；其它折射样本使用 RTX 颜色。复用已有的世界深度副本。维度自定义天气和 Iris 的绘制留给宿主。
- **Tests** Java 25 离线 `test :renderer-core:test reobfJar --offline --no-daemon`。RTX 5070 OpenGL 4.5 探针验证天空取色、雨雪遮挡、未写入帧及已有地形/玻璃覆盖回归。GTNH 2.9.0、Angelica 2.2.43 Compact 隔离副本实测晴天、雨、雷暴及 RTX 关闭。DLSS Performance 光追深度为 1280×696，输出 2560×1392。Forge-only 和降雪场景待实机验证。

### Angelica 视距与 RTX 地形实例退场

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`，发行配对 `v0.1.1` / Runtime `a00da12a` / C API `0.16.1`。宿主为 Angelica `2.2.43`（`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`）和内置 Celeritas `2.5.14-GTNH`（`6b4f28a7b71a2048cd59c609b32b0131470d9329`）。
- **Reference Files** NVIDIA [`ChunkManager#onChunkUnloaded,removeColumnDeferred`](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/05f76125bc0b0d89ffc8075e6097640c5ebef5b6/renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/ChunkManager.java) 与 `ColumnPublicationOrchestrator#removeColumn`。Angelica `CeleritasWorldRenderer#drawChunkLayer`、Celeritas [`RenderSectionManager#createTerrainRenderList`](https://github.com/GTNewHorizons/Celeritas/blob/6b4f28a7b71a2048cd59c609b32b0131470d9329/common/src/main/java/org/embeddedt/embeddium/impl/render/chunk/RenderSectionManager.java) 和 [`OcclusionCuller#isWithinRenderDistance`](https://github.com/GTNewHorizons/Celeritas/blob/6b4f28a7b71a2048cd59c609b32b0131470d9329/common/src/main/java/org/embeddedt/embeddium/impl/render/chunk/occlusion/OcclusionCuller.java)。
- **Porting Strategy** B/C。复用 Celeritas 在构造地形可见列表时传入的搜索距离、遮挡相机和区块距离判断。保留宿主当前列表和距离以内视锥外的居民网格。超出范围且宿主当前列表已剔除的区块，通过现有 `RemixMeshStore.Mesh#hide` 撤下全部地形实例及对应合成深度输入。重新入围时复用缓存，真正卸载时沿用既有退休流程。
- **Required Differences** Angelica 可先隐藏区块，再释放同一区块的构建结果。保留网格资源期间，RTX 主场景也需要撤下该实例。桥接仅处理 Angelica 的搜索距离，独立灯源预算沿用现有策略。全场景和局部地形共用同一提交入口。
- **Tests** Java 25 离线 `test :renderer-core:test reobfJar --offline --no-daemon`。JVM 验证区块退场即撤下不透明、贴花、草叶、水、玻璃及清玻璃实例，连续越界帧不会重复撤下，重新入围复用网格，真正卸载才释放深度资源。多人服务器实机由用户复测。

后续修正（基于 `1e2cb59`）：视距 10 的多人复测仍能看到约一个区块宽的楼体残留。Celeritas 的距离函数测试区块包围盒的最近点，只是可见性条件之一。视锥内由 Celeritas 当帧发布的 [`RenderListManager#isSectionVisible`](https://github.com/GTNewHorizons/Celeritas/blob/6b4f28a7b71a2048cd59c609b32b0131470d9329/common/src/main/java/org/embeddedt/embeddium/impl/render/chunk/lists/RenderListManager.java) 决定是否提交。视锥外继续使用同一搜索距离保留反射与阴影。范围与视锥均取 Angelica 在 `CeleritasWorldRenderer#drawChunkLayer` 所用的相机；阴影通道使用自身可见性，且不设置地形显示条件。沿用全部原生地形实例的撤下与复用逻辑，删除这一桥接的条件是 RTX 直接接管区块可见性。实机待验收视距边界、跨区块高楼、透过玻璃及背后反射。

### 体积云后大气照明穹顶程序重绑

- **Reference Files** 本地 `SkyAtmosphere#generate,composeClouds`、`SkyCloudDome#render`。
- **Porting Strategy** B。`SkyCloudDome#render` 在云合成期间切换 GL compute program 且按约定由 `SkyAtmosphere` 负责恢复。修复 `SkyAtmosphere#generate` 在 Pass 3（`LightingDomeImage`）前显式重绑 `computeProgram`、`GL_TEXTURE0` / `lightingTexture` / sampler 0 及 image unit 4，并缓存 `DomeGain` uniform 位置，解决开启体积云与云影后照明穹顶冻结在进图初期白天天空的问题。
- **Tests** Java 25 离线 `test :renderer-core:test reobfJar --offline --no-daemon` 通过；RTX 5070 OpenGL 4.5 离屏探针验证体积云 + `cloudsLightScene=true` 下白天→黑夜照明穹顶亮度由 `2.0358` 降至 `0.0546`（`37.30×`，`glErr=0`）。

### Ztones 光面染色玻璃与 Angelica 清玻璃所有权

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`，发行配对 `v0.1.1` / Runtime `a00da12a` / C API `0.16.1`。宿主为 Angelica `2.2.43`（`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`）及 GTNH 实装 Ztones `1.7.10-2.2.2`（JAR SHA-256 `6420FDA33493EAADF8A695333FBE5F016935C91D68713C918941A1F7856A0E27`）。
- **Reference Files** NVIDIA [`BlockTextureManager#createAtlasGlassMaterial`](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/05f76125bc0b0d89ffc8075e6097640c5ebef5b6/renderer-core/src/com/nvidia/rtxremix/minecraft/texture/BlockTextureManager.java#L620)、`WorldRendererMixin#rtxremix$skipVanillaTerrainLayer`。Ztones `BlockGlaxx#getRenderBlockPass,getIcon,shouldSideBeRendered`，`sets/glaxx/glaxx_ (0..15).png`，及 1.7.10 `BlockBreakable#shouldSideBeRendered`。
- **Porting Strategy** B。Glaxx 按 Pass 1 方块采集。沿用图集漫反射表层与实体积透射，逐元数据采样原图集 RGB，默认光滑法线，资源包提供的法线仍可生效。Ztones 跨颜色剔除接触面，因此各色分别取材质，接触边界按同一玻璃介质处理。
- **Required Differences** C。上游直接提交完整 RTX 地形，自行持有清玻璃颜色。Angelica 当前保留宿主深度来合成 Pass 0 清玻璃。全景覆盖失败时复用局部区块表核对当前宿主与 RTX 网格世代。已就绪区块保留原生清玻璃，待更新的玻璃不提交旧体积或旧镂空。清玻璃深度遮罩与宿主快照继续保护更近的表面、晚期光栅叠层和未写入帧。上游式完整地形和透明层接管后可移除局部桥接。
- **Tests** Java 25 离线 JVM 单测与发布构建通过。覆盖 Glaxx 全 16 色绑定、清玻璃待更新时撤下实例与同一网格恢复。RTX 5070 OpenGL 离屏探针在旧包复现局部所有权下透射丢色，新包通过该项，并验证更近光追命中、晚期叠层和预热零深度。GTNH 场景的实际观感和服务器移动复测待验证。

### AE2 智能线缆低亮度发光与 BartWorks 硼硅玻璃

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`，发行配对 `v0.1.1` / Runtime `a00da12a` / C API `0.16.1`。公开 Runtime `bdd005db9c476c55808e76468d03baf8cf16f279`。宿主为 AE2 `rv3-beta-1095-GTNH`（`b61ed2ce5254b4608d365ebf62dfbd54ad13f760`）、Angelica `2.2.43`（`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`），BartWorks 随 GregTech `5.09.54.265`（`bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`）。
- **Reference Files** AE2 [`PartCableSmart#renderStatic`](https://github.com/GTNewHorizons/Applied-Energistics-2-Unofficial/blob/b61ed2ce5254b4608d365ebf62dfbd54ad13f760/src/main/java/appeng/parts/networking/PartCableSmart.java)、`PartCable#renderSmartConnection,getChannelTex` 和 `PartDenseCable` 按实际通道占用绘制两层 `MECableSmart0x/1x`。NVIDIA `DirectQuadWriter#detectOverlays`、`BlockTextureManager#buildAtlasMaterials,createAtlasGlassMaterial`，公开 Runtime `opaque_surface_material_interaction.slangh` 的发光贴图取样与 `gammaToLinear`。BartWorks `ItemRegistry#bw_glasses` 注册两组有效玻璃，`BWBlocksGlass` / `BWBlocksGlass2` 跨档剔除共享面。实装 JAR 的两组 `mcpatcher/ctm` 连接贴图确认窗格同时包含半透明和全透明形态。
- **Porting Strategy** B/C。复用图集发光和现有四边形层偏移。智能与致密线缆按 AE2 的两张通道贴图顺序偏移 `1/2048` 与 `2/2048` 方块，覆盖 Celeritas 的实心与镂空批次。默认仅照亮不透明亮槽，LabPBR 发光优先。旧共享图集保留 sRGB 解码，内置通道灯按与萤石相同的转换提交，强度取 `18/254`。待统一采用上游 UNORM 发光图集后移除此转换。
- **Required Differences** BartWorks `BW_TieredGlass@0..10` 与 `BW_ExtraGlass@0..5` 统一使用 `IOR=1.42`，保留原图集、CTM 边框及档位发光。半透明主体保留图集颜色，清窗使用常量透射。复用现有玻璃深度遮罩，允许宿主在透明窗格只写深度时接管颜色，同时仍要求当前帧深度与玻璃遮罩一致，继续检查前景和后绘制。完整 RTX 透明层接管后可移除此宿主快照规则。
- **Tests** Java 25 离线构建及 JVM 单测通过，覆盖两组通道层的实心和镂空偏移、断电贴图及 17 个现用玻璃变体。RTX 5070 离屏探针在旧包复现玻璃写深度、颜色不变时透射丢失，新包通过，并通过已有清玻璃、水与遮挡回归。游戏内亮度和连续玻璃墙观感待复测。

AE2 默认通道亮度由 `18/254` 调至 `24/254`。HV 硼玻璃沿用原图 Alpha、资源包法线和现有的 `1.42` 折射率。

Angelica `WorldSlice#getBlockMetadata` 保留完整整数，GregTech `BlockFrameBox` 使用低 12 位存储材料，并以第 13 位表示 TileEntity。GTNH 的透明面来源校验保存同样的完整值，并继续比对构建版本、方块身份和精确元数据。这样相邻的扩展元数据方块可继续参与比对，原值变更时仍触发回退。Compact 和 Vanilla-like 回归用例覆盖跨区段相邻框架的元数据保持及变更。

后续修正针对透明窗心 Pass 1 玻璃叠层（如 `BW_ExtraGlass@1..5` `宇宙素强化硼玻璃方块（透明）` 透过观测后方 `TConstruct:GlassBlock.StainedClear` 等 Pass 1 玻璃/水面）：Angelica `MODERN_VANILLA` mipmap 模式在 `TRANSLUCENT_PASS` 启用 `alphaCutoff = 0.1`，会丢弃 `alpha = 0` 的前层窗心，使宿主只写入后方玻璃深度（`surfaceDepth < after < before`）。在 `TerrainComposite#visiblePhysicalSurface` 中，已由 `translucentFallbackDepth < before` 排除未采集/未就绪半透明回退的前提下，允许 `glass` 分支接受 `afterDistance >= distance - tolerance` 且 `after < before` 的后方已覆盖半透明深度，同时继续拒绝更近的宿主深度、回退半透明、后绘制叠层及非匹配水面深度。RTX 5070 离屏探针在旧包复现该退回，新包通过常规与 depth-only 双模式及对抗用例。

### 实体与箱子 RTX 着色（兼容 Angelica 2.2.43 合批）

- **Upstream Reference** NVIDIA Minecraft `c19ad3c` / `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`，宿主为 Angelica `2.2.43`（`enableEntityBatching`、`enableCubeInstancing`、`enableEntityTextureAtlas`、`enableTESRChestCache`）。
- **Reference Files** NVIDIA `RemixEntityPass`、`RemixBlockEntityPass`、`RemixEntitySubmitter#createMaterial,populateTextureSet`（默认 `roughnessConstant = 0.7f`、albedo `RGBA8_UNORM` + `TexturePurpose.COLOR`）；本地 `WorldEntityCapture`、`ChestScene`、`RemixEntitySubmitter`、`GeometryDepthMask`、`TerrainComposite`、`AngelicaTemplateCapture`。
- **Porting Strategy** B/C。对齐上游默认实体粗糙度（`0.70f`）及 Angelica 下 `RGBA8_UNORM` 颜色贴图格式，修正 `AngelicaTemplateCapture` 无显式材质色时回退颜色的 ABGR 通道序，并在 `primaryScene` 下默认启用 Angelica 箱子捕获（覆盖原版箱、双箱、末影箱与 IronChests，水晶箱保留宿主）。
- **Required Differences** 上游直接取消全部原版实体与方块实体光栅绘制；GTNH 含大量模组自定义实体/TESR 且 Angelica 启用合批与实例化着色器，因此保留宿主合批绘制，改为由 `RemixEntitySubmitter` 与 `ChestScene` 为已提交到 RTX 的不透明/镂空世界部件维护静态位置 VBO（随网格退役及资源重载释放），合成前经 `GeometryDepthMask#renderShapes` 写入 `shapeDepth`。Angelica `2.2.43` 在 `@LateMixin` 执行前即提前加载 `ModelPartBatcher` 与 `TesrBatchRenderer`，因此 `AngelicaModelPartMixin` 与 `AngelicaTesrBatchMixin`（均带 `@Pseudo` 与 `require = 0`）移入早期配置 `mixins.rtxremixgtnh.json`（与 `IrisShaderLoadMixin` 同级），避免 `target ... was loaded too early` 导致生物/玩家/缓存 TESR 全部漏采。`TerrainComposite` 在 `requireTerrainCoverage` 模式下，通过 `preserveLaterRaster` 检查后对精确匹配 `shapeDepth` 且命中 `remixDepth` 的像素输出 RTX 颜色与大气透视，未捕获模组实体/TESR、镂空透明洞、名牌、粒子、手持物及未命中帧全部安全回退宿主。
- **Tests** Java 25 离线 `test :renderer-core:test reobfJar --offline --no-daemon`（含 `RemixEntitySubmitterTest#tracksAndReleasesEntityDepthGeometryForOpaqueWorldPartsOnly`），RTX 5070 OpenGL 4.5 离屏探针 `RenderOwnershipProbe#verifyEntityOwnershipShading`（覆盖实体/箱子着色、未捕获模组实体回退、镂空孔洞透出地形与后方未捕获实体、后期叠层、未就绪帧、玻璃后与水面前遮挡）。游戏内各类生物、箱子及资源重载待实机验收。

### GregTech 全系仓室与多方块叠层静态贴花及跨批机壳合并

- **Upstream Reference** NVIDIA Minecraft `05f76125bc0b0d89ffc8075e6097640c5ebef5b6`（`DirectQuadWriter#detectOverlays`、`ColumnPublicationOrchestrator#blendExtForCategory`），宿主为 Angelica `2.2.43`（`QuadMaterialSelector#select,demote`）与 GregTech `5.09.54.265`（`MTEHatch`、`MTEHatchWirelessMulti`、`MTEHatchMaintenance`、`MTEHatchMuffler`、`SBRWorldContext`）。
- **Porting Strategy** B/C。原 `AtlasMaterials#isGregTechPanelOverlay` 仅白名单覆盖少量 `OVERLAY_PIPE*`/`OVERLAY_ME_INPUT_HATCH*`/`*_SIGN` 与 `basicmachines/*`，导致无线能源仓（`OVERLAY_ENERGY_ON_WIRELESS*`）、自动维护仓（`OVERLAY_AUTOMAINTENANCE*` + `_GLOW`）、消声仓（`OVERLAY_MUFFLER`）及数百种 GT5u/GT++/TecTech/GGFab 多方块仓室与控制器叠层未被分流至 `Layer.DECAL`；Angelica 将不透明机壳降级到 `SOLID` 而将叠层留在 `CUTOUT`，二者经 `CeleritasTranslucentCapture#captureOpaque` 成为两个独立的 `Layer.MACHINE` 表面且各自 `TerrainFaceLayers#separate` 偏移为 `0`，在 `Tlas::Opaque` 中共面冲突并导致机壳底面丢失、透过叠层透明区直接看到方块内部。现将 GT5u 整合包全系域名（`gregtech`/`miscutils`/`ggfab`/`tectech`/`bartworks`/`goodgenerator`/`gtnhlanth`/`gtnhintergalactic`/`kekztech`/`kubatech`）下 `iconsets/`、`basicmachines/`、`tileentities/` 中带透明镂空且非加热线圈的叠层（含动画首帧全透明的 `_glow` 指示灯）统一识别为 `DecalKind.OVERLAY`，同时保留不透明机壳（含 `minAlpha=250` 的 PTFE 防化机壳）为 `DecalKind.OPAQUE_BASE`，按原绘制顺序走原生 `Layer.DECAL`（`DECAL_STATIC`）；并补充双保险：在 `RenderRegionManagerMixin` 中确保 `SOLID` 早于 `CUTOUT` 入队，且在 `TerrainScene#mergeMachineSurfaces` 中合并残留的同格式 `Layer.MACHINE` 表面，使未匹配贴花的异常跨批叠层也能经 `TerrainFaceLayers#separate` 沿外法线分离而不与底面共面冲突。
- **Tests** Java 25 离线 `test :renderer-core:test reobfJar --offline --no-daemon`，`TerrainFaceLayersTest` 新增无线能源仓、自动维护仓（含 `_glow`）、消声仓、多方块面板、GT++/GGFab 叠层、动画空首帧 `_glow`、PTFE `a=250` 机壳及跨批 `Layer.MACHINE` 合并分离回归，并复跑 RTX 5070 OpenGL 4.5 `RenderOwnershipProbe`。

### 长廊光源预算补满、微方块全系面自发光与 Chisel 染色玻璃板凹凸着色

- **Reference Files** 本地 `BlockLights#chooseLights`、`MicroblockLights#read,fixtureFor`、`TerrainFaceLayers#splitDecorativeFaces`、`ChiselGlass`、`GlassFinish#sprite,writeTexturedNormal`、`AtlasMaterials`、`TerrainOptics`、`TranslucentMaterialRegistry`、`TerrainMediaSnapshot`、`TerrainAtlas`、`TerrainScene`。
- **Porting Strategy** B/C：
  1. **长廊/远景光源**：`BlockLights` 原 `LOCAL_LIGHTS=64`、`LIGHTS_PER_CELL=4`（32³ 格）、`MAX_LIGHTS=256` 会在空间配额后放弃剩余未使用名额，且 `LAMP_FACE` 被绑在 `INDICATOR_RANGE=20` / `MAX_LAMP_FACES=64`，导致密集长廊走近才亮。现将默认预算提升至 `MAX_LIGHTS=768`（支持 `-Drtxremix.gtnh.maxBlockLights`）、`LOCAL_RADIUS=48`、`LOCAL_LIGHTS=192`、`LIGHTS_PER_CELL=8`，将 `LAMP_FACE` 独立放宽至 `LAMP_FACE_RANGE=64` / `MAX_LAMP_FACES=256`，并在空间配额后按距离补满未使用名额，兼顾远景公平与长廊连续照明。
  2. **发光微方块面自发光**：`MicroblockLights` 原仅对 `ExtraUtilities:greenscreen` 开启面自发光（`screen=true`），导致荧石柱（`ForgeMicroblock:microblock`）等切条微方块仅有矩形光源而缺乏与纯色光屏条一致的面自发光。现对全部发光微方块（荧石、Chisel 荧石/纯色方块 `antiBlock`、染色红石灯、海晶灯及任意 `lightValue > 0` 微方块材质）按材质取色生成 `fixture` 并统一启用 `screen=true` 面自发光 + 暴露面矩形光源。
  3. **Chisel 染色玻璃板与材质驱动凹凸法线**：按 `chisel-2.17.34-GTNH.jar` 的 `Features.GLASS_STAINED_PANE` 与 `RendererCTMPane` 接入全部 8 组 `chisel:stained_glass_pane_*`（16 色 × 6 样式 = 96 变体，`CONNECTED_PANE` Pass 1，`Layer.CHISEL_STAINED_GLASS_PANE`，独立介质 ID `186..201`）；并在 `GlassFinish#writeTexturedNormal` 中基于图集真实像素的 Alpha 与亮度混合高度梯度生成凹凸法线（`panel` / `panel-fancy` / `quad` / `quad-fancy` 为边框/窗格浮雕 `RELIEF`，`bubble` 为气泡高度凹凸 `BUBBLE`，`transparent` 与 `-top` 保持平滑 `SMOOTH`，资源包 LabPBR `_n` 仍优先）。
- **Tests** Java 25 离线 `test :renderer-core:test reobfJar --offline --no-daemon` 与 RTX 5070 OpenGL 4.5 `RenderOwnershipProbe` 通过；`BlockLightsTest`、`TerrainFaceLayersTest`、`StainedGlassVolumesTest` 新增对应回归测试。

### 高清材质包 `16384×16384` 方块图集支持与降采样回退

- **Reference Files** 本地 `TerrainAtlas#acquire,downsample2x`、`AtlasAnimations#bind,flush`。
- **Porting Strategy** C。原 `TerrainAtlas#acquire` 将图集字节上限硬编码为 `256 MiB`（仅支持到 `8192×8192`），导致 GTNH 更换 32×/64× 高清材质包拼接出 `16384×16384`（`1 GiB` RGBA8）图集时直接抛出 `Unsupported terrain atlas size 16384x16384` 并禁用 RTX。现将原生上限放宽至 `1 GiB`（完整支持 `16384×16384`）；若图集更大则自动读取合适 mip 层，若全尺寸上传因显存/驱动受限失败则自动 2× 盒滤降采样上传，并同步扩展 `AtlasAnimations` 支持源图集与目标图集尺寸不等时的按比例动画补丁缩放。
- **Tests** Java 25 离线 `test :renderer-core:test reobfJar --offline --no-daemon`（含 `MachineEmissionTest#acceptsSixteenKBlockAtlasAndDownsamplesCleanlyOnFallback`）与 RTX 5070 OpenGL 4.5 `RenderOwnershipProbe` 通过。

### Angelica 下用户 LabPBR（`_n.png` / `_s.png`）资源包支持

- **Reference Files** 上游 `renderer-core/src/com/nvidia/rtxremix/minecraft/texture/LabPBRConverter.java`，本地 `terrain/AtlasMaterials.java#load,blit,sampleSidecar`、`terrain/SurfaceRelief.java`。
- **Porting Strategy** B。此前 `AtlasMaterials#load` 用同一布尔参数 `loadSurfaceDetails = !angelica` 同时门控“程序化凹凸回退（`SurfaceRelief`）”与“资源包自带 LabPBR 贴图（`_n.png` / `_s.png`）读入”，导致 Angelica 下即使挂载了 LabPBR 资源包也不会读取法线、粗糙度、金属度与自发光通道。现将二者解耦：Angelica 下继续停用程序化 `SurfaceRelief` 回退以保持默认原版/模组材质观感，同时默认启用资源包 LabPBR `_n.png` / `_s.png` 读入与写入（可通过 `-Drtxremix.gtnh.disableLabPbr=true` 关闭，侧车 PBR 图集上限支持 `-Drtxremix.gtnh.maxPbrAtlas`，默认 `4096`，上限 `8192`），并对动态贴图条状 `_n`/`_s` 侧车自动裁剪首帧采样。
- **Tests** Java 25 离线 `test :renderer-core:test reobfJar --offline --no-daemon`（含 `SurfaceReliefTest#readsAuthoredLabPbrIndependentOfProceduralReliefAndSamplesFirstFrameOfAnimatedStrips`）与 RTX 5070 OpenGL 4.5 `RenderOwnershipProbe` 通过。

### GTNH 2.9.2（Angelica 2.2.46 + lwjgl3ify 3.1.0）单 JAR 双版本兼容

- **Reference Files** Angelica `2.2.46`（`996fb54`）`WeatherRenderer$WeatherBatch`、`WeatherInstancedAttribs`（`STRIDE=80` + `LOC_COLOR`/`LOC_LAYER`）、`WeatherParams`（`vanillaTick`/`providerTick`/`providerAge`/`providerInvRadius`）、`InstancedGlslHelpers#weatherPrologue`；本地 `RemixClient#isCompatiblePack`、`RemixAngelicaLoader#hasWeatherBatchClass`、`AngelicaWeatherBatchMixin`、`RemixWeather#InstancedWeatherLayout`。
- **Porting Strategy** B。扩展 `RemixClient#isCompatiblePack` 同时接受 `lwjgl3ify` `3.0.42`/`3.1.0` 与 `angelica` `2.2.43`/`2.2.46`（并支持 `-Drtxremix.gtnh.allowUnsupportedPack=true`）；在 `RemixAngelicaLoader` 中通过类路径资源探测 `WeatherRenderer$WeatherBatch.class`（不提前加载目标类），按需选择旧版 `AngelicaWeatherMixin` 或新版 `AngelicaWeatherBatchMixin`；在 `RemixWeather` 中改为运行时反射解析 `WeatherInstancedAttribs` 与 `WeatherParams` 布局并补充 `WeatherParams3`、`LOC_COLOR`、`LOC_LAYER` 绑定，消除编译期常量内联与字段变更导致的 `NoSuchFieldError`，实现单 JAR 同时兼容 GTNH 2.9.0 与 2.9.2（官方 RTX Runtime 与宿主模组均无需改动）。
- **Tests** Java 25 离线 `test :renderer-core:test reobfJar --offline --no-daemon`（含 `PackCompatibilityTest` 覆盖 2.9.0/2.9.2 版本门禁与 48/80 字节双天气布局解析）与 RTX 5070 OpenGL 4.5 `RenderOwnershipProbe` 通过。

### 夜间玻璃天空反射修正、灯笼面光源与核心启动参数内置

- **Reference Files** 本地 `RemixSession#atmosphereDomeStrength,updateAtmosphere,uploadAtmosphere`、`SkyCloudDome#fillParameters`、`BlockLights#addLanternFaces,isLanternBlock,isFullBlockAreaLamp`、`AtlasMaterials#EmissionMask`、`RemixClient#booleanProperty`、`TerrainScene`、`RemixAngelicaLoader`。
- **Porting Strategy** B/C：
  1. **夜间染色玻璃天空反射**：此前 `NIGHT_DOME_STRENGTH = 70f`（高于白天的 `16f`）叠加 `SkyCloudDome` 在地平线以下仍传全额 `18f` 太阳光，导致夜间 RTX 穹顶亮度在自动曝光下呈现明亮晨空蓝色。现将 `NIGHT_DOME_STRENGTH` 降至 `3.5f`、地平线以下平滑衰减云层太阳光照并统一太阳 X 轴符号、在昼夜切换时通过 `skyDome.replace` 强制刷新穹顶句柄与缓存，并在 `SKY_FILL` 变更时立刻刷新照明穹顶。
  2. **灯笼改面光源与灯芯自发光**：针对 Et Futurum `BlockLantern`（`etfuturum:lantern` / `soul_lantern`），不再使用悬浮于 `y+0.7` 的点光源球体，改为按站立/悬挂元数据在灯笼四面玻璃外侧生成 4 个等光通量矩形面光源（`LightInfoRectEXT`），同时在 `AtlasMaterials` 新增 `EmissionMask.LANTERN` / `SEA_LANTERN` 仅点亮灯芯玻璃区域（铁笼保持不发光），并将 `etfuturum:sea_lantern` 与 `Blocks.lit_redstone_lamp` 纳入六面矩形面光源。
  3. **核心参数内置默认开启**：`primaryScene`、`physicalGlass`、`retainedTerrain`、`asyncTerrain`、`startOnJoin`、`modFluids` 全部内置默认 `true`（仍可用 `-Drtxremix.gtnh.<name>=false` 显式关闭），新用户零 JVM 参数即可直接正常开玩。
- **Tests** Java 25 离线 `test :renderer-core:test reobfJar --offline --no-daemon`（含 `SkyLightingCadenceTest`、`BlockLightsTest`、`MachineEmissionTest`、`PackCompatibilityTest`）与 RTX 5070 OpenGL 4.5 `RenderOwnershipProbe` 通过。

### 远景框架白边闪烁修复（透明孔洞 RGB 扩张 + Cutout Alpha 阈值对齐 + 共面框架去重）

- **Reference Files** 上游 `BlockTextureManager#dilatedAlbedo,buildAtlasOpaqueMaterialInfo`（`alphaReferenceValue(128)`）与 `LabPBRConverter#dilateTransparentRgb`；本地 `TerrainAtlas#dilateTransparentRgb,CUTOUT_ALPHA_THRESHOLD,DECAL_ALPHA_THRESHOLD`、`TerrainFaceLayers#removeOpposingCoplanarCutoutQuads`、`TerrainScene`。
- **Porting Strategy** B：
  1. 实查 GTNH 框架贴图确认 `goodgenerator/radiationProtectionSteelFrame.png` 在 `alpha = 0` 透明孔洞内含 42 个纯白 `FFFFFF` 像素；未做透明孔洞 RGB 扩张时，`dxvk-remix` 自动生成的 GPU mipmap 会将纯白孔洞混入黑色框架边缘。现移植上游 `dilateTransparentRgb`，在完成 PBR 与玻璃染色采样后、上传方块图集前，对全部镂空图块将邻近不透明 RGB 逐波扩张进 `alpha == 0` 像素（保持 `alpha == 0` 不变），消除一切 mip 白边/黑边串色。
  2. 将普通镂空层（`CUTOUT` / `FOLIAGE` / `LEAVES`）的 `alphaReferenceValue` 从 `26`（10%）对齐至上游 `127`（`>` 即 `>= 128` / 50%），防止 1 像素宽斜撑框架在远景 mip1/mip2 处因 `alpha = 64 > 26` 反复实心化闪烁；贴花层（`DECAL`）保留 `DECAL_ALPHA_THRESHOLD = 26` 以维持半透明边框过渡。
  3. 针对 `gregtech:gt.blockframes`（`BlockFrameBox`）相邻方块互相输出整数格界共面反向四边形的问题，在 `Layer.CUTOUT` 上传阶段经 `TerrainFaceLayers#removeOpposingCoplanarCutoutQuads` 保留其一（借助 `rtx.enableCulling = false` 双面渲染保持外观一致），消除相邻框架接触面在 `Tlas::Opaque` 中的共面 Z-fighting 闪烁。
- **Tests** Java 25 离线 `test :renderer-core:test reobfJar --offline --no-daemon`（含 `MachineEmissionTest#dilatesWhiteTransparentHolesWithDarkFrameRgbWithoutChangingAlpha` 与 `dropsOpposingCoplanarDuplicateCutoutFrameFaceWhileKeepingDistinctUv`）与 RTX 5070 OpenGL 4.5 `RenderOwnershipProbe` 通过。

### 框架后玻璃闪烁、来回移动整区块闪烁与灯笼 1:1 三档发光贴图修复

- **Reference Files** 本地 `TerrainComposite#recoverGlassEdge,enclosedCutoutForeground,recoverEdge,coveredPlaneMatchesRay`、`CeleritasTerrainDrawMixin`、`CeleritasTerrainCoverage#shouldKeepSection`、`RemixSession#drawAngelicaOpaqueTerrain,collectSectionColorCoverage`、`ChunkManager#hasLiveOpaque`、`AtlasMaterials`（独立 `MAX_EMISSION_ATLAS_SIDE=8192` 与 `EmissionMask.LANTERN` 三档曲线）。
- **Porting Strategy** B（组合层与图集生成修复）。
  1. **框架后放玻璃闪烁**：`TerrainComposite#recoverEdge` 与 `coveredPlaneMatchesRay` 此前把背景玻璃的 `waterMask` 当成前景遮挡过滤掉框架像素；`recoverGlassEdge` 此前在 `partialTerrain` 禁用 Pass 1 玻璃、仅搜索 4 个正交邻居且对被框架包围的亚像素孔洞直接 `discard` 露出天空/原生玻璃。现改为仅当 `waterMask` 位于不透明表面前方时跳过、`recoverGlassEdge` 放开 Pass 1 局部地形并扩展至 8 邻域 + 2 步长，且对两侧被前景框架夹住的孔洞在校验无晚阶段覆盖后保留重建的 RTX 像素。
  2. **来回移动整区块闪烁**：实机排查确认为 Angelica 的 CPU 动态光源（`DynamicLights`）在 RTX 开启时未被自动抑制（Angelica 原生仅在 Iris 光影激活时关闭 `DynamicLights`），导致移动时反复触发 `ChunkRebuildManager` 整区块重建。新增 `AngelicaDynamicLightsMixin`（经 `RemixAngelicaLoader` 按类存在性加载），在 `RemixClient.wantsTerrain()` 为真时自动返回 `isEnabled() == false` 并跳过 `processChunkRebuilds`，关闭 RTX 后即刻恢复；同时保留视距内部区块驻留保护（`CeleritasTerrainCoverage#shouldKeepSection`）、`hasLiveOpaque` 覆盖与 `TerrainComposite` 斜视角边界平面匹配，恢复 `drawAngelicaDepthOnly` 保持全帧零原版地形着色开销。
  3. **灯笼发光贴图**：GTNH 8192×8192 方块图集此前被 `MAX_PBR_ATLAS_SIDE=4096` 降采样为 4096×4096（`16×16` 灯笼被压成 `8×8`，隔列采样抹掉右边框并拉宽发光区）。现为 `emission` 通道独立使用最高 8192×8192（1:1 对应），并将 `EmissionMask.LANTERN` 调整为铁框/深棕边框不亮（`0`）、外圈橘/青玻璃中等亮（`14~32`）、中心 4 像素最亮（`120`）。
- **Tests** Java 25 离线 `test :renderer-core:test reobfJar --offline --no-daemon` 与 RTX 5070 OpenGL 4.5 `RenderOwnershipProbe`（含 `verifyCutoutFrameOverGlass`）通过。

## Distant Horizons 远景合成

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft main `aa66389ca5bcabfb5cfaed12b9ce3f6c05cfaa19`、v0.1.1 `7d2ba9f18415a6b518b9824a3b8faa79da0d96ac` 和配对 Runtime `a00da12a`。公开 dxvk-remix `d454fd0814f84cfd92390469da998732fea20c02`。GTNewHorizons/Angelica 2.2.43 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。本地 DH Forge17 preview8-rple-biomes 以 JAR SHA-256 `AFCBA9CB1A0B54AF327DD10F7B6D3EEA7E4D0DA391B100BCD25F8C95DB3DAB1A` 为准，未推定源码提交。
- **Reference Files**　两版 `minecraft/mixin/WorldRendererMixin.rtxremix$skipVanillaTerrainLayer` 在 RTX 接管时跳过原版地形。公开 `public/include/remix/remix_c.h` 的 DrawInstance 和配对 Runtime 均无需修改。Angelica `early/celeritas/terrain/MixinRenderGlobal.sortAndRender` 与 DH `forge17.mixin.MixinRenderGlobal.renderLods/renderLodsFade` 共用宿主入口。DH `GlDhMetaRenderer.copyToMcTexture → GlDhCopyShader.renderToFrameBuffer/renderToMcTexture` 和 `assets/distanthorizons/shaders/copy/gl/apply.frag` 写回远景颜色。实机确认 preview8 没有调用同包中的 GlDhApplyShader。核对 `GlDhVanillaFadeShader.onApplyUniforms/onRender` 与 `fade/gl/vanilla_fade.frag` 的径向距离和颜色混合。
- **Porting Strategy**　E 类可选桥接。沿用 TerrainComposite 的帧内颜色附件检查、地形快照和 RTX 深度。早期直出保留 DH 背景并让 DH 自行渐变。晚合成在不透明阶段已执行 DH 渐变时，按实际起止距离从 RTX 大气散射结果过渡到宿主已渐变颜色。两条路径都不提交 LOD 网格。
- **Required Differences**　直接跳过宿主颜色会丢失晚合成需要的过渡带，因此 DH 应用后且未提前直出时保留 Angelica 不透明颜色。可能增加绘制开销。DH 关闭、没有应用或附件失配时不使用远景快照。若 DH 提供同帧最终合成回调及渐变区间，可移除内部着色器钩子。
- **Tests**　见 [兼容记录](COMPATIBILITY.md#distant-horizons)。交叉审查待完成。

DH 雾色适配同属 E 类。检查 `GlDhFogShader.onApplyUniforms` 对 `DhApiFogRenderParam.getFogColor` 的读取。复用 `SkyAtmosphere.pollDome` 已异步取得的显示空间地平线采样和 `withHorizonFog` 的方位角。只在本帧已经绘制 RTX 天空时替换传往 DH 的雾色，保留原 alpha 和 DH 自己的雾密度。宿主提供统一天空颜色后可移除该钩子。

### DH 透明阶段

- **Upstream Reference**　沿用上节 NVIDIA main、发行配对、公开 Runtime、Angelica 和 DH preview8 JAR。未修改 JNI、Remix Runtime 或水材质。
- **Reference Files**　DH `forge17.mixin.MixinRenderGlobal.renderLodsFade` 在 sortAndRender 尾部调用 `forge17.RenderHelper.renderFade(true)` 和 `ClientApi.renderFadeTransparent`。核对 `fade/gl/vanilla_fade.frag` 的整屏颜色及 alpha 输出。对照 Angelica `MixinRenderGlobal.sortAndRender`、本地 `CeleritasTerrainDrawMixin`、`RemixSession.captureDeferredTranslucency` 与 `TerrainComposite.visiblePhysicalSurface`。
- **Porting Strategy**　E 类桥接。仅主视图已写回 DH 远景、存在延迟场景且成功捕获非空透明绘制列表时，跳过 DH 第二次全屏渐变。仍使用原有水面遮挡、颜色和深度检查。按 DH 实际渐变范围向同层 afterWaterColor 过渡。仅深度绘制时不读取无效颜色。
- **Required Differences**　透明绘制后的全屏写回使合成器无法确认宿主颜色是否仍属于水面。直接放宽颜色检查会覆盖真实的后绘制元素。DH 关闭、没有完成捕获或不在主视图时保留原行为。若 DH 支持在最终合成后执行只针对远景的渐变，可移除此拦截。
- **Tests**　见 [DH 水面对照](BENCHMARKS.md#dh-水面对照)。RenderOwnershipProbe 覆盖近景光追、远水渐变、覆盖物和深度。

### DH 简化网格进入 Remix

- **Upstream Reference**　沿用本节 NVIDIA main、发行配对、公开 Runtime、Angelica 和 preview8 JAR 的固定版本。
- **Reference Files**　核对 renderer-core 的 MeshUploader.upload、RemixMeshStore.Mesh.draw/retire、CloudShadows.createMesh 和本地 TerrainScene 的顶点色混合、applyWaterTexcoords 与 WaterMaterial.get。DH core/dataObjects/render/bufferBuilding/LodQuadBuilder、common/render/openGl/glObject/buffer/GLVertexBuffer.uploadBuffer、terrain/GlDhTerrainShaderProgram.render、GlShaderProgram、assets/distanthorizons/shaders/terrain/gl 的顶点与片元入口、GlDhFogRenderer.render 及 Angelica LodRendererEvents 的雾开关。
- **Porting Strategy**　B 类复用上传器、材质库、实例变换和延迟回收。E 类转换 Forge17 DH 独有的 16 字节顶点及区块位置。按 EDhApiBlockMaterial.WATER（12）区分水面，按正交矩形裁掉近景，仍由同一 Remix 场景照明。RTX 生效时跳过 DH 雾后处理，取代先前的雾色改写。
- **Required Differences**　官方跳过宿主地形的入口无法取得 DH 合并后的面和区块坐标。仅从 DH 实际绑定的缓冲取快照，避免读取 GPU。DH 顶点布局、着色器源码和绑定顺序均有版本风险。未提交区域保留宿主颜色，升级时复核材质号和顶点格式。若上游提供 DH 网格源可删除采集桥。
- **Tests**　DistantSceneTest 覆盖缓冲和裁剪，RenderOwnershipProbe 覆盖过渡、远景命中、深度和后绘制覆盖。实机见 BENCHMARKS.md。待独立交叉审查。

### DH 可见表面校验

- **Upstream Reference**　沿用前述 NVIDIA、Angelica 及 DH preview8 版本。对照 [Iris 的 DH 接口](https://shaders.properties/current/reference/mod-support/distant_horizons/) 和 sixthsurge/photon 主分支 e4b00e3c80c487dc6ee5aa9fb05ec0b216c6b3a6 的 shaders/program/dh_terrain.fsh 与 dh_water.fsh。另核对 Test 本地光影包，未将其代码或资源引入工程。
- **Reference Files**　ComplementaryUnbound r5.9 + EuphoriaPatches 1.10.0 的 program/dh_terrain.glsl 165–167、dh_water.glsl 116/166 和 composite1.glsl 159–173。原版 r5.9 一致。两者以水平距离和抖动过渡，水面避开已有近景深度，合成时逆投影 DH 深度。Photon 按可配置的重叠范围和渐变长度抖动裁剪。Derivative Main d24.4.14 的 program/DH/Terrain.frag 与 Water.frag 采用 0.8 倍 far 起点。iterationRP Alpha 0.8.15 的 Lib/Programs/Gbuffers/DH_Terrain_FS.glsl 与 DH_Water_FS.glsl 使用 0.7 倍 far 和独立深度还原。它们的 far 不能直接替代 Remix 的远裁面。
- **Porting Strategy**　B 类适配独立投影距离比较，E 类获取 DH 纹理。核对 LodRenderer、GlDhMetaRenderer.copyToMcTexture/getActiveDepthTextureId、RenderUtil.setDhProjectionMatrix/setClipPlanes、DhApiRenderParam.dhProjectionMatrix。参考 DH 的 fade/gl/vanilla_fade.frag 中 calcViewPosition，在 DH 清理前读取 OpenGL 实际 GL_CLIP_DEPTH_MODE。反向 Z 也可以使用负一到正一的裁剪范围，不能通过 m23 符号推断。读取 m22 和 m23 以反解观察空间距离，避免使用可能未应用 7.5 格钳制的 nearClipPlane。
- **Required Differences**　Remix 额外的光追命中可能来自缺面后的山背。仅宿主未占用的远景允许替换，深度不符保留 DH，矩阵不可用时关闭网格提交。屏幕空间随机丢弃不能直接用于有反射和间接照明的持久网格。缓冲超过余量时记住所需面数，允许后续较小缓冲进入。仍需独立交叉审查。
- **Tests**　RenderOwnershipProbe 同一光追命中分别模拟前景阻挡和表面一致，检查深度和后绘制颜色。自然地形对照见 BENCHMARKS.md。

### Complementary Unbound + Euphoria 的分层过渡

- **Upstream Reference**　沿用前述 NVIDIA main aa66389ca5bcabfb5cfaed12b9ce3f6c05cfaa19、DH preview8 和 GTNewHorizons/Angelica 2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6。对照本机 ComplementaryUnbound r5.9 + EuphoriaPatches 1.10.0 生成后的着色器。包内文件没有 Git 元数据，以下列出 SHA-256 前 16 位，未打包第三方文件。
- **Reference Files**　Angelica 的 net/coderbot/iris/uniforms/CameraUniforms.getRenderDistanceInBlocks。光影包 shaders/program 下 dh_terrain.glsl（3830712A5B6330EC）第 84–207 行的材质、圆柱距离、抖动和光照，dh_water.glsl（F73B388360A70381）第 116–207 行的近景深度、垂直距离倍率和反射，deferred1.glsl（2067C39FBBADB919）第 159–201 和 488–506 行的独立远景深度、GetLODShadows 和环境遮蔽。DH GlDhMetaRenderer.getActiveColorTextureId、getActiveDepthTextureId 和 RenderHelper.renderFade。
- **Porting Strategy**　B 类适配。地形覆盖率在实际视距的 40% 到 60% 之间平滑上升，静态有序抖动，水面使用两倍垂直距离并渐变透明度。光追几何继续在近景边界外提交，避免重复表面。屏幕合成优先检查宿主深度及后绘制内容，仅在空白处选用同一可见表面的光追颜色或独立 DH 颜色。无匹配的光追时用 DH 深度近似太阳遮挡和局部遮蔽。
- **Required Differences**　E 类桥接。无 Iris G-buffer、时域累积或光影包的材质库。复用 RTX 的相机、太阳和天空。仅对回退层使用 8 步短距离屏幕追踪与 4 邻域遮蔽，避免给 RTX 再叠一层阴影。保留原生水材质，独立图层可用时跳过 DH 额外的整屏渐变。未更换天空或启用额外白雾。
- **Tests**　RenderOwnershipProbe 加入独立颜色、深度错位、相邻水面选择、前景覆盖和宿主深度断言。实机对照见 BENCHMARKS.md。待独立交叉审查。

### 远景陆地预算

- **Upstream Reference** 和 **Reference Files** 沿用上节固定的 NVIDIA、Angelica、DH 和本地 Euphoria 版本。参照 dh_terrain.glsl 的过渡及 deferred1.glsl 的独立深度光照。
- **Porting Strategy** B 类。在两侧共用 DH 材质和简化阴影，用同一表面的 RTX 命中补充光照，避免按整块网格是否驻留切换全部颜色。
- **Required Differences** E 类。24 万面上限属于本地桥接，64 格外圈及亮度差限幅为本地策略。若原生可见性和材质管线可统一接管，应删除双层混合。
- **Tests** DistantSceneTest 验证交界、角落及负坐标，RenderOwnershipProbe 验证远侧光照收敛、宿主深度与覆盖物。实机记录见 BENCHMARKS.md，交叉审查待完成。

DH preview8 的 GlDhTerrainShaderProgram 把顶点颜色作为归一化字节属性传入 vert.vert 的 color。对照本地 GodforgeScene 的 RGBA 到 ARGB 转换及 HardcodedVertex.writeTo，修正 DistantScene 的红蓝顺序，仅用于不透明面。

### Gemini 7 基线与 DH 可见性修复（2026-12-13）

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft main aa66389ca5bcabfb5cfaed12b9ce3f6c05cfaa19 和 v0.1.1 7d2ba9f18415a6b518b9824a3b8faa79da0d96ac，配对 Runtime a00da12a。独立核对公开 dxvk-remix d454fd0814f84cfd92390469da998732fea20c02，GTNewHorizons/Angelica 2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6。Forge17 DH preview8-rple-biomes JAR 的 SHA-256 仍为 AFCBA9CB1A0B54AF327DD10F7B6D3EEA7E4D0DA391B100BCD25F8C95DB3DAB1A。
- **Reference Files**　两版 minecraft/mixin/WorldRendererMixin.rtxremix$skipVanillaTerrainLayer，main 的 renderer-core 下 asset/RemixMeshStore、terrain/ChunkManager 和 entity/RemixEntitySubmitter。公开 public/include/remix/remix_c.h 的 DrawInstance 和持久实例接口。Angelica early/celeritas/terrain/MixinRenderGlobal.sortAndRender 和上文 DH 的 GlDhMetaRenderer 颜色与深度出口。
- **Porting Strategy**　B 类保留 7281f6f 的分区与实体缓存、批量形状遮罩、直接输出和远景网格。DistantScene 在提交前按上一帧显示列表隐藏本帧缺席的实例，独立保留上传缓存。保留圆形裁剪、分层水材质、近处优先和 RTX 命中颜色。
- **Required Differences**　E 类。上游直接跳过原版地形，Forge17 同时有宿主、DH 与 RTX 三套深度。离屏复现一个 126.5 格邻点覆盖 85 格前景，以及天空漏射把墙面 0.9 深度写为 1。按当前像素视深判定，低分辨率只允许连续坡度估计。直接输出在墙面漏射时保留深度，原分辨率有宿主颜色时也保留颜色。64 个方向的陆地和水面覆盖只影响接缝渐变。待统一可见性与深度来源后可移除该桥接。
- **Tests**　DistantSceneTest、RenderOwnershipProbe 与存档副本结果见 BENCHMARKS.md。Codex 已复核 Gemini 基线并修正上述两项复现问题，后续修改待独立复核。

### DH 远水与近景透射（2026-12-13）

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft aa66389ca5bcabfb5cfaed12b9ce3f6c05cfaa19，发行配对 v0.1.1 7d2ba9f18415a6b518b9824a3b8faa79da0d96ac 和 Runtime a00da12a，公开 dxvk-remix d454fd0814f84cfd92390469da998732fea20c02，Angelica 2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6，DH 同上节。
- **Reference Files**　rtxremix-java/src/com/nvidia/rtxremix/MaterialInfoTranslucentEXT.java 的透射和折射属性，WorldRendererMixin.rtxremix$skipVanillaTerrainLayer，Angelica MixinRenderGlobal.sortAndRender。对照本地 TerrainScene.distantWater、applyWaterTexcoords、GeometryDepthMask.drawSections、TerrainComposite.waterColor。
- **Porting Strategy**　B 类。复用近景的水材质、波纹 UV、遮罩绘制和水柱散射函数。仅采集已提交的 DH 水面顶面，按相同的裁剪和高度偏移缓存深度几何，随网格释放。
- **Required Differences**　E 类。原版视锥以外无法用宿主水面深度，还可能看到透射后的河床或天空。沿用宿主投影的 XYW，用 1 格近面和 RTX 远面生成独立遮罩。仅在无宿主前景、DH 未遮挡、实际存在水面的像素接受透射。低分辨率下须核对射线中心水面高度。河底不可用时复用近景无底散射距离。统一深度可覆盖 DH 后应去掉额外遮罩。
- **Tests**　DistantSceneTest 验证水平顶面和裁剪，RenderOwnershipProbe 验证 600 格处透射与天空交替、河岸遮挡和后绘制覆盖。实机见 BENCHMARKS.md。待独立复核。

## DH 远水恢复和缓冲区生命周期（2026-12-13）

- **Upstream Reference** 沿用 Round 1 的发行配对。另查 NVIDIA rtx-remix-minecraft 本机源码 d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8。
- **Reference Files** renderer-core/src/com/nvidia/rtxremix/minecraft/util/DirectBufferPool.java 的 acquire、release 和上节的区块发布逻辑。宿主由 RemixSession 构造 DistantScene，draw 与 build 负责可见性和发布，reset 释放暂存区。
- **Porting Strategy** B 类容量分级，E 类 DH 远水遮罩恢复。按上游的二次幂容量增长策略保留单个场景私有 FloatBuffer。使用同一个 WaterHost 分配和释放，材质及混合句柄仍从当前 TerrainScene 获取。
- **Required Differences** 上游池管理共享 ByteBuffer。本地 GL 遮罩上传需要单线程 FloatBuffer，原来每帧创建适配器导致所有者检查持续失效。只有遮罩创建失败、裁剪未过期时才走低优先级修复队列。间隔从 30 帧逐次翻倍，上限 480 帧。预算不足或再次失败时保留有效陆地，裁剪变化走正常重建。若 DH 改为与上游共用区块发布及深度数据，可移除独立重试和暂存区。
- **Tests** DistantSceneTest 覆盖固定机位 120 帧、连续失败、上传预算竞争、80 帧飞行分配和世界重置。294 项 JVM 测试及 RTX 5070 离屏 RenderOwnershipProbe 通过。游戏对照见 BENCHMARKS.md。
- **实机发现** lwjgl3ify 3.0.42 按类识别 Lwjgl3Aware。匿名适配器 DistantScene$1 未标记时，MemoryUtil 被重映射到不存在的 org.lwjglx.system.MemoryUtil。改用显式标记的 TerrainWaterHost，增加针对发布 JAR 的离屏注解回归。验收时核对 DH native draw 的水面数量，避免把降级误判为提速。

## 多对象 Pass 0 与降分辨率深度（2026-12-13）

- **Upstream Reference** NVIDIA rtx-remix-minecraft main aa66389ca5bcabfb5cfaed12b9ce3f6c05cfaa19、v0.1.1 7d2ba9f18415a6b518b9824a3b8faa79da0d96ac、配对 Runtime a00da12a。公开 dxvk-remix d454fd0814f84cfd92390469da998732fea20c02 仅供接口语义核对。Angelica 2.2.43 2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6，实例 GregTech 5.09.54.265。
- **Reference Files** 上游 versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/EntityRenderDispatcherMixin 的渲染边界、BlockEntityRenderDispatcherMixin.captureBlockEntityInPlace，配对版 src/main/java 同名分派器，renderer-core 的 RemixEntitySubmitter。公开 Runtime src/dxvk/rtx_render/rtx_remix_api.cpp 的 primaryDepth 输出。Angelica CeleritasWorldRenderer.renderBlockEntities、isEntityVisible 和 ModelPartBatcher.partDraw、atlasSlotFor。GT 实例字节码 BaseMetaTileEntityRenderer.func_147500_a 只对 IMTERenderer 调用 renderTESR，BaseMetaTileEntity.setActive 更新纹理状态。
- **Porting Strategy** B 类复用已有实体提交器和箱子常驻网格，C 类模型姿态适配，E 类 Angelica 批次和 GT 分派。逐对象验证上一普通帧的实际几何、姿态、纹理和绘制次数，当前帧重新计算姿态。相同材质必须等全部对象回调后才能使用同一 GPU 条件。动态基础机器继续通过当前区段代次和不透明覆盖检查，带额外 TESR 的类型仍交还宿主。
- **Required Differences** 1.7.10 先画区块再分派实体，不能在 Pass 0 取得上游的同帧渲染栈。限制模型、状态和场景，模型缺失或数量不符即放弃提前输出。配对接口缺少全分辨率物体 ID，降分辨率只在无 DH、已提前提交的纯不透明场景开放。合成读取 GPU 证明所验证的同一个深度采样点。后续遮挡精度受主射线分辨率限制。待能复用同帧分派或获得全分辨率深度时移除对应桥接。
- **Tests** EarlyEntityProbeTest、VerifiedEntityLayerTest、RenderOwnershipProbe.verifyEarlyPass0Fallback；实机详见 BENCHMARKS.md。

## Personal Space 天空与体积云量（2026-12-16）

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft 本地 origin/main 40584e2c5b849806b9c63341bac8b919dbe71b93 与发行 7d2ba9f18415a6b518b9824a3b8faa79da0d96ac（Runtime a00da12a），dxvk-remix 0f4d2788af8667965f3c417c3d79846e632cb53e，Angelica 2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6。
- **Reference Files**　renderer-core/src 和发行 src/main/java 下 com/nvidia/rtxremix/minecraft/sky/SkyRenderer.fixedSkyRadiance，Angelica CloudRenderer.supportsLayers，Personal Space 1.0.41 的 PersonalWorldProvider.updateSkyType、getCloudHeight、calculateCelestialAngle 及 DimensionConfig.SkyType 的发行字节码。
- **Porting Strategy**　B 类。沿用 NORMAL 天空路径。SkyCloudDome.Frame.weather 将云量传给现有 CloudField.Params.of，复用 cloud_sky.comp 的 marchClouds 和 CloudShadows。没有改动 Runtime 接口。
- **Required Differences**　E 类。Forge 1.7.10 无 SkyFrame.Type，按私人维度 provider 全名识别动态 ID，保留自定义天空处理器。若宿主提供等价天空类型则移除类名判断。RTX 云量不依赖原版视距，仍尊重私人维度禁云时的负无穷高度。
- **Tests**　SkyLightingCadenceTest 覆盖维度识别与云量偏移。实机跨维度、特殊天空、低视距帧耗和交叉审查待验证。

## 夜间深度采样复用

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft main aa66389ca5bcabfb5cfaed12b9ce3f6c05cfaa19、v0.1.1 7d2ba9f18415a6b518b9824a3b8faa79da0d96ac 配 Runtime a00da12a。公开 dxvk-remix d454fd0814f84cfd92390469da998732fea20c02。
- **Reference Files**　main versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/gl/MinecraftOpenGlGraphicsIntegration.java compositeOutput 委托 textureOverlay.render 后执行宿主绘制。v0.1.1 src/main/java/com/nvidia/rtxremix/minecraft/gl/TextureOverlay.java render 绘制整张纹理。公开 src/dxvk/rtx_render/rtx_composite.cpp 设置 skyBrightness，不能据此推断发行版提供独立覆盖率。
- **Porting Strategy**　E 类，限 GTNH TerrainComposite.resolveCutout。沿用原有宿主夜空与 RTX 前景的合成策略。固定九组 gather 的偏移和分量，复用稀疏模板的 28 个深度，保持等亮度时的选择顺序。
- **Required Differences**　宿主夜空与光照穹顶不同，见前文夜间镂空对照。边界不能平移整个 gather，否则会改变有效采样的分量。越界点在 cutoutTap 返回。发行接口提供独立覆盖率或统一天空后删除该修正。
- **Tests**　见 BENCHMARKS.md 夜间采样复用。待 Gemini 复核分量顺序和完整合成着色器寄存器压力，未合入主线。

## DH 远树轮廓的帧间稳定性

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft main dba82696c9396ae19546ac30c193842129f0774a（Runtime 2555bbc3），配对 v0.1.1 7d2ba9f18415a6b518b9824a3b8faa79da0d96ac（Runtime a00da12a），公开 dxvk-remix d454fd0814f84cfd92390469da998732fea20c02。实测 Angelica 2.2.43、DistantHorizons-upstream-preview8-rple-biomes.jar（SHA256 AFCBA9CB1A0B54AF327DD10F7B6D3EEA7E4D0DA391B100BCD25F8C95DB3DAB1A）。
- **Reference Files**　main versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/gl/MinecraftOpenGlGraphicsIntegration.compositeOutput 和 v0.1.1 src/main/java/com/nvidia/rtxremix/minecraft/gl/TextureOverlay.render 输出整张颜色纹理。GTNH 的 DistantHorizonsDepthMixin 在 GlDhMetaRenderer.copyToMcTexture 尾部获取 getActiveDepthTextureId 和 getActiveColorTextureId。RemixSession 在合成前交给 TerrainComposite.distantLayers 和 distantRtx。
- **Porting Strategy**　E 类。DH 独立深度与降分辨率射线间的遮挡判定只针对旧版宿主，继续沿用水面优先顺序、原有投影换算、光照和颜色附件。两条输出路径共享 lodSilhouette。
- **Required Differences**　固定相机下，单点深度吻合会随射线抖动而变化。沿两个轴检查 DH 相邻深度的二阶差分，连续坡面仍走原匹配。复用过渡区容差，限定相邻表面有支持的轮廓，保留孤立远山。天空侧只拒绝来自远景范围的越界射线。若 Runtime 提供同输出分辨率且无抖动的覆盖信息，可移除此判定。风险包括出现在树冠轮廓的 DH 色调差异及额外四次深度读取。
- **Tests**　见 BENCHMARKS.md 和 tools/fixtures/RenderOwnershipProbe.java。待 Gemini 复核远景光照差异、陡坡和水岸边界，未合入主线。

## 2026-12-18 · DLSS 地形轮廓稳定性

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft 40584e2c5b849806b9c63341bac8b919dbe71b93 与 v0.1.1 7d2ba9f18415a6b518b9824a3b8faa79da0d96ac（Runtime a00da12a），NVIDIAGameWorks/dxvk-remix 0f4d2788af8667965f3c417c3d79846e632cb53e。
- **Reference Files** versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/gl/MinecraftOpenGlGraphicsIntegration.java 的 compositeOutput、发行版 src/main/java/com/nvidia/rtxremix/minecraft/gl/TextureOverlay.java 的 render、公开 Runtime src/dxvk/rtx_render/rtx_remix_api.cpp 的 m_primaryDepth 导出。公开代码仅作接口对照。
- **Porting Strategy** E。沿用 Runtime 颜色重建。上游整帧覆盖无法保留 GTNH 宿主天空与待接管区块。固定夜景中远树的原始重建颜色几乎不跳变，合成后每帧约 179 像素跳变。主射线深度不能直接作为显示分辨率下的轮廓掩码。
- **Required Differences** TerrainComposite.displayEdge 在不透明地形深度突变处使用宿主轮廓。缺少完整覆盖证明且深度不匹配时检查邻近射线。风险包括额外纹理读取和无法区分贴近轮廓的独立物体。若 Runtime 提供稳定的显示分辨率覆盖信息，优先替换局部推断。
- **Tests** RenderOwnershipProbe.verifyReconstructedEdge 在 9×9 显示和 5×5 射线深度下切换命中与未命中。实机数据与限制见 BENCHMARKS.md 同日条目。

## 2026-12-19 · DLSS 与 DH 同帧合成

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft main bf4d8711020e01953bed13fa0eb13122ae79190e，发行 v0.1.1 7d2ba9f18415a6b518b9824a3b8faa79da0d96ac（Runtime a00da12a）。公开 dxvk-remix 0f4d2788af8667965f3c417c3d79846e632cb53e 的深度接口沿用前一节结论。
- **Reference Files** versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/RemixRenderer.compositeHostOutput、renderAdditionalHostPasses 和 gl/MinecraftOpenGlGraphicsIntegration.compositeOutput。上游用 TextureOverlay 直接展示重建颜色，天气另读深度。未找到对应的 DH 合成分支。
- **Porting Strategy** B 类复用显示网格上的重建颜色，E 类适配独立 DH 层。TerrainComposite.tracedLand 在中心射线不匹配时只查相邻深度，始终使用原显示位置颜色。沿用 DH 距离容差和已有回退。
- **Required Differences** GTNH 的 DH 缓冲可能超出上传预算，仍需几何证据。形状与延后水面已在像素层处理，不再关闭全屏重建。部分覆盖时继续验证命中区块，天空侧允许轮廓拒绝越界射线。风险为相近深度不同表面误判、额外采样和移动遮挡处的残影。获得统一全场景覆盖或显示分辨率覆盖标记后移除局部深度推断。
- **Tests** RenderOwnershipProbe 的 DH 抖动和形状附件场景、NightCutoutProbe、主世界副本与转动对照见 BENCHMARKS.md。待 Gemini 复核缺失区块及遮挡切换。

## 2026-12-19 整帧颜色与多层夜间剪裁

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft bf4d8711020e01953bed13fa0eb13122ae79190e，NVIDIAGameWorks/dxvk-remix d454fd0814f84cfd92390469da998732fea20c02（本地源码对照，未认定为实例 DLL 对应版本）。
- **Reference Files** versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/ 下的 MinecraftClientRuntime.renderAndSubmitFrame 调用点、RemixRenderer.compositeHostOutput、gl/MinecraftOpenGlGraphicsIntegration 的 textureOverlay.render，renderer-core/src/com/nvidia/rtxremix/minecraft/sky/SkyRenderer.updateAtmosphericDomeLight 和 publishSkyDome。dxvk-remix 的 src/dxvk/shaders/rtx/pass/composite/composite.comp.slang 主射线未命中分支优先使用活动 dome，rtx_render/rtx_composite.h 的 skyUseProbeForPrimaryRays 在该分支无效。
- **Porting Strategy** B，已验证整帧分支可选择照搬上游颜色输出语义。E，GTNH 夜间保留宿主背景，并扩展已有 displayEdge 到前后两层都有光栅深度的情况。
- **Required Differences** 上游直接覆盖后再画额外宿主层。GTNH 的 SkyAtmosphere 在可见层另画星月，RemixSession 单独增益照明贴图。午夜直接覆盖实测出现整片蓝天。整帧实验沿用 DirectFrameProof、手持物遮罩及宿主深度，早期 Pass 0 和证据不足时沿用原流程。默认路径需要近邻射线未命中和暗色覆盖样本，避免对所有蓝色材质统一压暗。风险包括深蓝材质误判、额外读取和孤立亮点跳动。统一可见天空与主射线背景并验证 DH、雾和遮挡后再移除局部推断。
- **Tests** Gradle、RenderOwnershipProbe 的直出天空深度、多层对角空隙和纯蓝保护、NightCutoutProbe 224 项，真实 Runtime 数据见 BENCHMARKS.md。待 Gemini 独立复核，未合入主线。

## 2026-12-20 · 重建画面的夜间剪裁和远景可见性

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft bf4d8711020e01953bed13fa0eb13122ae79190e，发行配对 v0.1.1 的 7d2ba9f18415a6b518b9824a3b8faa79da0d96ac，公开 dxvk-remix d454fd0814f84cfd92390469da998732fea20c02（仅源码对照），Angelica 2.2.43 的 2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6，LWJGL3ify 3.0.42 的 9de770ffe669b1b3912ae7e972e9da3bc0ac8653。DH Forge17 preview8 RPLE biomes JAR SHA-256 为 AFCBA9CB1A0B54AF327DD10F7B6D3EEA7E4D0DA391B100BCD25F8C95DB3DAB1A。
- **Reference Files**　沿用上一节的 RemixRenderer.compositeHostOutput 与 MinecraftOpenGlGraphicsIntegration.textureOverlay.render。核对 dxvk-remix 的 src/dxvk/shaders/rtx/pass/composite/composite.comp.slang 中 applySkyContribution、src/d3d9/d3d9_swapchain.cpp 的 ResetWindowProc，renderer-core 的 RemixRendererSession.shutdown，LWJGL3ify 的 org/lwjglx/opengl/Display.destroy 与 MainThreadExec.runOnMainThread。核对实际 DH 包内 GlDhTerrainShaderProgram 设置 uFrameMod8、assets/distanthorizons/shaders/terrain/gl/vert.vert 的 TAAJitter 与 LodRenderer 的抗锯齿后处理。
- **Porting Strategy**　B 类保留上游显示网格颜色。E 类由 TerrainComposite.displayEdge、layeredCutout、drawSkyMissTiles 和 DistantScene.draw 提供 GTNH 的稳定覆盖。原生呈现退出时先释放 GL 资源，再经 MinecraftMixin 于 Display.destroy 后在主线程关闭 Runtime。普通故障清理与离屏生命周期不变。
- **Required Differences**　照明穹顶、可见星空和 DH 深度分别来自不同阶段。小图只判断附近是否有真实天空射线，颜色参照来自同帧显示网格。没有完整提交证据时保留 DH 深度匹配。上游能直接提供可见天空和统一覆盖时移除这些判断。若配对 Runtime 能在窗口销毁前稳定卸载，再移除分段退出。测试只证明退出顺序有效，未确认 DLL 内部崩溃的具体原因。
- **Tests**　参见 BENCHMARKS.md 本节、DistantSceneTest、GraphicsSettingsTest、RenderOwnershipProbe 和 NightCutoutProbe。待另一方审查，未合主线。

### 2026-12-20 · 夜间樱花与紫粉/冷灰树冠黑影修复

- **Upstream Reference**　沿用上一节 NVIDIA `rtx-remix-minecraft` `bf4d8711020e01953bed13fa0eb13122ae79190e`、发行配对 `v0.1.1`（`7d2ba9f18415a6b518b9824a3b8faa79da0d96ac` / `a00da12a`），以及 Biomes O' Plenty `2.1.0.2308`（`BlockBOPLeaves` `pinkcherry` / `jacaranda`）。
- **Reference Files**　`TerrainComposite.java#layeredCutout,coveredLod,discardTerrainPreview`、`SkyAtmosphere.java`、`tools/fixtures/RenderOwnershipProbe.java`。
- **Porting Strategy**　E 类宿主夜空合成收敛。`b51f609` 的 `layeredCutout` 以 `max(r,g)-b` 与 `v.b >= max(v.r,v.g)` 识别照明穹顶，会把 `B >= R > G` 的粉樱花/蓝花楹受光叶片及近中性月光灰表面误判为穹顶混色并压向局部暗枝像素；现改为 `skyDomeWeight` 按大气瑞利与夜云色序（`B > G > R` 且 `G` 位于 `R` 与 `B` 中段、要求最小蓝色超量与占比）同时约束目标像素与 `dome` 参考采样，保留跨层双层橡树叶隙搜索；同时将 `coveredLodStart` 改为 Java 字段并在 `discardTerrainPreview` 与 `draw` 中随 `keepLods && useLod` 同步复位。
- **Required Differences**　上游整帧输出无宿主星空与照明穹顶曝光分离；在统一可见夜空与主射线穹顶前，仅对符合大气青蓝光谱锥的叶隙混色做修正。若受光材质本身严格落在大气青蓝光谱锥内且紧邻天空与暗缝，仍有极低概率局部变暗。
- **Tests**　299 项 JVM 单测、RTX 5070 `RenderOwnershipProbe`（新增粉樱花、紫粉与中性冷灰树冠保护断言）、`NightCutoutProbe` 224 项，以及隔离实机樱花/蓝花楹 + 双层橡树树冠 A/B 对照通过。

## Angelica Pass 0 扩展对象（基于 ce55d85，未验证）

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft main `bf4d8711020e01953bed13fa0eb13122ae79190e`，`packman/remix-sdk.packman.xml` 配对 Runtime 2555bbc3。公开 dxvk-remix `7fea2a95b404c0b0637f27a44358bd08b38c80ac` 的 `src/dxvk/rtx_render/rtx_remix_api.cpp::remixapi_DrawInstance` 仅供对照。未更改 facade、JNI 或 Runtime。
- **Reference Files**　NVIDIA `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/entity/` 下的 RemixEntityPass.captureAndSubmit、RemixBlockEntityPass.capture/submit，以及 `renderer-core/src/com/nvidia/rtxremix/minecraft/entity/RemixEntitySubmitter.java` 的 submitEntity、对应的 RetainedEntityPartRegistryTest。按对象身份管理部件，采集与原生发布分离。
- **Porting Strategy**　B/C 类。GTNH `src/main/java/com/nvidia/rtxremix/gtnh/client/EarlyEntityProbe.java` 复用 WorldEntityCapture.captureEarlyPart 和 ChestScene.capture。Forge 1.7.10 的 `net/minecraft/client/renderer/entity/RendererLivingEntity.doRender`、RenderChicken.handleRotationFloat、RenderSheep.shouldRenderPass、ModelSheep2.setLivingAnimations 与 `renderer/tileentity/TileEntityChestRenderer.renderTileEntityAt` 提供实际动画和双箱原点。GTNewHorizons/Angelica 2.2.43 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6` 的 CeleritasWorldRenderer.dispatchTE、MixinTileEntityChestRenderer 与 VanillaModelMeshes.renderChest 分离双箱纹理缓存和开盖部件。
- **Required Differences**　官方在分派点采集，1.7.10 的实际回调晚于 Pass 0。提前求姿态仍须普通绘制比对，不能对任意模型复用。若改为整帧统一分派，应删除预测。E 类 BasicMachinePass 复用 GT5-Unofficial 5.09.54.265 `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5` 的 `src/main/java/gregtech/common/render/BaseMetaTileEntityRenderer.renderTileEntityAt` 分派条件与 `api/metatileentity/implementations/MTEHatch.getTexture` 活动/空闲表面。自定义 IMTERenderer 不合格，未知分派器回退。
- **Tests**　补充 EarlyEntityProbeTest 混合部件计数用例。按用户要求未编译、未运行 JVM、离屏或游戏验证。

## Angelica 实际分派范围和地形重复绘制（2026-12-21，基线 342ec81）

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft main `bf4d8711020e01953bed13fa0eb13122ae79190e`，历史版本 v0.1.1 `7d2ba9f18415a6b518b9824a3b8faa79da0d96ac`。实测配对为 minecraft-rtx2-2555bbc3、C API 0.19.0。NVIDIAGameWorks/dxvk-remix 公开源码 `7fea2a95b404c0b0637f27a44358bd08b38c80ac` 只用于核对调用边界。GTNewHorizons/Angelica 2.2.43 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6` 和 GTNewHorizons/GT5-Unofficial 5.09.54.265 `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。
- **Reference Files**　NVIDIA 的 `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/RemixRenderer.java`、同目录 `entity/RemixBlockEntityPass.capture` 和 `RemixEntityPass` 的补充采集，`renderer-core/src/com/nvidia/rtxremix/minecraft/entity/RemixEntitySubmitter.submitEntity/endFrame` 与 `terrain/ChunkManager.updateVisibleChunks`。v0.1.1 对应 `src/main/java/com/nvidia/rtxremix/minecraft/terrain/ChunkManager.java`。公开 Runtime 的 `src/dxvk/rtx_render/rtx_remix_api.cpp` 中 DrawInstance 和 Present 消费场景与输出，无法决定 Angelica 的方块实体是否绘制。
- **Reference Files**　Angelica 的 `src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/` 下 `AngelicaChunkBuilderMeshingTask` 的局部与全局分类、`CeleritasWorldRenderer.renderBlockEntities/renderSectionBlockEntities/collectGatedSectionBlockEntities/isTileEntityVisible/dispatchTE`、`rendering/TileEntityRenderBoundsRegistry` 和 `rendering/tesr/VanillaModelMeshes.renderChest`。另核对实际 Angelica JAR 的 `org.embeddedt.embeddium.impl.render.terrain.SimpleWorldRenderer.blockEntityIterator/renderBlockEntities`、`chunk.data.MinecraftBuiltRenderSectionData.generateBlockEntityIterator` 及 `viewport.Viewport.isBoxVisible` 字节码。Forge 1.7.10 的 `TileEntityRendererDispatcher.cacheActiveRenderInfo/renderTileEntity` 使用 lastTickPos 插值和严格小于的距离检验。GT 的 `src/main/java/gregtech/common/render/BaseMetaTileEntityRenderer.renderTileEntityAt`、`IMTERenderer`、`api/metatileentity/BaseMetaTileEntity.getMaxRenderDistanceSquared/getTexture`、`implementations/MTEBasicMachine.getTexture` 和 `MTEHatch.getTexture` 区分动态绘制与地形表面。
- **Porting Strategy**　B 类沿用已发布区段的所有者、世代及网格可用性检验，同一次查询区分未覆盖、仅不透明、含光学材质。C 类在 Angelica 的实际绘制列表上做一次保守筛选，结果供颜色背景和 Pass 0 共用。E 类复用已有 GT 通用渲染器检查，普通机器不占预测模型名额。没有按模组名、节点类型或距离常数新增例外。
- **Required Differences**　上游方块实体在分派时采集，1.7.10 需要在宿主地形之前判断。实测 11 个已加载灵气节点只有 5 个在绘制列表，另一次 4 个新舱室和总线已经在列表却未进入 loadedTileEntityList。沿用 Celeritas 迭代器的可见区段和全局条目，静态包围盒与整个区段均被宿主视锥排除时才按视野裁掉。动态、无限和未知边界不按视锥猜测。普通实体的采集、光源、反射和区段驻留策略保持原样。若将来统一分派时序，删除提前预测和宿主背景判断。保留提交后的独立校验和 GPU 条件回退，提交已消费但没有建立条件查询时恢复完整宿主绘制。
- **Tests**　`BlockEntityCandidatesTest`、`RendererSceneTest`、离屏 RenderOwnershipProbe 和 NightCutoutProbe，另见 [BENCHMARKS.md](BENCHMARKS.md) 的隔离实机记录。核心改动待另一方交叉审查。

## 大型 GTNH 基地帧率优化（2026-12-22，分支 `gemini/base-fps-optimization`，基线 `e5fb8a5`）

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft main `bf4d8711020e01953bed13fa0eb13122ae79190e`（配对 Runtime `2555bbc3` / C API `0.19.0`）；公开 `dxvk-remix` 选项语义 `rtx.pathMinBounces` / `rtx.pathMaxBounces` / `rtx.qualityDLSS`；GTNewHorizons/Angelica `2.2.43`（`ChunkRenderList`、`MinecraftBuiltRenderSectionData`）与 GT5-Unofficial `5.09.54.265`（`BaseMetaTileEntity`、`IMTERenderer`）。
- **Reference Files**　`BlockLights.java`、`TerrainScene.java`、`GraphicsSettings.java`、`GuiRemixGraphics.java`、`RemixSession.java`、`GeometryDepthMask.java`、`TerrainComposite.java`、`CeleritasTerrainCoverage.java`、`CeleritasTerrainDrawMixin.java`、`RemixClient.java`、`BlockEntityCandidates.java`、`BasicMachinePass.java`、`EarlyEntityProbe.java`、`AtlasAnimations.java`、`tools/fixtures/RenderOwnershipProbe.java`。
- **Porting Strategy**
  1. **同平面面光源合并与动态预算（C/E 类）**：在 `BlockLights.read` 中按 `(Emitter, orientation, plane, level, size, RGB)` 将同区块共面矩形面光（`GLOWSTONE_FACE`/`DECORATIVE_FACE`/`LAMP_FACE`，尺寸 `≥ 0.875`、排除小灯笼与 `MICROBLOCK_FACE`）贪心合并为最大矩形 `LightInfoRectEXT`，按面积比 `(du·dv·s²)/(W·H)` 严格保持总光通量不变，`gather` 对合并宽面改用矩形最近点距离；默认 `MAX_LIGHTS` 下调至 `384`（`MAX_LAMP_FACES=128`），在 `/rtx` 光照页新增独立于预设的 `BLOCK_LIGHT_LIMIT`（`128/256/384/512/768`）实时调节。可通过 `-Drtxremix.gtnh.mergeBlockLights=false` 关回旧逐格面光。
  2. **反弹下限与低档位解锁（B/C 类）**：移除 `RemixSession.applyGraphicsSettings` 对 `rtx.pathMinBounces` 的硬编码 `"3"`，改由 `GraphicsSettings.minIndirectBounces(maxBounces)` 按默认 `1`（`-Drtxremix.gtnh.minIndirectBounces` 可覆写，并钳位至 `[0, maxBounces]`）启用 Russian Roulette 提前终止；`INDIRECT_BOUNCES` 扩展至 `1/2/3/4/6/8`，`DLSS_MODE` 补齐 `0`（Ultra Performance / 超级性能）。
  3. **透明掩码降宽与无色玻璃缓存复用（E 类）**：`TerrainComposite` 已在纹理单元 17 绑定 `terrainPreviewDepth`，将 `visibleClearGlass` 与 `recoverGlassEdge` 的 `physical.b`/`nearby.b` 改为实时 `texelFetch(terrainPreviewDepth, ...).r`；`GeometryDepthMask` 移除 128 位 `GL_RGBA32F` 附件（统一为 64 位 `GL_RG32F`）与 `terrainPreview` 采样器，并将 `clearGlass` 几何列表纳入 `TranslucentMask` 静态缓存复用。
  4. **`COVERED_WITH_COLOR` 下只写深度透明层与实体（E 类）**：`TerrainComposite` 新增 `hasCoveredTerrainPreview`（`terrainPreview != UNVERIFIED`），供 `RemixSession.captureDeferredTranslucency`（在无 vanilla DH 渐变时）与 `wantsAngelicaEntityDepthOnly` 使用，避免大型基地有 TESR 触发 `keepBlockEntityBackground` 时整层透明玻璃和已捕获实体/箱子退回宿主全着色与全屏颜色拷贝。
  5. **零分配方块实体遍历与动态图集帧去重（C/E 类）**：`CeleritasTerrainCoverage.visitBlockEntities` 直接遍历 `getSectionsWithGlobalEntities()`（优先快速短路）与 `ChunkRenderList.sectionsWithEntitiesIterator()`，消除 `blockEntityIterator()` 每帧列表/迭代器分配；`tryAngelicaPass0` 先校验 `emptyTranslucency` / 实体上限与 DH 渐变条件，`checkBackground`-only 以 `modelLimit=0` 与 `MAX_INSPECT=512` 立即短路；`BasicMachinePass` 缓存 `Class<?>` 指针比对与 `MethodHandle`；`AtlasAnimations` 为每个图块引入 128 位像素指纹去重并复用离堆草稿缓冲区。
- **Required Differences**　上游 1.21.1 整帧直出无需宿主透明/实体只写深度与 `GeometryDepthMask`；GTNH 1.7.10 仍需宿主回退与混合合成，因此所有优化均保留原宿主检查点、遮挡与回退不变量。
- **Tests**　329/329 JVM 单测（新增 `BlockLightsTest`、`GraphicsSettingsTest`、`BlockEntityCandidatesTest`、`AtlasAnimationsTest` 共 5 项）、RTX 5070 离屏 `RenderOwnershipProbe`（含 `GL_RG32F` 无色玻璃掩码复用、`COVERED_WITH_COLOR` 只写深度透明合成、复用掩码实时读取 `terrainPreviewDepth`）及 `NightCutoutProbe`（224/224）全项 PASS。实机大型基地帧率对照待用户验证。

## 2026-12-22 · Angelica 区块覆盖表复用

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `9ead8c2b959d5f12287f2120dc237d29a19b179f`（相对配对源码 `bf4d8711020e01953bed13fa0eb13122ae79190e` 只改安装器和测试），发布 Runtime `2555bbc3` / API 0.19.0。公开 NVIDIAGameWorks/dxvk-remix `a437ee8c763e95442150ef28d39077a7bd6b866a`，GTNewHorizons/Angelica 2.2.43 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial 5.09.54.265 `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。
- **Reference Files** 上游 `renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/ChunkManager.java#draw`、`versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/RemixRenderer.java#submitFrame,presentHostFrame`、`gl/GlInterop.java#waitForVk,signalDone`。公开 Runtime `documentation/GpuResidentScene.md`、`src/dxvk/rtx_render/rtx_remix_api.cpp#remixapi_DrawInstance,remixapi_Present`。Angelica `src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer.java#drawChunkLayer`。
- **Porting Strategy** E 类兼容。保留官方驻留场景、提交和同步。1.21.1 整帧呈现没有 1.7.10 用于判定宿主颜色归属的列位图。只在已有 `TerrainComposite.setSectionColorCoverage` 写入点按内容去重。
- **Required Differences** `RemixSession.collectSectionColorCoverage` 每帧仍检查版本与可见性。表含就绪和待上传两套位，原地复用，按对象或相机缓存会漏掉异步发布。每个合成器持有最后一次上传的 64 KiB 副本，逐字相等时跳过写入，仍更新视点与网格原点。未来取消混合归属表时一并移除。
- **Tests** 329 项 JVM 测试、RTX 5070 `RenderOwnershipProbe`（含相同位图重定位、待上传转就绪与复用）、`NightCutoutProbe` 224 项。游戏测量条件见 BENCHMARKS。

### 主光线查询的执行阶段

- **Upstream Reference** 同上。**Reference Files** 公开 Runtime `src/dxvk/rtx_render/rtx_options.cpp#updateRaytraceModePresets`、`rtx_options.h` 与 `rtx_pathtracer_gbuffer.{h,cpp}`。配对 Java `RemixAPI.getConfigVariableResolved/setConfigVariable`。实测 2555bbc3 日志确认 0 是 Ray Query (CS)，1 是 Ray Query (RGS)，2 为 Trace Ray。
- **Porting Strategy** B 类，使用 Runtime 原有 G-buffer 查询，不替换着色算法。**Required Differences** 仅在实测桌面 RTX 5070 自动配置且当前为 0 时请求 1。其他设备沿用上游，显式环境变量和自定义光追模式优先。**Tests** 331 项 JVM，隔离 GTNH 压力和森林路线见 BENCHMARKS。


## 2026-12-26 · P0-1 区段灯光可达性

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `9ead8c2b959d5f12287f2120dc237d29a19b179f` 与 main `aca09afafe4e779d940c80fcac97d4b5daa51996` 的相关地形逻辑一致。配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`，2555bbc3 / 0.19.0。公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。隔离 GTNH 2.9.0 使用 Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6` 和 GT5 `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。
- **Reference Files** NVIDIA renderer-core/src/com/nvidia/rtxremix/minecraft 下 terrain/ChunkManager.draw、TerrainState.ensureReachabilityOnce、localFloodFill、isSectionReachableForLights、TerrainLight.shouldDraw / thresholdFor、light/LightPowerPolicy、LightShape 与对应测试。1.21.1 light/LightPower.torchReference。Angelica MixinRenderGlobal.markBlocksForUpdate、DebugWorldChanges.touch。
- **Porting Strategy** A 类照搬功率策略、形状和测试，仅改包名。B 类将上游功率距离比、1.5 倍迟滞及局部位图洪泛适配到 GTNH 按需选择，实际灯面面积乘以合并后辐亮度。E 类保留配额与宿主发布/撤销时机。
- **Required Differences** 1.7.10 宿主无完整列连通图，只有随驻留网格发布的方块快照。分片遍历精确体素，只有闭合结果才排除普通灯。队列溢出、触及未知区段、相机在实心体内或重建未完成时保留。网格、机器指示灯和原有区域配额不受连通性限制。已有闭合区域不因无关上传而失效。近 48 格跳过功率门槛。后续有完整场景列信息时收敛至上游。
- **Tests** 382 项 JVM，RTX 5070 两组离屏探针和独立进程对照见 BENCHMARKS。Antigravity 交叉审查指出全局 pending 导致重选、同值对象重建破坏迟滞，已按发布边界和内容相等修正。模组实心墙、临界区段和开门瞬时跳变仍需验证。

## 2026-12-26 · P0-2 Runtime 设置读回

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `9ead8c2b959d5f12287f2120dc237d29a19b179f`、main `aca09afafe4e779d940c80fcac97d4b5daa51996`，配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`。公开 NVIDIAGameWorks/dxvk-remix `a437ee8c763e95442150ef28d39077a7bd6b866a`、`98b84ec85ecafc8a75d63e85e855987f5b078c0c`。
- **Reference Files** packaging/rtx.conf、rtxremix-java/src/com/nvidia/rtxremix/RemixAPI.java#getConfigVariableResolved / setConfigVariable、native/remixbridge.cpp 和 native/include/remix_c.h。公开 src/dxvk/rtx_render/rtx_options.cpp#updateRaytraceModePresets、rtx_options.h 及 rtx_option_layer.cpp#resolveConfigPaths、rtx_option_constants.h。
- **Porting Strategy** B 类原样调用配对 0.19.0。E 类启动适配仅用于显式实验。公开实现的 Auto 会延后写三个阶段，配对版在实际启动后覆盖了原请求。等队列清空并完成合成，改一次再读回，后续不对抗用户配置。等 Runtime 可在同一事务保证预设与选项顺序时移除。
- **Required Differences** 未知选项单独标记，报告区分原生接口解析值和配置声明。没有新增 JNI 或降低采样。用户设定、配置重定向和非自动模式优先。
- **Tests** RayQueryModeTest 覆盖启动顺序、错误恢复、手动配置、未知选项。实机与限制见 BENCHMARKS 中 P0-2。

## 2026-12-26 · P0-3 第一批混合帧所有权

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `aca09afafe4e779d940c80fcac97d4b5daa51996`、`9ead8c2b959d5f12287f2120dc237d29a19b179f`、配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`。NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`、GTNewHorizons/GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。
- **Reference Files** 上游 1.21.1 minecraft/mixin/WorldRendererMixin.java 的地形与 blockentities 分派，minecraft/RemixRenderer.java#renderAndSubmitFrame、submitFrame、presentHostFrame。公开 Runtime rtx_remix_api.cpp#remixapi_Present。Angelica CeleritasWorldRenderer.drawChunkLayer 与区段/全局方块实体列表，GT 基础机器分派沿用 BasicMachinePass 已审查的白名单。
- **Porting Strategy** B 类保留提交顺序与 Present。E 类处理宿主后续绘制仍依赖原深度的差异。纯色输出时，借用当帧深度，建立仅挂颜色的临时绘制目标。采样器沿用深度副本的 nearest/clamp。原深度不挂在正在写的目标上，不依赖有邻域采样风险的原地读写。
- **Required Differences** 宿主先画地形，再分派实体、透明与晚期叠层。保留两个时间点的 RGB 和深度验证，手部、天气与深度写入继续保留快照。精确匹配的地形像素提前结束，物理透明只处理有对应表面的像素。未知 TESR 仍保留宿主背景。只扩大检查上限，不扩大模型信任范围。若宿主能像上游直接提交全部层，可以移除此桥。
- **Tests** BlockEntityCandidatesTest、FramePathStatsTest、RenderOwnershipProbe 的 RG32F 透明玻璃与未采集实体遮挡、GL 目标和采样器恢复、NightCutoutProbe。实机范围与未测项见 BENCHMARKS。

## 2026-12-27 · P0-3 缓存箱子与地形背景

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft main `aca09afafe4e779d940c80fcac97d4b5daa51996`、基线 `9ead8c2b959d5f12287f2120dc237d29a19b179f`、发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3）。公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica 2.2.43、46、53 分别为 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`、`996fb54cb05e256ea6039f4e2c8457a221a179b7`、`dc59b57c7d7c4754f143da9f02713de65c066972`。GTNewHorizons/GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`、5.09.54.279 `ce34dd2936a93ef72e6e333b15e5cbf5508215d8`，另核对实机 5.09.54.265 字节码。
- **Reference Files** 上游 1.21.1 的 minecraft/mixin/WorldRendererMixin.java 区段和全局 blockentities、minecraft/RemixRenderer.java#renderAndSubmitFrame、submitFrame，公开 src/dxvk/rtx_render/rtx_remix_api.cpp#remixapi_Present。Angelica 的 tesr/MixinTileEntityChestRenderer、MixinTileEntityEnderChestRenderer、VanillaModelMeshes.renderChest、TesrMaterial 在上述三版的对应文件逐个相同。GT 的 gregtech/common/render/BaseMetaTileEntityRenderer.renderTileEntityAt 仅调用 IMTERenderer。
- **Porting Strategy** B 类沿用上游实体提交顺序，E 类在 Angelica 地形绘制之前复用一次方块实体列表遍历。已知不透明的晚期模型可以不依赖地形颜色，但仍需经过常规分派、采集和绘制。提前提交仍需保存候选模型且受数量限制。仅判断背景时才扩大 GT 通用分派器范围。
- **Required Differences** 1.7.10 的透明与方块实体在宿主上分时绘制。地形和箱子同时只写深度会让被清玻璃拒绝的像素露出底色。保留模型自身颜色，沿用 GeometryDepthMask 已提交形状及原深度容差，在两次宿主检查点均通过时允许折射射线偏离箱子。未新增 GPU 回读。宿主不再需要晚期合成时可移除这一适配。
- **Tests** BlockEntityCandidatesTest、TileBackgroundTest、RenderOwnershipProbe 的 RG32F 玻璃模型匹配、深度错位、叠层和前景射线，NightCutoutProbe。实机范围见 BENCHMARKS。

## 2026-12-27 · P0-3 光学所有权分离、整帧直出与告示牌局部回退（`gemini/p0-optics-ownership`）

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft main `aca09afafe4e779d940c80fcac97d4b5daa51996`、移植基线 `9ead8c2b959d5f12287f2120dc237d29a19b179f`、发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime `2555bbc3` / C API `0.19.0`）。公开 NVIDIAGameWorks/dxvk-remix `d454fd08`。GTNewHorizons/Angelica 2.2.43 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`（并核对 2.2.53 `MixinTileEntitySignRenderer`）。GTNewHorizons/GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`（`BaseMetaTileEntityRenderer` 仅委派 `IMTERenderer`）。
- **Reference Files** 上游 1.21.1 `WorldRendererMixin#rtxremix$skipVanillaTerrainLayer`、`RemixRenderer#submitFrame,presentHostFrame`、`MinecraftOpenGlGraphicsIntegration#compositeOutput`、`TextureOverlay`、`ChunkManager`、`RemixBlockEntityPass`。本地 `ChunkManager.sectionOwnership`、`TerrainScene.sectionOwnership`、`CeleritasTerrainCoverage.translucentDraw`、`CeleritasTerrainDrawMixin`、`BasicMachinePass`、`EarlyEntityProbe`、`BlockEntityCandidates`、`DirectFrameProof`、`TerrainComposite`、`GeometryDepthMask`、`RemixSession`、`RemixClient`、`FramePathStats`。
- **Porting Strategy** B 类保留上游整帧提交、透明直出与原生呈现顺序；E 类为 1.7.10 Angelica/Celeritas 构建与同帧宿主叠层保留 GPU 验证和条件回退。
  1. `74cf066`：分离 `SectionOwnership`（`INCOMPLETE`/`OPAQUE_ONLY`/`OWNED_OPTICS`/`HOST_OPTICS`），允许完整覆盖且无回退的透明几何（清玻璃/染色玻璃/水）进入 Early Pass 0，并把 Pass 1 挂到 `drawPass0Fallback`（`GL_QUERY_WAIT_INVERTED`）；修复 `EarlyEntityProbe` 学习帧材质层失配、视锥外箱子中止探测、转头子集校验、`loadedTileEntityList` 误触发及 GT 已审计通用分派器在 Pass 0 的分类。
  2. `a35d6ae`：扩展 `DirectFrameProof` 与 `TerrainComposite` 的 Late `DIRECT_IF_COVERED` 分支，在 DH 开启、夜间、学习帧等场景下对已提交模型（`shapeDepth`）和无回退光学层（`waterMask`）进行逐像素 GPU 校验，同时保持 `ReadOnlyHostDepth`（`borrowedDepth`）与水体散射一致。
  3. `134cd69`：新增 `BlockEntityCandidates.Kind.HOST_OPAQUE`，将原版站立/墙面告示牌从“强制整层地形全彩”收窄为局部宿主绘制（同时在 `RemixClient.beginWorldEntityRender` 排除含文本告示牌，防止 Angelica 2.2.53 将木板写入 `shapeDepth` 覆盖文字）；调整 `GeometryDepthMask.renderShapes` 缓存检查顺序避免移动帧冗余 GL 状态查询。
  4. `e080336`：修复实机 `p0-on2` 发现的 `RemixSession.hasTranslucentGeometry()` 在 `submittingPass0 && pass0OwnedOptics` 启用水体后仍返回 `true` 导致 `keepHostDepth=true` 拒掉 Pass 0 的缺陷；保留 `frameHasHostOpaqueTiles` 跨 `earlyProbe.finish()` 避免告示牌帧冗余 `DirectFrameProof` 派发。
- **Required Differences** 保留所有 GPU 覆盖证明与同帧宿主回退；`TileEntitySign` 仅释放背景而不暂存至 Pass 0；未知 TESR（如 `TileExtendedNode`）、自定义 `IMTERenderer`、降水、水下与 `translucentFallback` 仍走混合或宿主路径。待 1.7.10 宿主彻底交出透明与方块实体绘制后移除。
- **Rollback Switches** `-Drtxremix.gtnh.pass0OwnedOptics=false`、`-Drtxremix.gtnh.pass0KnownGtDispatcher=false`、`-Drtxremix.gtnh.directOwnedOptics=false`、`-Drtxremix.gtnh.hostOpaqueTileBackground=false`。
- **Tests** 401/401 JVM 单测（0 失败）、RTX 5070 `RenderOwnershipProbe`（新增 Pass 1 条件回退、模型/光学整帧直出及水体散射、告示牌局部回退且玻璃后箱子保持 RTX）、`NightCutoutProbe`（224/224），以及隔离 RTX 5070 实机 `p0-on3` / `p0-off` / `p0-dh-on`（见 BENCHMARKS）。

## 2026-12-27 · P0-3 校验统计复核

- **Upstream Reference** 沿用上一节 NVIDIA Minecraft `aca09afafe4e779d940c80fcac97d4b5daa51996`、配对 `bf4d8711020e01953bed13fa0eb13122ae79190e` 和 Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。
- **Reference Files** RemixRenderer.submitFrame、TextureOverlay，GTNH DirectFrameProof.check、TerrainComposite.drawPass0Fallback、FramePathStats。
- **Porting Strategy / Required Differences** E 类，仅诊断 GTNH 条件回退。上游整帧提交没有这里的两字校验结果。复用着色器结果与已有内存屏障，复制八字节后用零超时栅栏检查，不改呈现决策。移除宿主条件回退时一起移除。
- **Tests** RenderOwnershipProbe 对照已提交箱子与禁止的颜色变化，验证异步读数。

## 2026-12-27 · Pass 0 实际绘制抽样

- **Upstream Reference** NVIDIA rtx-remix-minecraft `aca09afafe4e779d940c80fcac97d4b5daa51996`、`bf4d8711020e01953bed13fa0eb13122ae79190e`，Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。
- **Reference Files** 1.21.1 的 WorldRendererMixin.rtxremix$skipVanillaTerrainLayer、gl/MinecraftOpenGlGraphicsIntegration.compositeOutput，GTNH TerrainComposite.drawPass0、drawPass0Fallback。
- **Porting Strategy / Required Differences** E 类。上游直接跳过被接管的地形层，GTNH 需要对宿主绘制附加 GPU 条件。即使计算着色器认可全帧，全是天空时仍可能没有片段写入。仅在统计模式下交替使用普通与抽样查询，结果就绪后统计，复用已有绘制，查询状态不参与下一帧决策。无需条件回退后移除。
- **Tests** FramePathStatsTest、RenderOwnershipProbe 的连续通过、拒绝、状态重置与恢复，NightCutoutProbe。

## 2026-12-27 · 后期合成按区域保留已验证的 RTX 颜色

- **Upstream Reference** NVIDIA rtx-remix-minecraft `aca09afafe4e779d940c80fcac97d4b5daa51996`，配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`，C API 0.19.0、Runtime 2555bbc3。Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。
- **Reference Files** 1.21.1 的 WorldRendererMixin.rtxremix$skipVanillaTerrainLayer、gl/MinecraftOpenGlGraphicsIntegration.compositeOutput、RemixRenderer.submitFrame。公开 dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c` 的 src/dxvk/rtx_render/rtx_remix_api.cpp 用于核对 Present 边界。
- **Porting Strategy** B 类沿用已接管场景输出 RTX 颜色、随后处理宿主层的顺序。E 类在 GTNH DirectFrameProof.check 与 TerrainComposite 的现有全屏绘制内完成分区选择。未改原生接口、Present 或提交次数。
- **Required Differences** 1.7.10 的 Pass 1 及未覆盖模型仍会写入宿主帧缓冲。opt2 中约 162/14,400 组发生局部变化，旧路径为此重算整屏混合。只在后期保留宿主深度、已具备模型或光学层校验时使用局部结果。移除晚期宿主混合需求时一并删除。遇到无效 RTX 输出仍全局拒绝。
- **Tests** FramePathStatsTest、RenderOwnershipProbe、NightCutoutProbe、[DH 实测 opt3dh](BENCHMARKS.md)。

### 2026-12-27 · 窗口提交失败测试

- **Upstream Reference / Reference Files** 沿用上节配对。对照 RemixRenderer.submitFrame 和公开 rtx_remix_api.cpp 的 Present 边界。
- **Porting Strategy / Required Differences** E 类测试，GTNH 的后续 HUD 和窗口复制需要明确已获取与未完成提交的区别。未改生产代码。
- **Tests** RendererFrameCoordinatorTest、RemixFrameStateTest、[opt4 隔离故障模拟](BENCHMARKS.md)。

### 2026-12-27 · 已知宿主告示牌与后期模型遮挡

- **Upstream Reference** NVIDIA rtx-remix-minecraft `aca09afafe4e779d940c80fcac97d4b5daa51996`、配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`、Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`。
- **Reference Files** 1.21.1 WorldRendererMixin、RemixRenderer.submitFrame、gl/MinecraftOpenGlGraphicsIntegration.compositeOutput，GTNH EarlyEntityProbe.stockSign、RemixSession.compositeOpaque、TerrainComposite.draw。
- **Porting Strategy** B 类保留宿主叠层。E 类仅对已分类为原版告示牌的后期场景允许未改动区域直出。
- **Required Differences** 1.7.10 宿主绘制板面与文字。opt4 一块牌子就使整个画面混合。光学层之前的模型颜色或深度变化在严格模式下均拒绝该组，不能借用其他已提交模型的深度放行。原生深度播种、未知光学层、天气及未完成覆盖保持原限制。告示牌可完整提交时移除此特殊处理。
- **Tests** RenderOwnershipProbe 与 [opt5 / opt6 同帧对照](BENCHMARKS.md)。

## 2026-12-27 · 手物绘制后的只读深度

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `aca09afafe4e779d940c80fcac97d4b5daa51996`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3 / C API 0.19.0），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。
- **Reference Files** 1.21.1 minecraft/entity/RemixFirstPersonPass.submitPending、RemixRenderer.renderAndSubmitFrame 和 compositeHostOutput、gl/MinecraftOpenGlGraphicsIntegration.compositeOutput。公开 Runtime 的 src/dxvk/rtx_render/rtx_remix_api.cpp#remixapi_Present，Angelica CeleritasWorldRenderer.drawChunkLayer 和 renderBlockEntities。本地 RemixSession.afterForgeHand、afterFirstPersonItem、TerrainComposite.checkpointBeforeHand 和 draw。
- **Porting Strategy** B 类保留上游提交与后续宿主绘制顺序，E 类沿用 ReadOnlyHostDepth 的纯颜色 FBO。只在当前深度已经代表手物时用纹理单元 9 读取它。原世界深度仍由单元 2 读取。
- **Required Differences** Forge 手部在世界深度清除之后绘制。即使宿主 RGB 未变，手部也需要独立遮挡。此前保存了世界深度，又在颜色合成前复制整张手物深度。无需深度写入且附件可安全采样时只读当前附件。若完全由上游方式提交手物、无需恢复宿主遮挡，则移除此桥。
- **Tests** FramePathStatsTest、RenderOwnershipProbe 第一人称与 DLSS 用例、NightCutoutProbe。

## 2026-12-27 · 灯光连通性增量失效

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `aca09afafe4e779d940c80fcac97d4b5daa51996`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3 / C API 0.19.0），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。
- **Reference Files** NVIDIA renderer-core/src/com/nvidia/rtxremix/minecraft/terrain 下 TerrainState.addSection、ensureReachabilityOnce、ensureReachability、localFloodFill，ChunkManager.draw、TerrainLight.shouldDraw。GTNH TerrainScene.sectionChanged、BlockLights.beginFrame 与 canReach、LightReachability.replace。原实现见 980f755。
- **Porting Strategy** B 类沿用上游区分连通性变化与普通区段变化的策略。上游有列和六面连通掩码，当前按 GTNH 已发布网格的精确体素判断。原有 4096 位访问表同时记录空气和实际接触的实心边界。只有访问过且非实心的位置能复用相机种子。
- **Required Differences** E 类记录闭合区域外查询过的发光位置。远处区段由未知变为空气时，灯的保守保留条件变化，但房间本身没有改变。此时只重新选灯。墙后其他改动不再触发临时全放行。边界变化、卸载和不确定连通性继续保守处理。后续有完整上游列数据时可替换。
- **Tests** LightReachabilityTest 的两个旧版本失败用例、400 步独立洪泛对照、BlockLightsTest 对连续待上传场景的保留检查。

## 2026-12-27 · 发光位置和近距离选灯稳定性

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `aca09afafe4e779d940c80fcac97d4b5daa51996`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3 / C API 0.19.0），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。
- **Reference Files** NVIDIA renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/TerrainLight.shouldDraw、thresholdFor 和 ChunkManager.draw，GTNH BlockLights.gather、describe 和 Selection.chooseOrdinary。
- **Porting Strategy** B 类使用提交位置计算功率距离比，球形光的三个坐标函数与原生提交共用。E 类在可达性选项开启时把 GTNH 现有的远灯排序保留系数 0.925 也用于 48 格以内已选中灯的距离平方。只用于排序，不跨过本地配额边界，不修改上游功率阈值或照度。
- **Required Differences** 1.7.10 火把和小方块发光点偏离方块中心。GTNH 另有近灯与区域配额，达到硬预算时仅用功率滞回无法稳定近处等距候选。无本地配额限制时可删除排序补偿。
- **Tests** BlockLightsTest 校验火把两侧的阈值、六个方向及负坐标移位、128 名额下的机位微动和大幅移动。

## 2026-12-27 · 大量缓存箱子的后期绘制

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `aca09afafe4e779d940c80fcac97d4b5daa51996`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3 / C API 0.19.0），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。
- **Reference Files** 上游 1.21.1 minecraft/mixin/WorldRendererMixin.rtxremix$iterateBlockEntityChunks，Angelica rendering/celeritas/CeleritasWorldRenderer.renderBlockEntities、rendering/tesr/VanillaModelMeshes.renderChest、MixinTileEntityChestRenderer.angelica$cachedRenderAll。GTNH EarlyEntityProbe.inspectTiles、BlockEntityCandidates.collect、ChestScene.capture、RemixSession.tryAngelicaPass0。
- **Porting Strategy** B 类继续以实际分派列表为准。E 类区分“能提前提交整个列表”与“能省略地形背景颜色”。缓存的原版箱子超过 128 个时丢弃预暂存的列表，保留后期逐个绘制，继续检查未知对象。
- **Required Differences** 上游无 GTNH 的双阶段模型预算。上限前的部分列表不能代表整个仓库。仅允许已识别的不透明层释放地形颜色，后期对超限列表按宿主变化严格回退，避免对未捕获模型借用别的模型深度。移除两阶段暂存时取消该分支。
- **Tests** TileBackgroundTest、BlockEntityCandidatesTest、RenderOwnershipProbe、NightCutoutProbe。

## 2026-12-27 · Angelica 半透明列表与多次绘制

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `aca09afafe4e779d940c80fcac97d4b5daa51996`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3 / C API 0.19.0），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。
- **Reference Files** 上游 1.21.1 minecraft/mixin/WorldRendererMixin.rtxremix$skipVanillaTerrainLayer、RemixRenderer.submitFrame、gl/MinecraftOpenGlGraphicsIntegration.compositeOutput，公开 src/dxvk/rtx_render/rtx_remix_api.cpp 的 remixapi_Present。Angelica rendering/celeritas/CeleritasWorldRenderer.drawChunkLayer。GTNH CeleritasSectionVersionMixin.remixGtnh$build、CeleritasTerrainCoverage.visitTranslucent、RemixSession.earlyBlocker / drawAngelicaTranslucency / captureDeferredTranslucency、ChunkManager.translucentAssets、TerrainComposite 的前后色深核对。
- **Porting Strategy** B 类保留上游覆盖后省去宿主层的顺序。E 类以宿主可见列表作证，提前快照与后期快照独立借用。Pass 1 重读当前序列，用区块实例、坐标和版本逐项比对。实际空层无需绘制，接口不支持或异常保留宿主。
- **Required Differences** 上游没有 1.7.10 的 Pass 0 预测与 Angelica 后续绘制分离问题，Present 也不提供区块生命周期。旧 List.equals 允许相等但不同的 owner，第二次绘制还可能继承第一次的直出许可。多次写入撤销直出，保留首轮色深证据仅用于逐像素混合。全量接管且无需后续宿主层时可去掉两次访问和快照。
- **Tests** TranslucentDrawListTest、TranslucentDrawAllocationProbe、RenderOwnershipProbe 叠层玻璃后续 RGB 或深度单独改变，NightCutoutProbe。未启动 Minecraft，发行运行时和实际世界留验。

## 2026-12-27 · 混合透明材质旁的不透明区域直出实验

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `aca09afafe4e779d940c80fcac97d4b5daa51996`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3 / C API 0.19.0），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。
- **Reference Files** 上游 1.21.1 minecraft/mixin/WorldRendererMixin.rtxremix$skipVanillaTerrainLayer、RemixRenderer.submitFrame、gl/MinecraftOpenGlGraphicsIntegration.compositeOutput，公开 Runtime src/dxvk/rtx_render/rtx_remix_api.cpp 的 remixapi_Present。Angelica rendering/celeritas/CeleritasWorldRenderer.drawChunkLayer。GTNH ChunkManager.sectionOwnership / translucentAssets、RemixSession.publishTerrain / prepareDeferredTranslucentComposite / compositeOpaque、GeometryDepthMask.renderPhysicalTranslucency / renderTranslucentFallback、DirectFrameProof.changedHostLayer、TerrainComposite.draw。
- **Porting Strategy** B 类沿用覆盖后交付 RTX 颜色的顺序。E 类只扩展已有 16×16 区域判断。宿主材质继续绘制颜色，复用现有两套遮罩及色深快照，不追加几何绘制、全屏复制或同步查询。新的 mixedOpticsRegions 默认关闭。
- **Required Differences** 上游取消受支持的整层，旧版透明层同时包含物理玻璃、水和只能由宿主绘制的材质。一个完整的宿主回退网格曾使整帧不能尝试直出。Present 无法区分画面内这些对象。新分支只允许遮罩外且每个检查点不变的不透明区域，仍保留原着色器混合路径。风险为遮罩边界、额外 GPU 采样与 DLSS 邻域。全部材质由同一渲染器接管或测量无收益时可移除此分支。
- **Tests** RendererSceneTest 复核完整宿主网格、过期版本、错误 owner、未完成或禁用的尾项。TranslucentDrawListTest、FramePathStatsTest 复核多次绘制及延迟采样。RenderOwnershipProbe.verifyMixedOpticsRegions 在 RTX 5070 离屏覆盖 12 种输入。尚无真实 Runtime 帧时间结论。

## 2026-12-27 · P0-1 开放空间旁的封闭机房

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `475e39a214c7e6f1c2e05b911d9084082b864f48`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3 / C API 0.19.0），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。 相对上轮 aca09af 的改动集中于图集和日语翻译，相关灯光文件无变化。
- **Reference Files** NVIDIA renderer-core/src/com/nvidia/rtxremix/minecraft/terrain 下 ChunkManager.draw、TerrainState.ensureReachabilityOnce、localFloodFill、isSectionReachableHybrid、TerrainLight.shouldDraw / thresholdFor。Angelica mixins/early/celeritas/terrain/MixinRenderGlobal.markBlocksForUpdate。GTNH TerrainScene.sectionChanged / drawPrepared、BlockLights.beginFrame / gather / canReach、LightReachability.replace / ensureReachabilityOnce。
- **Porting Strategy** B 类用上游六邻域连通和每帧分片方式。相机洪泛到达未知边界时，相机本身必然能到达所在区段的面。对实际查询过的区段从六个面所有空气格反向洪泛，排除完全封闭在单个区段内的灯位。
- **Required Differences** E 类宿主无法区分空区段与未发布区段，原路径碰到未知边界后所有已知密室也放行。只用已发布的实心掩码做局部证明，跨区段灯、实心灯位、缺失区段、队列未完成和相机位置不明均保留。复用已释放的相机队列，单帧最多处理两个区段。宿主能提供完整列连通数据后可移除局部补充。仅作用于 reachableLights 实验路径。
- **Tests** LightReachabilityTest 和 BlockLightsTest 在原路径先复现两项失败。修复后覆盖开门、室内外移动、卸载与换代、负坐标、受限帧预算、合并灯面和 606 个灯位。429 项 JVM 和 RTX 5070 离屏探针通过。

## 2026-12-27 · P0-2 预设更新与合成器实际超分模式

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `475e39a214c7e6f1c2e05b911d9084082b864f48`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3 / C API 0.19.0），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。
- **Reference Files** 上游 packaging/rtx.conf、1.21.1 minecraft/RemixRenderer.submitFrame、配对 rtxremix-java/src/com/nvidia/rtxremix/RemixAPI.getConfigVariableResolved、native/remixbridge.cpp、native/include/remix_c.h。公开 src/dxvk/rtx_render 下 rtx_options.cpp 的 updateGraphicsPresets / resetUpscaler / updateRaytraceModePresets、rtx_options.h、rtx_rtxdi_rayquery.h、rtx_sparse_rendering.h、rtx_option_layer.cpp 的 resolveConfigPaths 与 rtx_option_constants.h。GTNH RemixSession.applyGraphicsSettings / acquireInterop / graphicsStatus、TerrainComposite.reconstruction。
- **Porting Strategy** B 类继续通过配对 C API 0.19.0 获取解析值。E 类在收到提交后图像时做有限次超分复核。状态命令单次读取 29 项，控制台与聊天共用读值。报告另列本地声明与环境变量名，不推定覆盖顺序。
- **Required Differences** API 明确说明设置可能在稍后的渲染帧才生效，多项读值不保证原子性。旧版按请求值切换边缘恢复，后续预设覆盖可能一直未反映到合成器。配对版无按图像附带的执行模式，采用有限窗口，若将来能随帧获得实际模式则可移除。公开源码仅用于对照，不能代表 2555bbc3 已启用所有同名功能。
- **Tests** ResolvedUpscalerTest、RuntimeSamplingTest、RayQueryModeTest、GraphicsSettingsTest，重混淆包回放已有 43 份日志。435 项 JVM 和离屏通过。无本轮实机证据。

## 2026-12-27 · P0-3 静止区段深度重放

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `475e39a214c7e6f1c2e05b911d9084082b864f48`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3 / C API 0.19.0），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。
- **Reference Files** 1.21.1 `mixin/WorldRendererMixin.java` 地形层跳过条件、`RemixRenderer.submitFrame`、`gl/MinecraftOpenGlGraphicsIntegration.compositeOutput`，dxvk-remix `src/dxvk/rtx_render/rtx_remix_api.cpp` 的 `remixapi_Present`。Angelica `early/celeritas/terrain/MixinRenderGlobal.markBlocksForUpdate` 调度重建。本地 `SectionDepthBuffers.Page.write` 每次写入生成新 DepthGeometry，`SceneCamera.rasterOffset` 使用 renderX/Y/Z。
- **Porting Strategy** B 类沿用提交及合成顺序。E 类沿用 GTNH 的 GeometryDepthMask、ShapeBatch 和水面缓存，抽出共用 SectionMask，加入树叶及机器与动态部件合绘的判定。
- **Required Differences** 上游跳过已接管的地形，Present 无法识别 1.7.10 的 Forge 机器和叶片重放缓冲。只复用同一遮罩实例，上帧投影、相机偏移、网格身份、扩边、尺寸和模型完全一致且 GL 状态受支持时生效。重载、换世界清除引用。将来若 Forge 获得与主深度等价的原生遮挡，移除对应遮罩及其复用。若网格改为原位修改，必须增加代际或停用复用。
- **Tests** 435 项 JVM、5070 离屏核心与兼容上下文、两组单开关和 224 项夜间对照。旧 JAR 在静止叶片生成 2 个图元，启用点阵的首版误命中也由测试捕获。实际 Forge 场景与 Runtime 帧时间待验。

## 2026-12-27 · P0-3 普通不透明地形的局部宿主变化

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `475e39a214c7e6f1c2e05b911d9084082b864f48`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3 / C API 0.19.0），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。
- **Reference Files** 1.21.1 `mixin/WorldRendererMixin.java` 的地形层开关、`RemixRenderer.submitFrame`、`gl/MinecraftOpenGlGraphicsIntegration.compositeOutput`，dxvk-remix `src/dxvk/rtx_render/rtx_remix_api.cpp` 的 `remixapi_Present`。Angelica `early/celeritas/terrain/MixinRenderGlobal.java` 及本地 `RemixSession.compositeOpaque`、`TerrainComposite.draw`、`DirectFrameProof.changedHostLayer`。
- **Porting Strategy** B 类保留原生输出与宿主后续图层。E 类复用已有的区域证明和晚期快照。上游全屏覆盖与 Present 无法分辨 GTNH 同一帧内的局部宿主写入。
- **Required Differences** 旧的普通 DLSS 地形候选遇到一处局部叠加就整帧退出。实验只在区域模式、完整只写深度地形、无延迟透明层且无需写目标深度时增加普通候选。任一阶段 RGB 或深度变化保留相应组，输入失效或进度不完整仍全局否决。若宿主叠层完全延后或实机对照无收益，移除普通候选开关及条件。现有严格区域模式同样核对中间快照。
- **Tests** 435 项 JVM，5070 旧包先复现 0 个区域样本，新包九种离屏情形、混合光学和借用深度的切换对照、夜间 224 项。独立 GPU 时间见 BENCHMARKS。未运行 Minecraft。

## 2026-12-27 · P0-3 普通地形的 GPU 决策归属

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `475e39a214c7e6f1c2e05b911d9084082b864f48`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3 / C API 0.19.0），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。
- **Reference Files** 1.21.1 `RemixRenderer.submitFrame`、`gl/MinecraftOpenGlGraphicsIntegration.compositeOutput`，Runtime `src/dxvk/rtx_render/rtx_remix_api.cpp` 的 `remixapi_Present`，本地 `TerrainComposite.draw`、`DirectFrameProof.sample` 和 `FramePathStats.proof`。
- **Porting Strategy** B 类保持提交、Present 和宿主输出顺序。E 类复用 GTNH 已有的两字结果、异步栅栏和稀疏采样。
- **Required Differences** 上游不经过 GTNH 普通地形、混合光学和告示牌区域判定。旧的模型数和光学层数不能给出两者都不存在的交集。保存发起采样时的路径，只在栅栏就绪后归入原类型。若普通地形实验移除且无须单独对照，可去掉对应计数。没有新增 GPU 同步读回。
- **Tests** 436 项 JVM，5070 离屏切换普通与原生深度、跨样本类型归属、失败覆盖和九套开关配置，实际游戏命中率待验。

## 2026-12-27 · P0-3 局部更新实体深度

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3 / C API 0.19.0），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。 GTNH 2.9.3 的集成副本另核对 Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`、GT5 5.09.54.279 `ce34dd2936a93ef72e6e333b15e5cbf5508215d8`、LWJGL3ify 3.1.0。
- **Reference Files** NVIDIA 的 `renderer-core/.../entity/RemixEntitySubmitter.submitEntity`、1.21.1 `mixin/WorldRendererMixin`、`RemixRenderer.submitFrame`、`gl/MinecraftOpenGlGraphicsIntegration.compositeOutput` 和 `gl/GlInterop.copyFromFramebuffer`。配对版本的后期提交和覆盖顺序相同，最新上游变更仅涉及发行。公开 Runtime 的 `src/dxvk/rtx_render/rtx_remix_api.cpp` 中 `remixapi_Present` 无 GTNH 模型深度层。Angelica `rendering/tesr/VanillaModelMeshes.renderChest` 和 `MixinTileEntityChestRenderer.angelica$cachedRenderAll`，开盖时分别旋转盖子及锁扣。
- **Porting Strategy** B 类保留上游实体提交和最终显示。E 类仅缩减 GTNH 现有 GeometryDepthMask 的部件重放范围。复用上传时从实际顶点获得的 DepthBounds、现有 ShapeBatch 顺序、实例化和深度附件。
- **Required Differences** 1.7.10 同时保留未接管的 TESR。直接覆盖无法识别宿主遮挡，整批缓存遇到一个动画部件就会失效。只有目标尺寸、GL 深度状态、上次纯模型遮罩都可信且变化局部时才清除和重画对应矩形，未知投影和大范围变化退回完整重放。未按视锥删除 RTX 实例。若宿主能直接提供等价的已提交部件深度，则移除此重放。
- **Tests** 439 个 JVM 用例，RTX 5070 OpenGL 核心与兼容上下文，默认、关闭局部更新和关闭全部模型复用，224 项夜间对照。另在 9ffcc02 隔离副本叠加灯光修正后 535 项 JVM 通过。实机待复核。

## 2026-12-27 · P0-3 待解析区段与 Forge 纯模型

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3 / C API 0.19.0），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。 GTNH 2.9.3 的集成副本另核对 Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`、GT5 5.09.54.279 `ce34dd2936a93ef72e6e333b15e5cbf5508215d8`、LWJGL3ify 3.1.0。
- **Reference Files** NVIDIA `renderer-core/.../entity/RemixEntitySubmitter.submitEntity`、1.21.1 `mixin/WorldRendererMixin` 地形层跳过逻辑、`RemixRenderer.submitFrame`、`gl/MinecraftOpenGlGraphicsIntegration.compositeOutput`、配对 `gl/GlInterop.copyFromFramebuffer`、公开 dxvk-remix `src/dxvk/rtx_render/rtx_remix_api.cpp` 的 `remixapi_Present`。Angelica `CeleritasWorldRenderer.drawChunkLayer`、`VanillaModelMeshes.renderChest`。本地 `ChunkManager` 遍历透明层、`TerrainScene` 分流、`GeometryDepthMask.drawSectionBounds` 和 `renderShapes`。
- **Porting Strategy** B 类保留提交顺序。E 类沿用 GTNH 的 SectionMask、未解析范围和实体变换。上游没有同时分流旧宿主回退几何和待加载区段框的深度附件。
- **Required Differences** 旧路径只要存在未解析项就重画整张遮罩。框的顶点固定，只使用区段三坐标，可在相机、框坐标序列和已知网格身份均未变时复用。仍逐帧检查地形覆盖，不能据此证明材质已接管。Forge 扩边只作用于实际可见区段，纯模型顶点在两宿主上完全相同。若后续框形状依赖版本或材质，必须扩充缓存条件或停止复用。原生深度可取代重放时移除。
- **Tests** 双分支依赖下的 JVM、5070 核心及兼容上下文、夜间 224 项，另在已安装的合并包副本和本次隔离集成包上核对原生手部。尚无本轮游戏帧时间。

## 2026-12-28 · 掠射角水面与低分辨率主深度

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3 / C API 0.19.0），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。 GTNH 2.9.3 的集成副本另核对 Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`、GT5 5.09.54.279 `ce34dd2936a93ef72e6e333b15e5cbf5508215d8`、LWJGL3ify 3.1.0。
- **Reference Files** NVIDIA 1.21.1 `mixin/WorldRendererMixin.rtxremix$skipVanillaTerrainLayer`、`RemixRenderer.compositeHostOutput`、`gl/MinecraftOpenGlGraphicsIntegration.compositeOutput`、renderer-core `texture/BlockTextureManager` 水面法线与透射材质。配对 `gl/GlInterop` 以 depthWidth、depthHeight 和 GL_NEAREST 导入深度，`rtxremix-java/native/include/remix_c.h` 定义 DEPTH 输出。公开 dxvk-remix `src/dxvk/rtx_render/rtx_remix_api.cpp` 的 DEPTH 来自 m_downscaled.primaryDepth，`rtx_camera.cpp` 的 applyAndGetJitter。Angelica `CeleritasWorldRenderer.drawChunkLayer`。本地 `TerrainComposite.visiblePhysicalSurface / waterColor / coveredPlaneMatchesRay` 和 `GeometryDepthMask.renderPhysicalTranslucency`。
- **Porting Strategy** B 类保留官方全分辨率颜色、水面材质与法线。E 类在宿主仍保留 Pass 1 时复用普通平面梯度检查，垂直方向按实际翻转的主深度纹素中心比较。仅对中心深度被拒且四向都属于可见水面的低分辨率内部像素，验证上下两行的投影深度斜率与采样范围。
- **Required Differences** GTNH 的混合路径还要拒绝未覆盖的透明层和后绘制物体。把远处水面和偏近半行的射线当成同一点会误拒并露出宿主蓝水。保留同帧前后深度、颜色、遮罩与前景检查，不扩大通用深度容差。原生分辨率、有效中心和岸边保持原处理。若全场景归 NVIDIA 合成或提供逐输出像素的匹配深度，移除额外判定。
- **Tests** `RenderOwnershipProbe.verifyGrazingWater` 在旧集成包复现 17/34 行漏色。两种依赖的隐藏 GL 实测与缺口反例见 BENCHMARKS。尚无修复后的游戏截图。

## 2026-12-28 · P0-3 在直出检查中保存变化的宿主颜色

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3 / C API 0.19.0），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。 GTNH 2.9.3 的集成副本另核对 Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`、GT5 5.09.54.279 `ce34dd2936a93ef72e6e333b15e5cbf5508215d8`、LWJGL3ify 3.1.0。
- **Reference Files** 1.21.1 `mixin/WorldRendererMixin.rtxremix$skipVanillaTerrainLayer`、`RemixRenderer.compositeHostOutput` 和 `gl/MinecraftOpenGlGraphicsIntegration.compositeOutput`，配对 `gl/GlInterop.copyFromFramebuffer`，公开 dxvk-remix `src/dxvk/rtx_render/rtx_remix_api.cpp` 的 FINAL_COLOR 与 Present。Angelica `CeleritasWorldRenderer.drawChunkLayer`。本地 `RemixSession` 后期提交、`DirectFrameProof.check`、`TerrainComposite.draw`、`TessellatorColorHandoff` 的图像单元保护。
- **Porting Strategy** B 类复用主输出与 HUD 交付顺序。E 类将既有同帧检查与颜色快照合并到同一计算派发，每个 16×16 分组独立记录直出和颜色复用资格。任何 RGBA 变化都写完整组，跨组取样按实际坐标查表。诊断只异步读取 16 字节头部。
- **Required Differences** 宿主手部、第三方覆盖与透明绘制仍会改变帧缓冲。只有调用者允许、深度可借用、颜色为匹配尺寸的正常 RGBA8 且具备后期直出检查时才尝试。雨雪、未通过的附件、CPU 侧拒绝检查仍复制整图。无效射线否决直出但保留所有颜色变化。上游能独占全部世界及手部时移除桥接。
- **Tests** 开关、混合区域、禁用借用和禁用分区、手部、边界、透明度与 GPU 延迟统计。收益依赖覆盖物，保持默认关闭，详见 BENCHMARKS。

## 2026-12-28 · P0-3 仅视锥外区段变化时复用可见深度

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3 / C API 0.19.0），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。 GTNH 2.9.3 的集成副本另核对 Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`、GT5 5.09.54.279 `ce34dd2936a93ef72e6e333b15e5cbf5508215d8`、LWJGL3ify 3.1.0。
- **Reference Files** NVIDIA renderer-core `terrain/ChunkManager.draw` 的场景提交、1.21.1 `mixin/WorldRendererMixin.rtxremix$skipVanillaTerrainLayer`、`gl/MinecraftOpenGlGraphicsIntegration.compositeOutput`、配对 `GlInterop.copyFromFramebuffer` 和公开 dxvk-remix `rtx_remix_api.cpp` 的最终输出。Angelica `CeleritasWorldRenderer.drawChunkLayer` 使用真实渲染相机。本地 `SceneCamera.rasterOffset`、`TerrainScene.DepthGeometry`、`GeometryDepthMask.drawSections / drawSectionBounds`。
- **Porting Strategy** B 类保留 RTX 场景与反射、阴影的提交范围。E 类只优化旧宿主的深度附件。相机不变时，沿用实际绘制的包围盒、外扩、相机偏移和裁剪条件。按原顺序核对可见网格身份与待解析框坐标，遇到不同项才做裁剪。
- **Required Differences** 过去把输出外的区段变化也当作整层失效，造成重放。无界网格、可见增删、移动、重载、尺寸变化和不兼容深度状态仍回退。DH 远水不走本地视锥裁剪，保留严格输入比较。若宿主改为直接提供权威逐层深度，移除该层缓存。
- **Tests** 旧集成前的独立构建，新增视野外待解析框会重新提交 1536 图元。新版本同场景 0，缓存深度逐项一致。覆盖水、染色玻璃、叶、机器、无界网格、同名缓冲替换和相机变换。详见 BENCHMARKS。

## 2026-12-28 · P0-1 跨区段密室灯光

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime `2555bbc3`、C API `0.19.0`），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`，GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6` / `dc59b57c7d7c4754f143da9f02713de65c066972`。
- **Reference Files** NVIDIA `renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/{ChunkManager.draw,TerrainState.ensureReachabilityOnce/localFloodFill/bfsFlood,TerrainLight.shouldDraw}`，`LightCullReachabilityTest.aSealedRingCullsEverythingBeyondIt`，历史 `f45bac3`。Angelica `AngelicaChunkBuilderMeshingTask` 的 markOpaque 和 computeVisibilityEncoding，公开 Runtime `src/dxvk/rtx_render/rtx_remix_api.cpp` 的 DrawLightInstance。本地 `LightReachability.ensureReachabilityOnce/replace` 和 `BlockLights.gather`。
- **Porting Strategy** B 类沿用六邻域、局部索引、遮挡位图和分帧预算。E 类扩展已有反向洪泛，仅用相邻两个已发布区段的原始实心位图，从十个外侧面开始，在共享面按同一格对齐。双向缓存，按被替换的邻居恢复对应位。
- **Required Differences** 缺失区段无法区分空气与待上传几何。Angelica 的光栅可见性编码不能判定同段灯位，官方按列筛选也不能区分同段多个机房。只在相机走到未知边界时补充，完整场景连通数据可用后可移除。跨多重接缝的开放路径不会串接旧结论。绝不裁掉反射和阴影网格。
- **Tests** 先在旧实现复现跨面用例失败，修复后 444 项 JVM 通过。见 BENCHMARKS。

## 2026-12-28 · P0-2 延迟超分切换与稀疏采样条件

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime `2555bbc3`、C API `0.19.0`），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`，GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6` / `dc59b57c7d7c4754f143da9f02713de65c066972`。 公开 Runtime 的 `e048263db38ebda50c234352007166510c5bb05a` 删除未激活像素复用选项，`0ae9e35a` 增加重要性模式。不能由此推断未公开的配对 DLL 逐项行为。
- **Reference Files** Minecraft 两版的 `packaging/rtx.conf`，`versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/MinecraftClientRuntime.java#configReader`，`renderer-core/src/com/nvidia/rtxremix/minecraft/input/RemixInputGate.java#followVisibility` 与 RemixInputGateTest，配对 `rtxremix-java/src/com/nvidia/rtxremix/RemixAPI.java#getConfigVariableResolved`、`rtxremix-java/native/remixbridge.cpp`、`remix_c.h`。dxvk-remix 的 `src/dxvk/rtx_render/` 下 `rtx_options.{h,cpp}` 的 isRayReconstructionEnabled、updateGraphicsPresets、applySparseRenderingPreset，`rtx_ray_reconstruction.cpp#useRayReconstruction`、`rtx_sparse_rendering.{h,cpp}` 的 Options、SparseRendering::isEnabled 与 calculateSamplingRate，`rtx_remix_api.cpp#remixapi_GetConfigVariableResolved`。
- **Porting Strategy** B，`src/main/java/com/nvidia/rtxremix/gtnh/client/` 中 ResolvedUpscaler 复用调用方两字节缓冲约定。RuntimeSampling 与 SparseSamplingReference 在 RemixSession.graphicsStatus 按需最小移植上游自适应公式、限幅和严格大于阈值的判断，保留 NVIDIA 许可。
- **Required Differences** 1.7.10 合成器需要识别同尺寸的原生与 DLAA。Interop 取得图像后按节奏检查，稳定阶段不逐帧查询。C API 仅提供逐键解析值，不能观察驱动能力、压缩存储容量或实际着色器，推算只写日志，缺值不套用公开版本默认值。未改变 Angelica、预设、推送顺序或 DLL。
- **Tests** 旧实现同尺寸延迟切换失败，修复后 451 项 JVM、重混淆包、49 项 GL 与 224 项夜间离屏通过。待 5070 实测。

## 2026-12-28 · P0-3 宿主透明层周围的不透明区域直出

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime `2555bbc3`、C API `0.19.0`），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`，GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6` / `dc59b57c7d7c4754f143da9f02713de65c066972`。 另核对上游 `9fc4800` 对未写入输出的保护。
- **Reference Files** NVIDIA `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/` 下 `mixin/WorldRendererMixin.java#rtxremix$skipVanillaTerrainLayer`、`mixin/BlockEntityRenderDispatcherMixin.java#rtxremix$captureBlockEntityInPlace`、`entity/RemixBlockEntityPass.java#capture`、`entity/RemixFirstPersonPass.java#submitPending`、`RemixRenderer.java#submitFrame/compositeHostOutput`、`MinecraftClientRuntime.java` 的合成调用和 `gl/MinecraftOpenGlGraphicsIntegration.java#compositeOutput`、`gl/TextureOverlay.java#renderTextureOverlay`。另读 renderer-core 的 RemixEntitySubmitter.surfaceDepth 及 RemixEntitySubmitterTextDepthTest，公开 Runtime 的 `src/dxvk/rtx_render/rtx_remix_api.cpp` FinalColor / Present，Angelica `src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer.java#drawChunkLayer` 与 TESR 分派。
- **Porting Strategy** C，沿用官方有效颜色覆盖顺序与现有 1.7.10 兼容桥。`src/main/java/com/nvidia/rtxremix/gtnh/client/` 中 RemixSession.prepareHostOnlyRegions、TerrainComposite.DeferredTranslucency、DirectFrameProof.Optics 复用 ChunkManager 的同版本核验、GeometryDepthMask 的宿主遮罩和同一份 GPU 分组结果。FramePathStats 独立记录延迟样本。
- **Required Differences** 原版 1.7.10 TESR 和自定义透明批次未必经过可捕获的顶点提供者。宿主透明层仍完整绘制，区域只用宿主遮罩与实际绘制前后快照。已提交水或玻璃却没有物理遮罩时不切入此模式。未知区段、材质禁用、DH、水下、雨雪绘制或额外透明绘制继续保留原路径。待完整捕获后可删除该分支。没有新增同步读回。
- **Tests** 453 项 JVM、重混淆构建通过。默认及启用 mixedOpticsRegions 的隐藏 GL 4.5 各 50 项通过。关闭深度借用后旧版与本版都会在独立的 33×33 扩容场景失败，单独跟进。

## 2026-12-28 · P0-3 同一绘制目标变更尺寸后重新绑定（待复测）

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime `2555bbc3`、C API `0.19.0`），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`，GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6` / `dc59b57c7d7c4754f143da9f02713de65c066972`。 沿用 `9fc4800` 未写入颜色时的保护。
- **Reference Files** NVIDIA `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/gl/GlInterop.java#recreateImagesIf` 与内部 recreate，`TextureOverlay.java#renderTextureOverlay` 在覆盖前 bindWrite(true)，`MinecraftOpenGlGraphicsIntegration.java#compositeOutput`。GTNH 对应 `src/main/java/com/nvidia/rtxremix/gtnh/client/TerrainComposite.java#draw`、`ReadOnlyHostDepth.java#begin/release`、`tools/fixtures/RenderOwnershipProbe.java#verifyDirectRegionsAfterResize`。
- **Porting Strategy** C。保留上游重新建立目标、设置视口及使用已有颜色的顺序。宿主沿用已绑定的同名 FBO 更换尺寸时，先解除绘制绑定再重新绑定，并在尺寸变化时核验可绘制性。正常尺寸不新增 GL 状态查询。
- **Required Differences** GTNH 同时使用原 FBO 和独立的只挂颜色附件的 FBO。关闭深度借用时，重复绑定同一个名称后输出可能仅覆盖旧范围。只在尺寸切换时处理，不替换宿主附件、不调整 GPU 判定也不增加渲染期读回。若复测仍失败，需继续隔离缩放时的宿主状态与驱动行为。
- **Tests** 修正前的基线及分支均复现。最终 reobfJar、RenderOwnershipProbe 和 NightCutoutProbe 仅编译通过，按用户安排未在此版本执行测试。

## 2026-12-28 晚 · P0-1 面灯距离与跨区段检查

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3 / C API 0.19.0），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。 GTNH 2.9.3 的集成副本另核对 Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`、GT5 5.09.54.279 `ce34dd2936a93ef72e6e333b15e5cbf5508215d8`、LWJGL3ify 3.1.0。
- **Reference Files** NVIDIA `renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/` 的 ChunkManager.draw、TerrainState.ensureReachabilityOnce/localFloodFill、TerrainLight.shouldDraw/thresholdFor，同级 `light/LightPowerPolicy.java#of`。本地 BlockLights.gather/describe/mergeCoplanarFaces、LightReachability.Section 及其调用者。
- **Porting Strategy** B，沿用功率、距离平方与迟滞。E，1.7.10 单面矩形沿现有合并板的切向轴投影。沿用上游每连通分量记录出口、复用队列的做法，按本地位序记录唯一出口面和候选体素，跨面仍查相接体素。
- **Required Differences** 上游中心点无法表达 GTNH 矩形的近边。宽度变化会使同一近边跨过局部预算和能量门槛。旧版不完整区段只能保守判定，连到两个及以上外面的分量无法由一个邻区封闭，故不做无效双区段搜索。单向出口每面按需分配 512 字节。缺失、未知、正在构建仍保留灯。移植完整权威场景和等价面灯筛选后可移除此桥接。
- **Tests** 原实现两个矩形边界用例和两个搜索次数用例失败。修复后独立 457 项、合并副本 553 项 JVM 均过，含单区段及跨面独立参考搜索。

## 2026-12-28 晚 · P0-2 持续变更主深度尺寸时的模式同步

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3 / C API 0.19.0），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。 GTNH 2.9.3 的集成副本另核对 Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`、GT5 5.09.54.279 `ce34dd2936a93ef72e6e333b15e5cbf5508215d8`、LWJGL3ify 3.1.0。
- **Reference Files** 配对 `rtxremix-java/src/com/nvidia/rtxremix/RemixAPI.java#getConfigVariableResolved(String,byte[])`、`rtxremix-java/native/remixbridge.cpp#Java_com_nvidia_rtxremix_RemixBridge_getConfigVariableResolved`，公开 Runtime `src/dxvk/rtx_render/rtx_remix_api.cpp#remixapi_GetConfigVariableResolved`，本地 RemixSession.acquireInterop、GraphicsSettings.reconstructedColor。
- **Porting Strategy** B，复用含结尾 NUL 的解析值读取和已有的两字节缓冲，查询保持在获得图像后。E，主深度及颜色尺寸变化只影响额外的短期检查，不再无限推迟正常轮询。
- **Required Differences** 1.7.10 需要按实际超分模式处理抖动，即使没有稳定两帧的固定尺寸。写入不完整、未知模式及异常保留最后有效值。将来可用配对 Runtime 的每帧解析结果直接替换此轮询。
- **Tests** 调整前连续、间隔变尺寸及残缺响应三项失败。修复后独立 460 项、集成 556 项 JVM 通过，真实 Runtime 的动态切换待测。

## 2026-12-28 晚 · P0-3 按需重放宿主透明遮罩

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3 / C API 0.19.0），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。 GTNH 2.9.3 的集成副本另核对 Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`、GT5 5.09.54.279 `ce34dd2936a93ef72e6e333b15e5cbf5508215d8`、LWJGL3ify 3.1.0。
- **Reference Files** NVIDIA `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/` 中 WorldRendererMixin.rtxremix$skipVanillaTerrainLayer 与 RemixRenderer 的提交和合成。对照 RendererFrameCoordinator.renderScene、RemixSession.publishTerrain/prepareEnvironment/compositeOpaque、ChunkManager.canMaskHostTranslucency、GeometryDepthMask.renderTranslucentFallback 和 DirectFrameProof.changedHostLayer。
- **Porting Strategy** C，按上游场景覆盖决定是否接管。E，1.7.10 宿主透明层的额外深度遮罩只供区域判定。改由 TerrainComposite 在通过颜色、目标、覆盖、深度、裁剪及活动图层检查后请求，沿用原绘制及缓存。
- **Required Differences** 保留所有物理透明层的提前准备，原本需要混合输出时仍有同帧深度。只有确认未提交物理水、玻璃和透明玻璃时才能请求宿主遮罩，物理遮罩绘制失败、无纹理及多次绘制均不放行。获得完整的原生场景覆盖后可撤掉此回调。成功路径的工作转移至获取互操作图像之后，需游戏计时确认影响。
- **Tests** 独立 460 项与集成 556 项 JVM，两份重混淆包分别通过七组 52 项 GL 和 224 项夜间检查。新增覆盖五类否决、无有效遮罩、前景进出和下一帧重试。

## 2026-12-28 晚 · P0-3 机器区段上方的动态模型深度

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3 / C API 0.19.0），公开 NVIDIAGameWorks/dxvk-remix `98b84ec85ecafc8a75d63e85e855987f5b078c0c`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，GT5-Unofficial `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`。 GTNH 2.9.3 的集成副本另核对 Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`、GT5 5.09.54.279 `ce34dd2936a93ef72e6e333b15e5cbf5508215d8`、LWJGL3ify 3.1.0。
- **Reference Files** NVIDIA `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/` 中 RemixRenderer.renderEntityInPlace、mixin/BlockEntityRenderDispatcherMixin.rtxremix$captureBlockEntityInPlace 和 entity/RemixBlockEntityPass.capture。对照本地 SceneCamera.rasterProjection/rasterOffset、RemixSession.prepareShapeDepth、TerrainScene.DepthGeometry、GeometryDepthMask.renderShapes/ShapeBatch.collectPartial。
- **Porting Strategy** C，保留上游同帧实体和区块提交。E，旧宿主仍有独立深度遮罩，复用原模型变更区域、原几何顺序和同一个深度目标，把相交的静态区段纳入修复。
- **Required Differences** 同时有区段和模型时，旧代码对单个模型运动也完整重放。仅相机、投影、目标大小、展开模式和可见区段身份匹配时使用。边界未知时保守重画，变化过大或视点变更则完整重放。不改颜色、材质、宿主所有权及提交列表。支持完全由原生场景提供这层深度后可去除。
- **Tests** 旧代码在新探针的首次移动提交 65 个图元，修复后 7 个。关闭局部更新或区段缓存时保留全量对照。独立 461 项、2.9.3 本地合并版 557 项 JVM 通过，离屏结果见 BENCHMARKS。

## 叶缝后的同帧水面

- Upstream Reference — NVIDIAGameWorks/rtx-remix-minecraft 106a11a1be95714b9321a28eec35bbcdff5f9abe，配对 bf4d8711020e01953bed13fa0eb13122ae79190e，历史 #111 9fc4800b14898bbd926cceb323b0901eb3df15e0。GTNewHorizons/Angelica 2.2.43 2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6、2.2.53 dc59b57c7d7c4754f143da9f02713de65c066972。
- Reference Files — versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/gl/TextureOverlay.java renderTextureOverlay，test/java 同包 TextureOverlayShaderTest.positionTexDiscardsTexelsWithZeroAlpha。Angelica src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer.java drawChunkLayer。
- Porting Strategy — C，兼容桥接。src/main/java/com/nvidia/rtxremix/gtnh/client/TerrainComposite.java waterColor 复用 recoverGlassEdge 的 enclosedCutoutForeground 和区段归属检查，保留已写入的原位 RTX 输出。
- Required Differences — 上游关闭深度测试与混合，整帧输出。旧版分层仍可能有宿主独占内容，所以只在同帧水面可见性已通过、常规水面恢复失败、近处命中与两侧地形深度一致且归属成立时使用。全帧直出后无需此分支。未更改深度容差、Runtime 或新增遮罩。
- Tests — tools/fixtures/RenderOwnershipProbe.java verifyCutoutFrameOverOptics 在 ec6e9d0 的深度路径复现失败，修改后两种路径通过，含异深度与后绘制保护。见 BENCHMARKS.md，未运行游戏。

## 2026-12-29 · 主线合并与灯光、手部回归

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft 主线 `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`。宿主 GTNewHorizons/Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`。沿用配对 Runtime，未更改 JNI 或 C API。
- **Reference Files**　上游 `renderer-core/src/com/nvidia/rtxremix/minecraft/` 下的 `terrain/TerrainLight.java`（`shouldDraw`、`thresholdFor`）、`light/LightPowerPolicy.java`（`of`）。`versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/` 下的 `RemixRenderer.java`（`firstPersonPass.submitPending`）与 `gl/TextureOverlay.java`（`renderTextureOverlay`）。
- **Porting Strategy**　B 类。沿用上游的功率与距离判定，在 `BlockLights.gather` 按实际灯光类别先排除关闭项，再按调整后的功率筛选。火把参考功率保持固定。第一人称提交后，直出和混合路径共用 `TerrainComposite.isHandPixel`。
- **Required Differences**　E 类。1.7.10 的宿主手部可以只改颜色或只写深度。稀疏快照未写入的区域必须经 `rasterAt` 取当前参考色，直接读取旧纹理会把正常地形误判为手部。缺少借用条件时保留全量复制，射线颜色未写入时保留宿主像素。上游全帧接管且无需宿主手部回退后，方可移除比较。
- **Tests**　`BlockLightsTest` 补充满预算切换、自定义类别、静止相机调强度三项。`RenderOwnershipProbe.verifyHandOwnership` 比较 16 种组合，旧读法在未变化的第二个分块上复现误判。JVM 与离屏结果见 [BENCHMARKS.md](BENCHMARKS.md)，未启动真实 Runtime 或游戏。

## 2026-12-29 放置的头颅与空白模型层

- Upstream Reference — NVIDIA rtx-remix-minecraft main 106a11a1be95714b9321a28eec35bbcdff5f9abe 与配对 bf4d8711020e01953bed13fa0eb13122ae79190e（Runtime 2555bbc3，C API 0.19.0），dxvk-remix 98b84ec85ecafc8a75d63e85e855987f5b078c0c 的 src/dxvk/rtx_render/rtx_remix_api.cpp 读取 alphaTestType 和实例 alphaTestReferenceValue。未变更原生接口。
- Reference Files — versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/entity/RemixBlockEntityPass.capture、RemixCapturingConsumer.emitCuboidGeometry 及对应 test/java 下 RemixCapturingConsumerTest.rebuildingASpritelessCuboidKeepsModelUvs。renderer-core/src/com/nvidia/rtxremix/minecraft/entity/RemixEntitySubmitter.submitRigidPart、cutoutAlphaReferenceValue 与 RemixEntitySubmitterCoverageCutoutTest。Angelica 2.2.43 2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6、2.2.53 dc59b57c7d7c4754f143da9f02713de65c066972 中 src/main/java/com/gtnewhorizons/angelica/rendering/tesr/VanillaModelMeshes.renderSkull、ModelPartBatcher.partDraw。GTNH 2.9.0 实际 etfuturum-2.6.65-GTNH.jar 的 ClientProxy 注册 TileEntityFancySkullRenderer，renderSkull 类型 2 使用 ModelHead(64)，render(float,float) 画头与膨胀 0.5 的外层，绕过原版单层 TESR。1.7.10 客户端 zombie.png 的右上 32×16 全部 alpha=0。
- Porting Strategy — C 兼容桥接。src/main/java/com/nvidia/rtxremix/gtnh/client/WorldEntityCapture.uploadTexture 复用读取的独立纹理，renderer-core/src/com/nvidia/rtxremix/core/CapturedEntityGeometry.CutoutCoverage 和 RemixEntitySubmitter.mesh 在创建网格前排除 UV 范围内全部透明的常规 alpha 测试部件。保留原始 UV、部件顺序与宿主绘制。
- Required Differences — 上游使用材质 alpha 测试。GTNH 还会重放仅含位置的深度网格，透明外壳比头部提前 1/32 格，超过近处合成允许的 0.008 格。深度重放按材质采样或退役后可移除此桥接。仅对独立贴图启用，每像素 1 位，随纹理释放。图集、无 alpha 测试、发光模式、越界和退化 UV 保持原路径。非空外层不做逐像素裁剪。
- Tests — WorldEntityTextureTest 与 RemixEntitySubmitterTest 检查双层模型、资源包、纹理矩阵、旋转、深度和移除。见 BENCHMARKS.md。

## 2026-12-29 · P0-3 独立贴图重用与实体深度失效

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`、配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`，公开 dxvk-remix `c38014682721be5af10b04164a74ade4deacd60f`。沿用 Runtime `2555bbc3` 与 C API `0.19.0`。
- **Reference Files**　上游 `renderer-core/src/com/nvidia/rtxremix/minecraft/entity/RemixEntitySubmitter.java` 的 `submitRigidPart`、`evictColdRigidMeshesIfNeeded`，`versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/texture/DynamicTextureCache.java` 的 `captureFromUpload`、`store` 与 `clear`。公开 Runtime `src/dxvk/rtx_render/rtx_remix_api.cpp` 的 `remixapi_DestroyMaterial`、`remixapi_DestroyTexture`。GTNH 2.9.3 的 Et Futurum 2.6.68 `ModelHead.render(float,float)` 仍画两层，外层膨胀 0.5。
- **Porting Strategy**　B 类。保留材质身份与已上传网格一致的约束。贴图变更时按已解析材质撤出匹配的常驻网格，在下一次实例登记结束或清空世界后，按网格、深度、材质、贴图顺序释放。
- **Required Differences**　E 类。旧版同时有数字纹理 ID 和延后解析的资源名，两个键可能对应同一材质。原实现丢掉贴图映射后仍复用旧网格，且提前销毁贴图会被引用计数拒绝。沿用 TextureUtil 的上传与删除通知，不访问地形、物品图集或未登记的纹理。宿主能提供与原生材质一致的版本化键并自动处理依赖释放后，可移除此适配。
- **Tests**　`RemixEntitySubmitterTest.changingThePixelsOfAReusedTextureIdInvalidatesOnlyItsMeshes` 复现旧网格命中与深度残留，覆盖重新可见和未重绘就清理。结果见 [BENCHMARKS.md](BENCHMARKS.md)。

## 2026-12-29 · P0-3 复用本帧纯水深度

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，配对源码 `bf4d8711020e01953bed13fa0eb13122ae79190e`。GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6` 与 `dc59b57c7d7c4754f143da9f02713de65c066972`。
- **Reference Files**　`versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java#rtxremix$isVanillaTerrainLayer`、同目录上层 `gl/TextureOverlay.java#renderTextureOverlay`，Angelica `src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer.java#drawChunkLayer`。
- **Porting Strategy**　C，复用上游透明地形提交与最终输出。旧宿主需要 Pass 1 保持深度，取其现成结果代替再次画相同的水。
- **Required Differences**　只接受同一目标、同一晚期检查点的完整纯水深度绘制。以 after < before 区分水与未写入像素，遮挡物后的水不作为前景。没有纯水证明继续重画实体遮罩。将来移除宿主 Pass 1 后一并移除此桥。
- **Tests**　561 项 JVM，三套各 61 组离屏，夜间 224 项。隔离 2.9.0 + 2555bbc3 在 5070 验证复用和回退计数，未据此认定画质及性能已验收。

## 2026-12-30 · P0-1 相机从无效位置返回后的灯光恢复

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，配对源码 `bf4d8711020e01953bed13fa0eb13122ae79190e`。
- **Reference Files**　`renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/TerrainState.java#ensureReachabilityOnce`、`ensureReachability`、`startFloodBuild`，同目录 `ChunkManager.java#draw`。
- **Porting Strategy**　B，沿用上游由当前相机位置启动连通性遍历、未完成时保留灯光的策略。
- **Required Differences**　1.7.10 允许镜头暂时进入实心格或缺失区段。清空队列时同步使上一轮标记失效，防止返回旧连通区时空队列误用旧标记。没有改变发光能量、灯数上限和反射几何。
- **Tests**　先用旧类复现实心格与未知区段两种滞留，再以相同输入复核恢复。`LightReachabilityTest` 增加跨区段返回与稳定帧检查。

## 2026-12-30 · P0-2 补齐稀疏模式的关闭条件

- **Upstream Reference**　NVIDIAGameWorks/dxvk-remix `c38014682721be5af10b04164a74ade4deacd60f`，本机配对 Runtime 为 `2555bbc3`。
- **Reference Files**　`src/dxvk/rtx_render/rtx_sparse_rendering.cpp#SparseRendering::isEnabledByOptions`、同目录 `rtx_sparse_rendering.h`，`src/dxvk/shaders/rtx/pass/sparse_rendering/sparse_rendering.h#SparseRenderingMode`。
- **Porting Strategy**　B，按公开源码核对启用项、模式、DLSS RR、间接光及采样上限。
- **Required Differences**　配对 DLL 没有公开每帧调度统计，缺失或未知模式保留 n/a。只修正状态报告，不自动写入配置。
- **Tests**　`RuntimeSamplingTest` 覆盖开关打开但模式为 0、模式 1 和 2、未知模式与显式关闭。

## 2026-12-30 · P0-3 第一人称手部的分区检查

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，配对源码 `bf4d8711020e01953bed13fa0eb13122ae79190e`。NVIDIAGameWorks/dxvk-remix `c38014682721be5af10b04164a74ade4deacd60f`。
- **Reference Files**　`versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/RemixRenderer.java` 的 `firstPersonPass.submitPending` 和同目录 `gl/TextureOverlay.java#renderTextureOverlay`，DXVK `src/dxvk/shaders/rtx/utility/virtual_hit_projection.slangh#projectVirtualHit`。
- **Porting Strategy**　B/C，沿用第一人称模型提交和投影 z/w。旧版宿主仍需同帧检查点保护未接管的内容。
- **Required Differences**　仅当手部确属 RTX、深度可读且不改写世界深度，允许将近裁剪面穿越局限在手部工作组。其他区域只省去已经完成的核对，保留原有轮廓、几何、雾、透明与天空处理。设备无区域支持时沿用原来的全帧保护。
- **Tests**　564 项 JVM、四套各 62 组离屏、224 项夜间对照。隔离 2.9.0 上做 5 机位 A/B/B/A 和原始 RTX、宿主、混合及优化帧的同帧对照。

## 2026-12-30 · Angelica 启动期颜色归属

- Upstream Reference — NVIDIAGameWorks/rtx-remix-minecraft 106a11a1be95714b9321a28eec35bbcdff5f9abe、配对 bf4d8711020e01953bed13fa0eb13122ae79190e，公开 dxvk-remix 98b84ec85ecafc8a75d63e85e855987f5b078c0c，实装 2555bbc3。
- Reference Files — versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/MinecraftClientRuntime.java 的 submitRemixFrameIfReady、RemixRenderer.java 的 acquireHostOutputTexture。src/dxvk/rtx_render/rtx_context.cpp 的 RtxContext::injectRTX 在异步编译期间跳过追踪。
- Porting Strategy — C。src/main/java/com/nvidia/rtxremix/gtnh/client/RemixSession.java 的 opaqueMode、wantsAngelicaEntityDepthOnly、shouldSkipTranslucentSort 与透明捕获复用 TerrainComposite.java 的 shouldCheckCoverage 查询结果。
- Required Differences — 1.7.10 在获取本帧输出前决定宿主颜色，纹理存在时仍可能全零。沿用 Pass 0 已有的首次地形确认条件。若改为先取得可靠输出再决定宿主绘制，可移除该限制。
- Tests — tools/fixtures/RenderOwnershipProbe.java 核对预览、确认和重置，详见 BENCHMARKS.md。

## P0-1 · 批量排除远处弱灯

- Upstream Reference — NVIDIA rtx-remix-minecraft 106a11a1be95714b9321a28eec35bbcdff5f9abe 与配对 bf4d8711020e01953bed13fa0eb13122ae79190e，Runtime 2555bbc3，C API 0.19.0。
- Reference Files — renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/ChunkManager.draw、TerrainState.isColumnWithinLightCullRange、isSectionReachableForLights、TerrainLight.shouldDraw 与 thresholdFor。同目录对应测试树的 ChunkManagerLightCullDistanceTest 和 TerrainLightTest。
- Porting Strategy — B。src/main/java/com/nvidia/rtxremix/gtnh/terrain/TerrainScene.upload 和 BlockLights.gather 在逐灯筛选前做区段判定，复用核心 TerrainLightReach.shouldDraw。
- Required Differences — GTNH 合并面灯、规则偏移和用户强度会跨越固定区段半径。采用最近可能距离与最大缩放功率，保留近处配额和迟滞，不裁几何。
- Tests — BlockLightsTest 覆盖回程、静止调整、静音和跨界矩形。

## P0-3 · 隐藏手部时的提前提交

- Upstream Reference — NVIDIA rtx-remix-minecraft 106a11a1be95714b9321a28eec35bbcdff5f9abe 与配对 bf4d8711020e01953bed13fa0eb13122ae79190e，Runtime 2555bbc3，C API 0.19.0。
- Reference Files — versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/RemixRenderer.java 提交实体帧前后对 entity/RemixFirstPersonPass.hasPendingCapture 和 submitPending 的调用，以及 gl/TextureOverlay.renderTextureOverlay。检查了同版本测试树的 RemixFirstPersonPassTest 和历史 40b5ca4。
- Porting Strategy — C。src/main/java/com/nvidia/rtxremix/gtnh/client/RemixSession.earlyBlocker 先判定是否仍有待处理手部，复用既有场景提交、GPU 检验与宿主回退。FramePathStats 区分 HAND、PLAYER_SHADOW 和 VIEW。
- Required Differences — 1.7.10 的 EntityRenderer.renderHand 在地形之后。F1 阻止 renderItemInFirstPerson，但 ForgeHooksClient.renderFirstPersonHand 和覆盖层仍由宿主处理。RemixClient.renderOpaqueEntities 在地形后调用 OffFrustumEntityPass.sweep，玩家投影开启时不能靠隐藏 HUD 证明采集完整。后续若有同帧提前采集凭据可放宽。
- Tests — EarlyEntityProbeTest 和 FramePathStatsTest 验证开关与计数。RenderOwnershipProbe.verifyEarlyPass0Fallback 独立检查同步帧 GPU 回退，未在游戏中验证 F1。

## 2026-12-30 · P0-1 混合灯组与独立距离预算

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，配对源码 `bf4d8711020e01953bed13fa0eb13122ae79190e`，实装配对 Runtime `2555bbc3` / C API `0.19.0`。
- **Reference Files**　`renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/` 下 `ChunkManager.draw`、`TerrainState.isColumnWithinLightCullRange`、`TerrainLight.shouldDraw/thresholdFor`，对应 `ChunkManagerLightCullDistanceTest`、`TerrainLightTest`。本地 `TerrainScene.upload/draw` → `BlockLights.gather/draw`。
- **Porting Strategy**　B。沿用上游先按空间分组再逐灯的次序，普通灯继续调用 `TerrainLightReach.shouldDraw`，远处整个组都不可能入选时省去逐灯计算。
- **Required Differences**　GTNH 机器指示灯和装饰面灯按独立固定距离入选，普通灯功率无法证明它们不可见。对同一包围盒同时验证最大有效范围与普通灯功率，合并矩形保留边缘余量。若统一为上游单预算，移除固定距离分支。
- **Tests**　JVM 569 项通过。`BlockLightsTest` 对照逐灯范围、两格回程、低功率宽面灯、静音和混合组计数。灯组未做实机计时。

## 2026-12-30 · P0-3 将预热确认绑定到当前输出

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，配对源码 `bf4d8711020e01953bed13fa0eb13122ae79190e`，NVIDIAGameWorks/dxvk-remix `950fefcdcd93de61fcae03accc44f7c4334df5e8`，GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6` 与 `dc59b57c7d7c4754f143da9f02713de65c066972`。目标 293 为 `2555bbc3` / `0.19.0`。
- **Reference Files**　`versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/MinecraftClientRuntime.submitRemixFrameIfReady`、`RemixRenderer.acquireHostOutputTexture`、`gl/MinecraftOpenGlGraphicsIntegration.acquireOutputTexture`、`gl/GlInterop.recreateImagesIf`、`mixin/WorldRendererMixin.rtxremix$isVanillaTerrainLayer` 和 `gl/TextureOverlay.renderTextureOverlay`。公开 `src/dxvk/rtx_render/rtx_context.cpp` 中 `RtxContext::injectRTX`。Angelica `src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer.drawChunkLayer`。
- **Porting Strategy**　C。沿用上游共享图像重建、等待与合成顺序，复用 `GlInterop` 已有返回值。`RendererFrameCoordinator` 的 `prepareTarget` 在 Angelica 的不透明层前收割已完成查询，复用同一当前目标记录。仍不读取当前帧 GPU 结果来做 CPU 决策。
- **Required Differences**　1.7.10 需在取得本帧输出前确定宿主颜色，异步编译期间不能以图像存在代替成功。以前更换深度附件仍保留成功状态，首次空帧也要等待 30 次绘制再重查。新目标与重建的共享图像都撤销旧状态，首次空帧在下一次符合条件的绘制重试，之后逐渐回到旧间隔。若可先拿到可靠的同帧输出再跳过宿主层，可移除预热门控。
- **Tests**　RTX 5070 离屏独立复现原版查询未就绪，测试专用 glFinish 后可收割；新增同尺寸更换深度、旧查询迟到和空帧恢复。JVM 389 + 180 通过。完整回归与隔离实机另记。

## 2026-12-30 · P0-3 纯玻璃深度与 F1 机房验证

- **Upstream Reference**　NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，配对源码 `bf4d8711020e01953bed13fa0eb13122ae79190e`，GTNewHorizons/Angelica `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6` 与 `dc59b57c7d7c4754f143da9f02713de65c066972`。实装 Runtime `2555bbc3`，C API `0.19.0`。
- **Reference Files**　`versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java#rtxremix$isVanillaTerrainLayer`（含 translucent）、`RemixRenderer.acquireHostOutputTexture`、同目录 `gl/TextureOverlay.java#renderTextureOverlay`。Angelica `src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer.java#drawChunkLayer`，本地 `RemixSession.prepareDeferredTranslucentComposite`、`GeometryDepthMask.renderPhysicalTranslucency`、`TerrainComposite.opticalAt`。
- **Porting Strategy**　C。沿用官方透明地形与最终图像合成顺序，复用 GTNH 已验证的纯水检查点。对仅有玻璃的 Pass 1 用同一对深度直接还原最近可见玻璃，无需先把同一批网格重画成 RG32F 遮罩。
- **Required Differences**　GTNH 在确认光追输出前还需宿主深度。只有一次完整且已接管的写深度绘制、前后检查点有效、单一材质时，才用 after < before 判定可见前表面。普通玻璃标记为 1，水为 0。混合或缺失材质、额外绘制、含独立透明玻璃遮罩、DH、水下仍使用原路径。上游整帧接管可用后移除。
- **Tests**　`TranslucentDrawListTest` 每种覆盖状态遍历 128 种条件，`FramePathStatsTest` 分开计数。`RenderOwnershipProbe.verifyPassDepth` 在 5070 对照玻璃与水分别使用 24 位和 32F 深度时的逐像素颜色、深度，检查遮挡、后绘制、无底水体散射、裁剪与不完整配对。游戏验证版本为此前的 `4c28712`。

## 2026-12-31 · Antigravity 视觉更新与 P0 整合审查

- **Upstream Reference** 交叉审查使用 NVIDIA `rtx-remix-minecraft` 的 `main` `106a11a1be95714b9321a28eec35bbcdff5f9abe` 及发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime `2555bbc3`、C API 0.19.0），公开 `NVIDIAGameWorks/dxvk-remix` `950fefcdcd93de61fcae03accc44f7c4334df5e8` 与 `GTNewHorizons/Angelica` 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`。公开 Runtime 仅用于核对调用语义。
- **Reference Files** NVIDIA 的 `renderer-core/src/com/nvidia/rtxremix/minecraft/` 下 `light/RetainedLightRegistry.java#beginFrame,touch,endFrame,draw`、`light/BeaconBeam.java`、`sky/SkyLightRenderer.java#update,draw`、`entity/EntitySurfaceMode.java`、`texture/LabPBRConverter.java#blitRoughness,blitMetallic`。客户端 `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/` 下 `light/LightManager.java#ensurePlacedBeaconLight` 与 `terrain/capture/BlockQuadEmitter.java#emitFluidQuads`。配对的 `rtxremix-java/src/com/nvidia/rtxremix/RemixAPI.java`、`rtxremix-java/native/remixbridge.cpp` 与 `rtxremix-java/native/include/remix_c.h`，对照公开 `src/dxvk/rtx_render/rtx_remix_api.cpp` 的材质、灯光和纹理更新入口。Angelica 的 `CeleritasWorldRenderer.drawChunkLayer`、`GLSMTextures.getBoundTextureForServerState` 与宿主 `BlockLiquid.shouldSideBeRendered`、`ItemRenderer.renderItem`、`RenderItem`、`RendererLivingEntity`。
- **Porting Strategy** B 类复用保留灯光、纹理补丁、场景与天空更新顺序。C 类桥接旧版方块面裁剪、贴图图集与 OpenGL 叠加层。E 类按 GTNH 模组的炉体状态、信标层数与染色玻璃、维度提供者提供输入。上游铜信标有朝向、手持和展示实体路径，无法直接提供 1.7.10 金字塔信标和模组机器的发光状态。沿用已配对接口，未修改 JNI 或 Runtime。
- **Required Differences** 旧版水面按材质裁剪，上游按流体身份判断。保留现有接触面几何，仅扩展其输入集合，宿主按流体身份出面后即可移除。旧版附魔与其他叠加层可共用深度状态，取得显式材质语义后可移除纹理判断。旧版图集可能仅读取发光数据，首帧和后续补丁必须尊重同一镜面材质开关。Railcraft 的 `TileMultiBlock.isMaster` 与 Thaumcraft 的 `TileAlchemyFurnaceAdvancedRenderer` 阈值由 2.9.3 本地模组字节码确认，模组接口变化时重新核对。没有可靠状态就不添加炉灯。
- **Tests** 见 `GtnhModTileLightsTest`、`WorldEntityAlphaBlendTest`、`WaterOilContactTest`、`SurfaceReliefTest` 与 [验证记录](BENCHMARKS.md)。修正版完成 JVM 和 RTX 5070 离屏验证，游戏记录对应修复前的两个版本。

## 2026-12-31 · 手持物品图集 PBR

- **Upstream Reference** NVIDIA rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe` 与发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime 2555bbc3、C API 0.19.0），公开 dxvk-remix `950fefcdcd93de61fcae03accc44f7c4334df5e8`，Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`。
- **Reference Files** NVIDIA `renderer-core/src/com/nvidia/rtxremix/minecraft/entity/RemixEntitySubmitter.java` 的纹理集与材质构造、`texture/LabPBRConverter.java#blitNormal,blitRoughness,blitMetallic`、公开 Runtime `src/dxvk/rtx_render/rtx_remix_api.cpp#remixapi_CreateMaterial`、Angelica `MixinTextureMap_ParallelLoad.java` 与 1.7.10 `TextureMap.completeResourceLocation`。
- **Porting Strategy** B 类复用已移植的 AtlasMaterials.Channels.blit 和 EntitySurface。E 类补全 GT 多层物品分类。
- **Required Differences** 1.7.10 共享物品图集的 GL 纹理名，按精灵 UV 选取材质。若宿主改为逐纹理发布完整通道，可移除该拼图适配。沿用实体资源重载和原色回退，不改配对接口。
- **Tests** ItemAtlasPbrTest 及完整 JVM 测试通过，实机待验。

## 2026-12-31 · 手持物品图集动画

- **Upstream Reference** NVIDIA rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime `2555bbc3`、C API 0.19.0），公开 dxvk-remix `fd5615daa85c9710af4ceeeadaba1296958ce308`，Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`。
- **Reference Files** NVIDIA `renderer-core/src/com/nvidia/rtxremix/minecraft/texture/AtlasAnimationForwarder.java` 的 beginAtlasUpload、addPatch、flush、clear（迁移历史 f45bac3）及同包 `versions/1.21.1/minecraft/test/java` 的 AtlasAnimationForwarderTest。公开 Runtime `src/dxvk/rtx_render/rtx_remix_api.cpp#remixapi_UpdateTextureFromMemory` 按批复制输入。Angelica `src/mixin/java/com/gtnewhorizons/angelica/mixins/early/angelica/animation/MixinTextureMap.java#updateAnimations` 和 `MixinTextureAtlasSprite.java#angelica$tickAnimation`。1.7.10 TextureAtlasSprite、TextureCompass 和 TextureClock 的 uploadTextureMipmap。
- **Porting Strategy** B 类。GTNH `client/RemixClient.animateAtlas` 隔离图集。复用 `terrain/AtlasAnimations` 的批量更新和 `AtlasMaterials` 的条带解析与通道生成，在 `client/RemixSession.publishEntities` 刷新。
- **Required Differences** 1.7.10 将物品图集独立拼接，上传时只暴露像素与位置。用图集身份、绑定、渲染线程及精灵矩形确认来源。Angelica 可只推进帧计数，因此随上传冻结伴随图帧号，去重也比较该帧。改用统一 SpriteContents 后可去掉此适配。绕开 TextureUtil 的自定义上传仍待覆盖。
- **Tests** GTNH 2.9.3 离线 reobfJar 及 JVM 405 + 187 通过，含 ItemAtlasPbrTest。未启动游戏。

## 2026-12-31 · 第一人称手臂与独立模型材质

- **Upstream Reference** NVIDIA rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime `2555bbc3`、C API 0.19.0），公开 dxvk-remix `fd5615daa85c9710af4ceeeadaba1296958ce308`，Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`。
- **Reference Files** NVIDIA `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/entity/{RemixFirstPersonPass,MinecraftEntityTextureSource}.java` 的手部采集、loadTexture 和 dynamicTexture；`renderer-core/src/com/nvidia/rtxremix/minecraft/entity/RemixEntitySubmitter.java` 的 tryCreateTextureSet、deriveLabPBRSpriteId 和 populateTextureSet，TextureLifetimeTest 与 aca09af（重载寿命）。公开 Runtime `src/dxvk/rtx_render/rtx_remix_api.cpp#remixapi_CreateMaterial`。Angelica `client/rendering/TextureTracker.getTexture` 和 `entity/MixinTextureManager.angelica$trackBind`。1.7.10 ItemRenderer.renderItemInFirstPerson、AbstractClientPlayer.getLocationSkin、TextureManager.bindTexture、SimpleTexture.loadTexture。
- **Porting Strategy** B 类复用上游纹理标识和分通道优先级。GTNH `terrain/AtlasMaterials.loadHand` 复用 Channels.blit 和 EntitySurface.material。C 类 `client/HandTextureSource`、`WorldEntityCapture.standaloneTexture` 仅为第一人称材质缓存缺失时查找当前纹理。E 类沿用 AutoPbrClassifier。
- **Required Differences** 旧版实体批次可以只有 GL 名。Angelica TextureTracker 返回对象而不提供统一资源名，Forge 也无相同索引。共用 TextureManagerAccessor 与现有 AbstractTextureAccessor，读取已分配 ID，避免触发新分配。若宿主统一按资源名提交可移除反查。世界实体先导入同一贴图时，首次手部接入可补一次像素读取，复用原颜色句柄。原生接口与默认接管判定不变。
- **Tests** 2.9.0、2.9.3 每组 410 + 187，HandTextureSourceTest、ItemAtlasPbrTest、重混淆与两组离屏合成通过。未做实机 PBR 验收。

## 2026-12-31 · P0-3 隐藏手部时的玩家投影提前提交

- **Upstream Reference** NVIDIA rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime `2555bbc3`、C API 0.19.0），公开 dxvk-remix `fd5615daa85c9710af4ceeeadaba1296958ce308`，Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`。 对照 Angelica 2.2.43 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`，NVIDIA 玩家投影历史 `f45bac3daf623d5b7f101308d99154f14e819b2f`。
- **Reference Files** NVIDIA `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/{RemixRenderer,entity/RemixEntityPass,light/FirstPersonShadowModelPlacement}.java` 的 finishFrame、captureOffFrustum、玩家避光偏移，以及 `renderer-core/src/com/nvidia/rtxremix/minecraft/entity/RemixEntitySubmitter.java#baseCategoryFlags`。公开 Runtime `src/dxvk/rtx_render/rtx_remix_api.cpp` 的第三人称分类。Angelica `src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer.java#drawChunkLayer`、ModelPartBatcher 和 GLSMAttribStack。1.7.10 RenderGlobal.renderEntities、RenderManager.cacheActiveRenderInfo、RenderPlayer.doRender、ModelBiped.render。
- **Porting Strategy** B 类沿用 OffFrustumEntityPass.sweep、FirstPersonShadowModelPlacement、隐藏玩家分类和原有实体提交。C 类 `src/main/java/com/nvidia/rtxremix/gtnh/client/{RemixSession,OffFrustumEntityPass,EarlyPlayerShadow,WorldEntityCapture,EarlyEntityProbe}.java` 在 Angelica 地形绘制前临时准备本帧玩家视角，验证皮肤、六个基础部件、其他可观察批次和实际提交数量。
- **Required Differences** 旧版地形 Pass 0 早于 RenderGlobal 设置派发器，F1 只隐藏第一人称手部，不能推断玩家模型已提交。借用同一世界已初始化的 RenderManager，恢复相机、Forge pass 和 GL 状态。未完成时撤销暂存，保留晚期分派及 GPU 回退。统一宿主场景遍历后可移除双阶段检查。未改 Runtime、默认投影或接管范围。
- **Tests** EarlyPlayerShadowTest、EarlyEntityProbeTest、双版本 JVM 与重混淆、离屏合成通过。派发器事件和真实投影需 5070 验证。

## 2026-12-31 · 修复图集嵌套类的 LWJGL3ify 重写

- **Upstream Reference** GTNewHorizons/lwjgl3ify 3.0.42 `9de770ffe669b1b3912ae7e972e9da3bc0ac8653` 与 3.1.0 `b2545808e6e6a50f8b7f84a0388532a9d4076f61`。沿用上节 NVIDIA 材质通道及发行配对。
- **Reference Files** 两版 `LwjglRedirectTransformer.java#visitAnnotation`、`api/Lwjgl3Aware.java` 与本地 `AtlasMaterials.Channels.blit`、`loadItemSprites`、`load`。
- **Porting Strategy** E 类宿主兼容。将错落在 SpriteRect 上的类标记移回 Channels，保持贴图通道和参数原样。
- **Required Differences** 逐类改写不继承外层注解。只有移除 LWJGL2 到 lwjglx 的替换器，或不再直接访问 MemoryUtil 时才能取消该标记。
- **Tests** 在 5070 隔离机房复现 `432a33f` 首先失去物品 PBR，接着地形在同一位置抛出 `NoClassDefFoundError: org/lwjglx/system/MemoryUtil` 并停用 RTX。发行包中 28 个引用 LWJGL 系统接口的类由 1 个缺失降至 0 个。加入显式扫描嵌套类的 ItemAtlasPbrTest，604 项 JVM 测试通过。

## 2026-12-31 · 普通机房的第一人称检查点

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`，Runtime 2555bbc3，C API 0.19.0。
- **Reference Files** `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/` 下 `entity/RemixFirstPersonPass.java#capture`、`RemixRenderer.java#submitFrame`、`compositeHostOutput` 和 `renderAdditionalHostPasses`，以及 `mixin/WorldRendererMixin.java#rtxremix$skipVanillaTerrainLayer`。
- **Porting Strategy** C 类。沿用同帧采集、RTX 提交、宿主最终输出的顺序。在只保留宿主深度的普通机房，复用已有 `DirectFrameProof` 分区检查，允许第一人称检查独立于普通地形分区。两个实验开关各自保持默认关闭。
- **Required Differences** Forge 手部与其他晚期颜色写入共用目标。只允许当前帧已接管的手部在有对应深度的位置局部否决。越界、无对应手部的负深度和无效透明度继续否决整帧证明。手部检查通过仍走原混合着色。分块颜色与手部检查同时使用时共享手前颜色读取，整块 RGBA 相同仍检查手部深度。宿主层完全迁至上游回调后再移除。
- **Tests** `tools/fixtures/RenderOwnershipProbe.java#verifyHandOwnership` 覆盖不带模型或光学遮罩的降分辨率手部、晚期改色后还原、负深度越界、手部仅写颜色或仅写深度。详见 BENCHMARKS.md。

## 2026-12-31 · 水面深度与透明玻璃镂空分开处理

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`。GTNewHorizons/Angelica `dc59b57c7d7c4754f143da9f02713de65c066972`。
- **Reference Files** 上节 NVIDIA `WorldRendererMixin.java#rtxremix$skipVanillaTerrainLayer`、`RemixRenderer.java#compositeHostOutput`。Angelica `src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer.java#drawChunkLayer` 依次提交当前层的各个 pass。
- **Porting Strategy** C 类。保留透明层归属与同帧前后深度，在已完整接管的单次纯水深度绘制旁单独生成镂空玻璃遮罩，复用 `GeometryDepthMask.renderPhysicalTranslucency` 的裁剪和缓存。GPU 证明和合成共用 `waterClearFront`。纯镂空玻璃、无宿主透明层时也允许第一人称检查点，仍走玻璃专用判断。
- **Required Differences** 1.7.10 的镂空玻璃与透明层分开提交。仅深度严格变近表示有水。与玻璃等深时按原水先画、GL_LESS 的规则保留水。透明层内混合玻璃与水、未完成、未知或额外宿主绘制、遮罩不可用、潜水和 DH 继续完整重画或宿主回退。上游接管全部透明材质后可以移除此适配。
- **Tests** `TranslucentDrawListTest` 逐个覆盖各归属状态的 128 种组合，`FramePathStatsTest` 独立计数。`RenderOwnershipProbe.verifyWaterAndClearGlass` 在 D24、D32F 下对照完整遮罩和分离遮罩，覆盖检查透明度与直出两条路径、前后遮挡、等深水面散射、晚期叠加和失效的深度对。

## 2027-01-01 · 降水与手部的深度和颜色副本

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`，Runtime 2555bbc3，C API 0.19.0。公开 dxvk-remix `fd5615daa85c9710af4ceeeadaba1296958ce308`。Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`。
- **Reference Files** NVIDIA `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/` 下 `RemixRenderer.renderAdditionalHostPasses`、`gl/MinecraftOpenGlGraphicsIntegration.compositeOutput`、`weather/RemixWeatherRenderer.renderRain/renderSnow`。本地 `RemixSession.compositeOpaque`、`TerrainComposite.checkpointBeforeHand/draw`、`ReadOnlyHostDepth.begin` 及 `rain_refraction.fsh#main`。
- **Porting Strategy** B 类。按上游区分雨折射与雪的输入。沿用同帧预存世界深度与只绑定颜色的临时 FBO。降水存在且已画手时也允许只读手部深度。纯雪跳过原生天空合成后的折射颜色副本。
- **Required Differences** GTNH 手部会先清深度，降水仍需独立的世界深度与当前手部遮挡。无手、写深度、附件不兼容或禁用借用时保留原有副本。混合雨雪只要有一批雨就保留原生天空或宿主天空颜色。若降水以后改为采样新输入，须同步更新输入判断。
- **Tests** 本轮按要求只做源码和差异审阅，未编译、未运行测试。待复核普通雨、纯雪、混合降水和 F1，分开核对 weatherBorrowedHandDepth 和 weatherColorCopies。

## 2027-01-01 · 离散动画部件的深度遮罩

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`，Runtime 2555bbc3，C API 0.19.0。公开 dxvk-remix `fd5615daa85c9710af4ceeeadaba1296958ce308`。Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`。
- **Reference Files** NVIDIA `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/` 下 `mixin/BlockEntityRenderDispatcherMixin.rtxremix$captureBlockEntityInPlace`、`entity/RemixBlockEntityPass.capture/submit`、`entity/RemixEntityPass.captureOffFrustum`。本地 `RemixSession.prepareShapeDepth`、`GeometryDepthMask.renderShapes/ShapeBatch.collectPartial`、`ShapeDepthRegion.project`。
- **Porting Strategy** C 类。保留同帧捕获与实体提交。GTNH 静态视角的局部遮罩修复仍使用原投影、深度测试和缓存失效条件。相隔较远的变化可独立清理至多四块区域，对所有区域共用一份重放列表。
- **Required Differences** GTNH 还需将实际宿主遮挡与提交模型匹配。单一包围矩形可把相距很远的模型中间的整片区域也清掉。各变化的旧、新覆盖范围均先清深度。重放仅写深度，使用 GL_LESS，间隙中的未变化对象已有最近深度。区域过多时退回原包围矩形，面积或指令数超限、投影失败时保留整层重放。宿主不再依赖遮罩后可移除。
- **Tests** 本轮按要求只做源码和差异审阅，未编译、未运行测试。待用 RenderOwnershipProbe 对照相距远的运动部件、重合遮挡物、离场、镜头跨越近裁面及裁剪状态恢复，核对逐像素深度和图元数。

## 2027-01-01 · 可见区段局部变更时缩小遮罩重放

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`，Runtime 2555bbc3，C API 0.19.0。公开 dxvk-remix `fd5615daa85c9710af4ceeeadaba1296958ce308`。Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`。
- **Reference Files** NVIDIA `renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/ChunkManager.draw`、`versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.rtxremix$skipVanillaTerrainLayer`。Angelica `src/main/java/com/gtnewhorizons/angelica/rendering/celeritas/CeleritasWorldRenderer.drawChunkLayer`。本地 `SectionDepthBuffers.Page.write/release`、`GeometryDepthMask.SectionMask`、`renderWater/renderLeaves/renderTranslucentFallback/renderPhysicalTranslucency`。
- **Porting Strategy** C 类。RTX 常驻区段提交顺序不变。把上一节的保守投影与变化区域复用于同视角深度遮罩。比较区段网格对象身份，包含旧位置与新位置。删除对象后仍重放所有可能露出的当前遮挡物。
- **Required Differences** GTNH 需要另一份深度覆盖信息，区段释放后页缓冲区可复用。旧网格只读 CPU 边界，绝不重发旧缓冲。层、扩张、视角、远平面、尺寸及状态均须相符。少于 32 个可见网格、未决包围盒、变化区段过多、重放超过半数或修改面积超过四分之一时沿用原处理。颜色分类需同步清理两附件，单矩形并保持水、有色玻璃、镂空玻璃次序，另需开启 `partialOpticsDepth`。不影响 DH 远水。
- **Tests** 本轮按要求只做源码和差异审阅，未编译、未运行测试。待对照插入、替换和删除网格、页内地址回收、雨天玻璃、动态液面与未知范围，分开核对遮罩更新次数、跳过的可见网格和实际图元。

## 2027-01-01 · 按需创建实体深度缓冲

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`，Runtime 2555bbc3，C API 0.19.0。公开 dxvk-remix `fd5615daa85c9710af4ceeeadaba1296958ce308`。Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`。
- **Reference Files** NVIDIA `renderer-core/src/com/nvidia/rtxremix/minecraft/entity/RemixEntitySubmitter.java#submitEntity/createMeshWithMaterial`、`asset/RemixMeshStore.java` 与 `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/entity/RemixFirstPersonPass.capture`。本地 `EarlyEntityProbe.stage`、`WorldEntityCapture.capturePart/captureEarlyPart`、`RemixEntitySubmitter.publish/mesh`、`MeshUploader.prepareIndices/buildDepth`。
- **Porting Strategy** B 类。沿用按材质、网格和分类提交的原生实例。视野外投影、手持物品和仅用于提前提交的部件不使用晚期遮挡重放，允许省去各自首次上传的 GL 深度缓冲和深度位置展开。
- **Required Differences** 同一网格可能稍后进入世界，甚至在同一帧被其他实例使用。首次需要时从同一不可变顶点数据建立深度，不重建原生网格。四边形与三角形共用现有索引和绕序。深度尚未建立时不能凭网格常驻跳过宿主颜色。原生接管全部遮挡后可移除额外缓冲。
- **Tests** 本轮按要求只做源码和差异审阅，未编译、未运行测试。待检查手持转掉落、视野外转入、提前提交转晚期回退、透明空层、材质失效和资源释放。区分推迟创建与彻底省去的上传。

## 2027-01-01 · P0-3 · 实体多材质层共用位置缓冲和相同姿态的遮罩命令

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`，Runtime 2555bbc3，C API 0.19.0。公开 dxvk-remix `fd5615daa85c9710af4ceeeadaba1296958ce308`。Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`。
- **Reference Files** `renderer-core/src/com/nvidia/rtxremix/minecraft/entity/RemixEntitySubmitter.java` 的 `submitEntity`、`createMeshWithMaterial`、`HashedMeshKey.equals` 和 `asset/RemixMeshStore.java`。本地 `RemixEntitySubmitter.mesh/invalidateMaterials/forgetMeshes`、`WorldEntityCapture.collectSubmittedDepth`、`EntityDepthMeshes`、`GeometryDepthMask.ShapeBatch`。
- **Porting Strategy** C 类。保留上游按材质独立提交的 RTX 网格，只在 GTNH 晚期纯深度遮罩按展开三角形的完整位置位模式、顺序和绕序共用 VBO。每个驻留网格对应一次持有和释放。
- **Required Differences** 上游没有这张宿主遮罩。会话内最多保留 4 MiB 坐标，超限或无有效包围盒时独立上传。上次槽位只是提示，当前批次中网格对象和完整裁剪矩阵都一致才省一条命令。关闭 `rtxremix.gtnh.reuseEntityDepth` 恢复独立上传并保留重复部件。
- **Tests** 本轮按要求只做源码和差异审阅，未编译、未运行测试。待对照同形异材质、异姿态、释放后缓冲名复用、换肤与世界退出。计数为上传和入队前的部件，不能视为 GPU 调用数。

## 2027-01-01 · P0-3 · 机器区块变动时保留静止模型的深度

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`，Runtime 2555bbc3，C API 0.19.0。公开 dxvk-remix `fd5615daa85c9710af4ceeeadaba1296958ce308`。Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`。
- **Reference Files** `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/RemixRenderer.java` 的 `submitFrame` 和 `renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/ChunkManager.java` 的 `draw`。GTNH `RemixSession.prepareShapeDepth`、`GeometryDepthMask.renderShapes/includeChanges`、`ShapeBatch.collectPartial`。
- **Porting Strategy** C 类。只在原有混合遮罩中处理机器区块发生局部替换而可见模型完全未变的帧。保留原来的区块提交和实例绘制，合并旧新投影，只重放涉及区域的机器及模型。等长区块表按实际改变的槽位计算上限。
- **Required Differences** 同帧区块和模型一起变动、视角或 Forge 扩张改变、投影不可信、重放超过一半或可见数量不足，均全量重画。按对象身份追踪，名称重用不是命中。旧模型的投影按需计算，不修改 RTX 资源。
- **Tests** 本轮按要求只做源码和差异审阅，未编译、未运行测试。待核对静止箱体前后机器替换、移除后露出遮挡物、不规则视口和同时移动模型的全量回退。

## 2027-01-01 · P0-3 · 混合帧只写出手部检查点之后变动的颜色块

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`，Runtime 2555bbc3，C API 0.19.0。公开 dxvk-remix `fd5615daa85c9710af4ceeeadaba1296958ce308`。Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`。
- **Reference Files** `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/RemixRenderer.java` 中的 `submitFrame`、`compositeHostOutput`、`renderAdditionalHostPasses`。本地 `TerrainComposite.draw/checkFrameTiles` 和 `DirectFrameProof.copyChangedHandTiles/dispatch`。
- **Porting Strategy** C 类。延用宿主同帧合成，借用原有分块计算、颜色比较、SSBO 和延迟统计。新增的复制模式只比较手部检查点与当前 RGBA8，按块原样保留差异，不做射线验证。
- **Required Differences** `rtxremix.gtnh.sparseHybridHandColor` 默认关闭，独立于直出的 `sparseHostColor`。要求手部前快照、可借深度、无区块表争用。需要完整宿主颜色的天气继续全量复制。该模式把验证头置无效，片段着色器直出组数恒为零。失败后恢复整幅复制。
- **Tests** 本轮按要求只做源码和差异审阅，未编译、未运行测试。待对比混合场景有无变色、仅 alpha 变化、手部深度写入、遮挡、降雨、非整块尺寸和直出交替。单列 `hybridColorFrames`、`writtenHybridTiles` 和 `sampledHybridTiles`。

## 2027-01-01 · P0-3 · 镂空玻璃全在视锥外时避免重放单一透明层

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`，Runtime 2555bbc3，C API 0.19.0。公开 dxvk-remix `fd5615daa85c9710af4ceeeadaba1296958ce308`。Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`。
- **Reference Files** `renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/ChunkManager.java#draw`、`versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java#rtxremix$skipVanillaTerrainLayer`。GTNH `RemixSession.prepareDeferredTranslucentComposite`、`GeometryDepthMask.outsideView/meshInFrustum` 和 `DeferredTranslucentPass.depthSource`。
- **Porting Strategy** C 类。保留与实际提交相同的 Pass 1 对象及材质分类，只检查独立的镂空玻璃。所有包围盒均有效且被同一光栅视锥剔除时，继续使用现有的同帧单材质深度。
- **Required Differences** 沿用默认关闭的 `reuseWaterPassDepth` 或 `reuseGlassPassDepth`。不因空的遮罩结果判定不可见。透明层混合材质、未接管、未覆盖、缺少深度配对和可见镂空玻璃仍由原逻辑处理。
- **Tests** 本轮按要求只做源码和差异审阅，未编译、未运行测试。待对照玻璃贴近视锥边缘和重新进入画面、失效包围盒、纯水和纯玻璃材质分类。命中计入 `offscreenCutoutFrames`，它是单材质复用的子集。

## 2027-01-01 · P0-3 · 天气颜色副本省略时保留其他纹理绑定

- **Upstream Reference** NVIDIAGameWorks/rtx-remix-minecraft `106a11a1be95714b9321a28eec35bbcdff5f9abe`，发行配对 `bf4d8711020e01953bed13fa0eb13122ae79190e`，Runtime 2555bbc3，C API 0.19.0。公开 dxvk-remix `fd5615daa85c9710af4ceeeadaba1296958ce308`。Angelica 2.2.53 `dc59b57c7d7c4754f143da9f02713de65c066972`。
- **Reference Files** `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/RemixRenderer.java#renderAdditionalHostPasses`，GTNH `RemixWeather.draw/drawInstanced/drawQuads`。
- **Porting Strategy** C 类。在现有天气合成中只改变 GL_TEXTURE_2D，连续使用同一降水贴图时不重复绑定。
- **Required Differences** 无宿主颜色时，对整个单元绑定零会影响其他目标。逐单元保存原有二维绑定与采样器，退出时恢复活动单元，保留天气批次的顺序和数量。
- **Tests** 本轮按要求只做源码和差异审阅，未编译、未运行测试。待对比纯雪、雨雪切换和同纹理单元上其他目标的恢复。

## 2027-01-02 · P0 第二批隔离集成（A–J，`gemini/p0-r2-integration`）

- **Upstream Reference**: `NVIDIAGameWorks/rtx-remix-minecraft` `106a11a1be95714b9321a28eec35bbcdff5f9abe`；发行配对接口 `bf4d8711020e01953bed13fa0eb13122ae79190e`（Runtime `remix-main+2555bbc3`，C API `0.19.0`）；公开 `dxvk-remix` `fd5615daa85c9710af4ceeeadaba1296958ce308`（稀疏采样预门控参考 `98b84ec85ecafc8a75d63e85e855987f5b078c0c`）；`Angelica` `dc59b57c7d7c4754f143da9f02713de65c066972`（任务 H 另对照 `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`）。
- **Reference Files**: 各任务独立记录已列明具体上游文件与方法，统一索引如下：
  - A（`8dd4a81792d0742a3edc31ad4105fe647a062878`, `07a565623282c8e992fb27897277e68220c5337d`）：[docs/p0/20270102-r2-A.md](docs/p0/20270102-r2-A.md)
  - B（`472020b5a6377a8192db5a102ec6e345cb5d5e23`）：[docs/p0/20270102-r2-B.md](docs/p0/20270102-r2-B.md)
  - C（`d99039afc058496943c230b949fa96f92801a214`）：[docs/p0/20270102-r2-C.md](docs/p0/20270102-r2-C.md)
  - D（`56f38f445def4fce8f295ee636b04e865d46c2f4`）：[docs/p0/20270102-r2-D.md](docs/p0/20270102-r2-D.md)
  - E（`1a34750bf695b9ac9472c0b37e095c568c0abf49`, `1f4a92ac32e400ca72d663f26d1c2ce4a3a06513`）：[docs/p0/20270102-r2-E.md](docs/p0/20270102-r2-E.md)
  - F（`7a26f0fed0b3622a6718b015c5438746a420ccab`）：[docs/p0/20270102-r2-F.md](docs/p0/20270102-r2-F.md)
  - G（`8ae696c70f1c415d353e530ec356fba52659e73e`）：[docs/p0/20270102-r2-G.md](docs/p0/20270102-r2-G.md)
  - H（`63a00017522785a52437a9616e137c585db4f5e0`）：[docs/p0/20270102-r2-H.md](docs/p0/20270102-r2-H.md)
  - I（`281154a1bd716f548c5bc33579343356e4be3078`）：[docs/p0/20270102-r2-I.md](docs/p0/20270102-r2-I.md)
  - J（`1d8a83fcfdba5841b22851e8135e5652de7b92fe`）：[docs/p0/20270102-r2-J.md](docs/p0/20270102-r2-J.md)
- **Porting Strategy**: 隔离集成基线为 `2890643e1cd719b1bd63da85d55917b6067dfb3f`（已核验 `411005e4833a6f2d25616ba7bf1fb9f8da753bc6` 为祖先），按 `A → C → B → D → E → F → G → H → I → J` 使用 `--no-ff` 独立合并，无冲突，各主题保持独立可回退。所有新增实验开关保持默认关闭。
- **Required Differences**: 1.7.10 宿主 OpenGL 混合深度遮罩、分页区段/独立实体缓冲复用、Angelica 全局箱子边界与带边图集上传、单 Pass 1 光学深度差及无 C API GPU 调度回读均按各自边界保守适配；缺证据时同帧回退。
- **Tests**: 集成树 JVM 单测 `245/245`（`renderer-core`）+ `539/539`（root）= `784/784` 全通过；Python 3.12.14 `test_compare_p0runtime.py` `9/9` 通过（含脱敏反例目录）；离屏 GPU 集成探针 `34/34` 通过（含 `RenderOwnershipProbe` 默认与混合、16/16 `DepthReview`、`MixedDepthSequence` 及各任务专项探针）。实机视觉与帧时间尚未验收。

## 2027-01-02 · P0 第二批跨任务复审

**Upstream Reference**　复核 `NVIDIAGameWorks/rtx-remix-minecraft` 的 `106a11a1be95714b9321a28eec35bbcdff5f9abe` 与 `NVIDIAGameWorks/dxvk-remix` 的 `fd5615daa85c9710af4ceeeadaba1296958ce308`。发行接口仍以 `bf4d8711020e01953bed13fa0eb13122ae79190e` 配对的 Runtime `remix-main+2555bbc3` 和 C API `0.19.0` 为准。宿主按 `GTNewHorizons/Angelica` 2.2.53 的 `dc59b57c7d7c4754f143da9f02713de65c066972` 复核。

**Reference Files**　沿用本页 A 至 J 的逐文件映射。追加核对以下调用点。

- 上游 `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/` 下的 `mixin/WorldRendererMixin.java` 中 `renderSnowAndRain` 注入点、`weather/RemixWeatherRenderer.java` 的 `beginCaptureFrame/capture/render`、`RemixRenderer.java` 的 `renderBlockEntityInPlace`、`entity/RemixBlockEntityPass.java` 的 `capture/submit` 和 `benchmark/BenchmarkController.java` 的 `onFrameEnd/captureFrame`。
- 上游 `renderer-core/src/com/nvidia/rtxremix/minecraft/` 下的 `entity/RemixEntitySubmitter.java` 的 `submitEntity`、`terrain/ChunkManager.java` 的 `draw` 和 `terrain/TerrainLight.java` 的 `shouldDraw/thresholdFor`。
- Angelica `src/main/java/com/gtnewhorizons/angelica/` 下的 `render/WeatherRenderer.java` 的 `WeatherBatch.draw`、`rendering/celeritas/CeleritasWorldRenderer.java` 的 `renderBlockEntityList` 和 `rendering/TileEntityRenderBoundsRegistry.java` 的 `classify`。

**Porting Strategy**　沿用同帧采集和提交顺序、可达性筛选与测量窗口。灯光预算属于 B 类适配。E、F、G、H 的宿主绘制保护属于 C 类，J 的离线日志校验属于 E 类。前述字母分类与任务编号分开使用。

**Required Differences**　1.7.10 允许同帧出现多个天气目标，双箱两半可分属不同区段，玩家皮肤也可能在两次提前采集之间失效并重用纹理名。仅复用经当前目标和当前派发确认的内容。宿主能统一提交、保证纹理代际并提供完整的同帧覆盖信息后，可移除对应保护。透明遮罩的缓存命中无法从输入列表长度推断，改用实际绘制计数。Runtime 未提供的 GPU 执行信息保持未知。

**Tests**　定向回归覆盖异目标和嵌套异常、双箱缺失主箱和反序派发、同名皮肤重传、透明遮罩命中与回退、采样证据缺失和冲突。完整数据见 [交接记录](GEMINI_HANDOFF.md) 和 [离屏结果](BENCHMARKS.md)。未执行游戏内验收。
