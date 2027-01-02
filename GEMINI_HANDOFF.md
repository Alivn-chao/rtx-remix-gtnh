# Gemini → Codex 专项开发交接文档 (`GEMINI_HANDOFF.md`)

## 2027-01-02 · 接手 `232f7fe` 完成售货机面板与夜间植被修复并实机验收

已在 `232f7fe` 基础上完成并实机验证两项收口修复（未采用 `b455080`）：
1. **Angelica `SpritePadding.uploadPadded` 全链路适配 + `VendingPanel`**：`AtlasMaterials`/`AtlasAnimations` 对 `indicators`、`animatedPbr`、`animatedAutoPbr`、`itemSprites` 及 `VendingPanel` 全部改用与对称 padding 无关的中心键 + `resolvePadding`/`extractInnerArgb`，初始拼接通过 `SpriteExtension.angelica$getGutterWidth()` 填充边界并保证后续带边上传（实机 `gutter=8`、`32x32` 外区 / `16x16` 内区，支持 mip 0..6）持续合成不透明面板同时保留原始发光遮罩。
2. **夜间草/树叶/花朵自动散射收窄**：`AutoPbrClassifier.classifySubsurface` 移除 `SSS_FOLIAGE`/`SSS_CROP_FLOWER` 程序化薄片散射（保留雪/蜂蜜/史莱姆/紫水晶/菌光体/蜡/实心蘑菇块与手工 LabPBR `_s`/`_sss`）。

GTNH 2.9.3 实机 QA（`fix_vending_grass_v1`，9 场景 + 1:1 PNG ROI）全部通过，正式包已构建审计并部署至 293 `mods/`。

## 2027-01-02 · 7b73527 独立复核

接手 `codex/fix-vending-night-grass` 最新提交，末笔为未通过实机的售货机实验，可替换。优先重放 Angelica 2.2.53 的 SpritePadding.uploadPadded → TextureUtilMixin → AtlasAnimations。mip 4 下 16×16 内区外加每边 16，位置各减 16，外区 48×48 可能绕过 VendingPanel.albedo 和按原点查找的发光动画。检查普通和带边上传、完整四帧、独立发光遮罩与非目标图标。再核对 GT 面板几何及同面覆盖、夜间树叶花朵暂亮和剩余模组特效。一次隔离启动已用完，继续离线，不动正式 293、存档与主线。

> [本地七轮优化记录](LOCAL_2555BBC3.md) · 历次交接和复核结果按日期记录。

## 2027-01-02 · P0-3 机器区段替换与动态模型同帧局部深度修复（`gemini/p0-mixed-depth-repair`，基线 `8d84d67`）

- **任务来源与范围**：承接 `review-411005e-20270102/ANTIGRAVITY_P0.md`，仅解决 `GeometryDepthMask.renderShapes` 在机器区段替换（`changedSections`）与动态模型变化（`!sameModels`）同帧发生时退回整张深度遮罩重画的问题。基于 `origin/codex/gtnh-rtx-remix` `8d84d67a4aaf424b3c1f4fd10c29a4ee1cfab7d9` 在独立工作树 `rtx-p0-mixed-depth-repair` 开发，未混入 `411005e` / `b455080`，未改动画质、灯光、反弹次数、分辨率或 `GOAL.md` 整体完成标记。
- **核心改动**：
  1. `GeometryDepthMask.java`：新增默认关闭的实验开关 `-Drtxremix.gtnh.mixedShapeDepthRepair=true` 及包级策略函数 `canRepairShapes(...)`（同时尊重 `partialShapeDepth`、`reuseSectionDepthMasks`、`reuseShapeDepthMasks`）；在 `renderShapes` 中将区段旧/新投影与模型旧/新投影合入同一 `ShapeDepthDamage`（分离变化保持多矩形清除，跨脏区遮挡者按序单次重放），绘制成功后同步更新 `recordSectionLayer` 与 `cachedShapes.replaceChanged`，失败或抛错时立即 `invalidateCache()`；在 `includeChanges`（`recycledStandaloneBuffer`）与 `ShapeBatch.collectPartial`（`ShapeDraw.recycledBuffer` + `ShapeDraw.same` 包围盒校验）对同槽与跨槽复用的独立 GL 缓冲编号保持保守整帧回退，同时允许 `SectionDepthBuffers.Page` 分页多绘制替换走局部修复；补充单帧 `lastSectionDrawCalls` / `lastShapeDrawCalls` / `lastDrawCalls` / `lastSubmittedSections` / `lastQueuedShapeParts` 与 `mixedShapeMasks` 计数。
  2. `RemixSession.java`：`/rtxremix status` 在 `mixedShapeMasks() > 0` 时附加混合区段+模型深度修复计数。
  3. `GeometryDepthMaskTest.java`：新增 4 项纯 JVM 回归测试，覆盖开关默认关闭与三项复用开关组合、独立复用 GL 缓冲拒绝与分页缓冲放行、区段+模型合并脏区（跨脏区模型仅重放一次、增删位移快照推进、同槽复用缓冲拒绝）及跨槽复用模型 GL 缓冲拒绝。
  4. `tools/fixtures/RenderOwnershipProbe.java`：完整保留全部既有断言（包括 `verifyMovingShapeOverSections` 第 5 帧 65 图元保守回退），在 OpenGL 4.5 Core 与 Compatibility 两条路径新增永久回归 `verifyMixedSectionAndModelDepthRepair(false/true)`，覆盖分离/重叠混合变化及静止帧零绘制、前景区段移除露出后方同网格模型与跨脏区静止模型单次重放、模型增删/索引位移（含 `1→0` / `0→1`）、同网格不同姿态、独立区段/模型复用 GL 缓冲编号保守回退、分页 `DepthStorage` 混合修复、变化无界/非有限矩阵回退、非标准 `GL_DEPTH_CLAMP` 与宿主 scissor 恢复，以及绘制后 `recordSectionLayer` 抛错失效缓存与下一帧完整恢复。
- **验证结果与干净构件**：
  - **发布包**：`build/libs/rtxremixgtnh-0.1.0-alpha.1.jar`，SHA-256 `CF3C56EA00C0AFBBB9FE66CD0D5060B0CC6747F365C6167915AAC323460C5011`，JAR 内容扫描确认零测试/QA/夹具/日志类。
  - **离线单元测试**（JDK 25，`.\gradlew.bat --offline --no-daemon :renderer-core:test :test :reobfJar`）：`658/658` 全通过（`renderer-core`: 48 类 228 项；root `:test`: 69 类 430 项；0 失败/错误/跳过）。
  - **RTX 5070 离屏验证**（`4.5.0 NVIDIA 621.24`，详表见 [BENCHMARKS.md](BENCHMARKS.md#2027-01-02-p0-3-机器区段与动态模型同帧局部深度修复离屏验证)）：
    - `MixedDepthBaseline`（`Forge=false` & `Forge=true` 一致，全帧 `mismatch=-1`）：开启 `mixedShapeDepthRepair=true` 后 `mixed-apart` 硬件图元 `65 → 9`（−86.2%，独立缓冲 GL 绘制 `33 → 5`，提交区段 `32 → 4`，分页路径 GL 绘制 `2`，`splitTotal=1`），`mixed-overlap` `65 → 7`（−89.2%，独立缓冲 GL 绘制 `33 → 4`，提交区段 `32 → 3`），随后静止帧 `0` 图元/`0` 绘制，额外缓冲上传 `0`；默认 `mixed=false` 与 `partial=false` / `reuseShape=false` / `reuseSection=false` 均严格回退 `65` 图元。
    - 全量 `RenderOwnershipProbe`（Core 4.5 + Compatibility 4.5）：在默认 (`mixed=false`)、`mixed=true`、`partial=false + mixed=true` 三组条件下全部 `RC=0`。
- **尚未验证项（诚实边界）**：
  - 未启动游戏，尚未在 RTX 5070 实机 GTNH 2.9.3 基地（含活跃 GregTech 机器、箱子、实体、Angelica 与纯 Forge 实机路径）验证视觉表现、运行期 GPU/CPU 计时或游戏 FPS/P95/P99；因此 `rtxremix.gtnh.mixedShapeDepthRepair` 维持默认 `false`，待 Codex 审查及实机测试后再决定是否调整默认值。

## 2027-01-01 · P0 与视觉工具复核

`gemini/visual-opt-tools-pack` 的 `68c8b9d` 已包含 `codex/p0-jan01-render-reuse` 的 `b951770`。按 `2fe3346` 与主线 `7a405c2` 的共同历史合并，两边提交都保留。唯一文本冲突为 `GtswnWirelessPass`。

- `e6349a8` 将缓存网格交给原有可回滚批次。节点改变、视点原点变更、世界卸载及资源重载分别触发替换或释放。失败注入验证宿主回退和删除重试。
- `9f4bbb7` 保护现有后处理设置，在同一次修改中合并 AutoPBR 和 Auto-SSS 的图集重载请求。自定义天气和立体模式保留宿主绘制，基准命令拒绝无效时长。
- `5ddbeaa` 覆盖三角形和四边形的延迟深度、姿态与缓冲重用、局部修复边界、天气深度借用和同坐标区块替换。

使用 JDK 25、GTNH 2.9.3 依赖和离线 Gradle 重跑 `:renderer-core:test` 与 `:test`。117 个测试类中 228 + 426 项通过，失败、错误、跳过均为 0。旧版 `visual_opt_tools_v1` 的四个场景只作为分支记录，本轮未启动游戏。

## 2027-01-01 · Codex 合并前复核

集成提交 `129397f` 保留了图集分支 `bbb4e39` 和 GTSWN 分支 `91b8a4f` 的历史。两者共同基于 `51d6cde`，包含主线 `130a0b9` 之后的 9 个手持物品 PBR 和 P0 相关提交。合并时只有 4 份文档存在冲突，两个分支的运行时代码均原样保留。

首次运行通过 637 项。长存档计时断言将 `0.35f` 和双精度字面量混用，且误差限小于该时间戳的可表示间隔。`a0e1b66` 用实际输入和 `Math.ulp` 校验差值，并分别用 `0.32f` 和 `0.35f` 检查 60 Hz 刷新阈值两侧。此修正仅涉及测试。

使用 JDK 25 和 GTNH 2.9.3 依赖重新运行 `:renderer-core:test` 和 `:test`。115 个测试类共 638 项全部通过，核心模块 219 项，整合模块 419 项，失败、错误和跳过均为 0。未启动游戏，尚未验证连续资源重载的显存变化和 GTSWN 实机画面。

## 2027-01-01 · 上游 #172 块图集纹理持久化与资源重载显存优化（`gemini/atlas-reload-172`，基线 `51d6cde`）

- **任务目标与范围**：独立移植 NVIDIA `rtx-remix-minecraft` PR #172（`aca09afafe4e779d940c80fcac97d4b5daa51996`，严格区分于 #173 `e5a631c`）的**块图集纹理持久化**机制，仅覆盖块图集 8 通道（`atlas_albedo` + 可选 `atlas_normal` / `atlas_height` / `atlas_roughness` / `atlas_metallic` / `atlas_emissive` / `atlas_sss` / `atlas_sss_albedo`）；不触碰实体、物品图集、手持物、粒子、GTSWN、P0 合成与 Runtime。
- **分支提交记录**
  - `gemini/atlas-reload-172` 从 `51d6cde` 开始，最新提交为 `bbb4e39`。
  - Commit 1：`a77a62f8dd4df9a70cd1a8fbfdf479ed284e0e8e` — `feat(atlas): port #172 persistent block atlas textures across reloads`
  - Commit 2：`5fad8d8be09a233bff8ca9f3482978910d6b4cfb` — `test(atlas): add persistent texture reload, reference guard, and animation tests`
  - Commit 3：`1840e461b60458546be7da38172c665e8b50cf31` — `docs(atlas): record #172 upstream mapping, compatibility, progress, and Codex handoff`
  - Commit 4（Codex 静态审查收尾追加提交，`bbb4e39`）：修正显式停用（`/rtxremix off` → `RemixSession.suspend()` → `RendererScene.clearWorld(host, true)`）仍持有上一套方块图集资源的问题（新增 `PersistentTextures.releaseUnreferenced()`，在旧帧、实体与地形材质解绑后释放无活引用句柄并保留设备，仍有活引用时转入 `retiredHandles` 不提前销毁；不在共享 `releaseAtlas`/`reloadTerrain` 中无条件销毁，保持普通换世界保留、F3+T 复用与最终 `close` 单次销毁）；按 `AGENTS.md` 恢复 `PersistentTextures.java` 与 `PersistentTexturesTest.java` 原始 NVIDIA SPDX/版权声明；新增真实 `scene.blockAtlasTextures()` 的“复用 → 停用 → 重复停用 → 重启 → 复用 → 关停”与“停用时仍有活引用保护”回归测试。
- **核心改动**：
  1. `renderer-core/.../PersistentTextures.java` + `RemixTextureStore.java` + `RendererScene.java`：实现逐场景 `PersistentTextures`（由 `RendererScene.blockAtlasTextures()` 持有，零静态全局状态，保留原始 NVIDIA SPDX/Apache-2.0 版权声明），支持 `beginReload()` / `upload()` / `releaseUnclaimed()` / `abortReload()` / `drainRetired()` / `releaseUnreferenced()` / `destroyAll()`，使用已有离堆直连 `ByteBuffer` 与精确 `rowPitch`（零整图堆拷贝），校验 `isLive` 与 `referenceCount == 0` 后方可通过 `updateTextureFromMemory` 就地覆写；区分普通换世界（保留）、`F3+T` 重载（复用）、显式停用 `clearWorld(host, true)`（释放无引用块图集句柄并保留设备）与最终 `RendererScene.close`（恰好销毁一次）。
  2. `TerrainAtlas.java` + `AtlasMaterials.java` + `TerrainScene.java`：块图集通道经命名槽位上传，`releaseAtlas()` / `close()` 先失效动画与关闭材质并保留持久化槽位，全部块图集通道与基础材质及 `AtlasAnimations.bind` 成功后才 `releaseUnclaimed()`；失败时 `resource.close()` + `abortReload()`。保留 `OctahedralNormal`（`RG8_UNORM + NORMAL_OTH`）、LabPBR/AutoPBR、Angelica/Forge 颜色格式差异、mip 降级与 `>8192` 2x 降采样回退；`AtlasMaterials.loadItems`/`loadHand`/`buildHand` 保持 `persistentTextures == null` 完全隔离。
  3. `AtlasAnimations.java`：增加 `bindGeneration` 与完整 `invalidate()` 状态清理，防止同句柄跨重载时的旧动画补丁串入或误跳首帧。
- **回退与保护边界**：
  - 尺寸、格式（含 Angelica `RGBA8_UNORM` ↔ Forge `RGBA8_SRGB`）、用途变更、`NORMAL_DX`/`NORMAL_OGL`、句柄失效、`updateTextureFromMemory` 抛错或旧句柄仍有活引用时，均安全退回原创建路径（仍有引用时旧句柄进入 `retiredHandles` 待解引用后再销毁，不抛异常也不覆盖在用纹理）。
- **图集验证进度**
  - 已完成：上游 `aca09af` 源码逐行对照、本地 `remixbridge.cpp` JNI 校验核对、Java 17 静态审查与 `git diff --check`。
  - 第 1 项已通过，第 2 至 4 项仍需在游戏中检查。
    1. `PersistentTexturesTest`、`RendererSceneTest`、`AtlasAnimationsTest` 和 `ItemAtlasPbrTest` 全部通过。
    2. 隔离实例 `F3+T` 连续多次重载（观测专用显存是否停止单调增长、确认日志无覆写拒绝/纹理告警、远近景 mip 重建正常）；
    3. 资源包切换覆盖：同尺寸换图、新增/移除 LabPBR `_n`/`_s`/`_sss`、图集扩缩尺寸、开关 `AutoPBR`、`/rtxremix off`→`on` 与退出关闭句柄零泄漏；
    4. 动态方块动画（熔岩/传送门/GT 线圈与指示灯）在同句柄重载前后的首帧与后续更新，以及纯 Forge（`RGBA8_SRGB`）与 Angelica（`RGBA8_UNORM`）双路径复测。

## 2027-01-01 · 任务 A：GTSWN 原生 RTX 同帧单一可见结果、渲染所有权与长存档动画精度（`gemini/gtswn-ownership-fix`，基线 `7c07d35`）

- `gemini/gtswn-ownership-fix` 基于 `7c07d35`，本次审查覆盖至 `91b8a4f`。
- **追加提交记录（含两轮 Codex 静态审查收尾修复）**：
  - `e438b6d3f500eb5cf4890f034e4182ed4e7a1edc` — 首轮所有权、预算边界与 `double` 时间精度修复
  - `bb59983a27075d16e3c5f191e9a4d5938fd3d255` — 首轮边界与长存档计时单测
  - `da0aabae7b48d231162f1676e2e99ddd827494db` — 首轮文档记录
  - `e386db8f4ce42501c166be5f61c76d0134eede0f` — `fix(gtswn)`: 第一人称晚提交改一次宿主、提前 Pass 0 GPU 条件绘制、`RemixMeshStore.Instance#showDoubleSided` 原子回滚与灯光隔离、可选 Mixin `runtimeMissing` 优先
  - `9960abd0c6d933a290e880fb6fba3d09c05ade13` — `test(gtswn)`: 状态序列与可注入调用链单测
  - `ae00301c8de2dec1f725f28bdaf6f65fc42cc763` — 第二轮文档记录
  - 合入前最终收尾提交（`9e80c6c`、`10de998`、`91b8a4f`）：修正 `sceneInstanceRemove` / `retireActive` / `discardStaged` 失败时提前清空追踪列表导致实例与网格失踪的问题；新增 `GtswnBatchCommitter.CleanupGuard`（仅在单条释放成功后移除追踪，失败项保留强引用与有界自动重试 `MAX_AUTO_CLEANUP_RETRIES = 3`，显式 `clearWorld`/`releaseTextures`/`close` 仍执行清理，不重复销毁成功项，保留原始与次级清理异常防 `discardStaged` 掩盖 `PartialRollbackException`）；未证明原生残留清除前通过 `worldFrame.invalidate()` + `composite.resetCoverage()` 及 `RemixSession` 帧采集守卫阻止含旧实例的原生帧继续提交/合成，同时不因单次可恢复失败永久关闭全部 RTX；同步在 `GtswnWirelessPass.prepareFrame` 为已强制走宿主的批次提前跳过纯几何粒子采集与变体分组（保留解析光节点与 `quantumLights`，不影响另一批与 512 共用预算）；补齐 4 组失败注入调用链单测（连续两次 remove 失败后恢复、正常换帧退役多实例单点失败、清理已提交批次与丢弃另一批同时抛错、持续失败有界重试并支持最终关闭清理）。
- **Codex 静态审查收尾修复详情**：
  1. **第一人称晚提交防漏画**：`RemixSession.renderGtswnBatch` 在 `RenderWorldLastEvent` 时若本帧尚未提交（第一人称可见手部路径），立即在当前完好世界深度/矩阵下执行原宿主绘制并调用 `gtswnWireless.forceHostFallbackForFrame(kind)` 禁止该批本帧原生几何；`prepareFrame` 对已确定只能走宿主的批次提前跳过纯几何粒子采集与 `nodesByVariant`/`neededNewVariants` 分组（仍收集解析光所需节点与 `quantumLights`），减少无用 CPU 准备（不作为实测 GPU 重复绘制统计）。
  2. **提前 Pass 0 GPU 条件回退**：`RemixSession.compositeOpaque` 拆分为 `gtswnPass0CandidateThisFrame` 与 `gtswnCompositedThisFrame`，Pass 0 经既有 `composite.drawPass0Fallback(pass0Target, hostDraw)`（`GL_QUERY_WAIT_INVERTED` 无阻塞 GPU 判定）回退，目标失配时无条件宿主绘制；不改动 `TerrainComposite` 或 P0 策略。
  3. **实例删除失败保追踪、异常保留与帧中止安全方案**：
     - `GtswnBatchCommitter.retireActive`、`discardStaged` 与 `commitBatch` 改为逐项先关实例再退网格，**仅在每项释放成功后移除追踪记录**，已成功释放项绝不重复删除/销毁，失败项保留强引用在 `activeInstances`/`activeMeshes`/`staged*Draws`；`publishBatches` 捕获 `retireActive` 失败与 `PartialRollbackException` 时经 `discardStagedSuppressing` 将次级清理异常挂入 `addSuppressed`，绝不掩盖原始异常。
     - `GtswnWirelessPass.clearWorld`/`releaseTextures`/`close` 与 `VariantAsset.tryRelease` 改用 `SceneCleanup.runAll` 与仅成功清零语义（未闭材质的变体移入 `retiredVariants` 并单次释放离堆缓冲，防止重用已释放缓冲或丢失句柄）。
     - 当 `cleanupGuard.hasUnremovedInstances()` 为真（无法证明原生实例已从 RTX 场景清除）时，`RemixSession.publishEntities` 立即调用 `worldFrame.invalidate()` + `composite.resetCoverage()` 中止当帧提交与合成（阻止地形继续推动 `RendererFrameCoordinator.renderScene` 提交含残留实例的画面），后续帧在 `beginWorldFrame` → `gtswnWireless.beginFrame()` 进行最多 `MAX_AUTO_CLEANUP_RETRIES = 3` 次有界重试，期间 `render` 与 `beginTerrainAssessment` 跳过原生采集让宿主完整绘制（无逐帧阻塞查询、无无限重试、不因可恢复失败永久关闭全部 RTX）；重试成功后自动恢复，若耗尽自动重试则停止逐帧重试并保留强引用，待显式换世界、资源重载、停用或最终 `close()` 时再行清理。
  4. **可选 Mixin 失效标记**：`GtswnOwnershipPolicy.isMixinVerified` 与 `GtswnBatchCommitter.MixinTracker` 优先检查 `runtimeMissing`，发现回调缺失后禁止历史命中或反射绕过，直到再次真实收到回调才恢复。
- **失败期间可见结果与仍有限制的场景**：
  - **可恢复的单次/连续两次 `sceneInstanceRemove` 失败期间**：失败当帧经 `worldFrame.invalidate()` 中止原生提交与合成（若当帧为 Pass 0 / Forge / 全彩宿主帧则当帧即为完整宿主画面；若当帧已走 Angelica `DEPTH_ONLY` 地形掩码则当帧退回当前宿主缓冲并立即 `resetCoverage()`，下一帧起均以完整全彩宿主绘制），绝不将残留原生 GTSWN 实例与宿主回退叠加合成；一旦后续帧边界重试成功，立即可无重启恢复完整 RTX 与 GTSWN。
  - **持续 `sceneInstanceRemove` 失败（超过 3 次有界自动重试）**：停止逐帧重试，保持完整全彩宿主绘制并阻止含残留实例的原生提交，强引用句柄保留至换世界 / 重载 / 停用 / 关闭时显式重试释放。
  - **第一人称可见手部且未命中提前 Pass 0 的帧**：因 `EntityRenderer.renderHand` 必然在最终提交前清空宿主世界深度且不改动 P0 深度策略，GTSWN 几何走安全宿主路径（单次宿主可见，彩色解析光可独立保留）；提前 Pass 0、第三人称 / F1 隐藏手部与即时实体提交路径正常使用原生 RTX 几何并在下一帧自动恢复。
- **回退条件与开关**：`-Drtxremix.gtnh.disableGtswnVisuals=true` 可完全停用原生 GTSWN 通道；单批超限（`128/129` 节点、`24/25` 变体、共享 `512/513` 立方体）、贴图更新失败、网格上传/提交失败（正常回滚成功仍仅按批次回退）、可选 Mixin 未命中、第一人称未提交路径、换世界或资源重载均自动按批次同帧回退宿主并在下一帧恢复。
- **GTSWN 验证进度**
  - 已完成：源码静态审查、`remix_c.h` / `RemixAPI.sceneInstanceRemove` / `RemixMeshStore` / `RendererFrameCoordinator` / `RemixSession` 调用链逐行核对与 `git diff --check`。
  - 第 1 项已通过，第 2 项仍需在游戏中检查。
    1. `GtswnOwnershipPolicyTest` 的 15 项和 `GtswnWirelessVisualMathTest` 的 5 项全部通过，覆盖清理失败、有限重试、宿主回退和长存档计时。
    2. **实机验证**：GTNH 2.9.3（含 `gtswn-v2.2.31.jar`）下验证提前 Pass 0（含 0 样本与非 0 样本）、第一人称可见手部、F1/第三人称、超限边界、`F3+T` 资源重载、切维度与高世界时间（≥ `40_000_000L` tick）脉冲平滑度。

## 2026-12-27 · P0-3 扩大 RTX 整帧直出与渲染所有权（`gemini/p0-optics-ownership`，基线 `2ff4391`）

- **目标与配置**：RTX 5070 Desktop、2560×1440、DLSS Quality（`1707×960`）、Ray Reconstruction ON、Frame Generation OFF、128 灯预算、最多 3 次反弹（`min=1`），保持全部画质与 GPU 覆盖证明不变。
- **Git 分支与 4 个独立功能提交（未合并主线，未修改 Codex 目录）**：
  - `74cf0662aca4ed233fa53c4f5f6cc39e33f9b224` — `feat(pass0)`: 分离 `ChunkManager.SectionOwnership`、解锁 Early Pass 0 接管 RTX 拥有的清玻璃/染色玻璃/水、Pass 1 接入 `drawPass0Fallback` 条件跳过、修复 `EarlyEntityProbe` 学习帧材质层失配/视锥外箱子中止/转头子集校验/GT 已审计通用分派器与 `populated` 判定。
  - `a35d6ae5a5fde2bf6b48a03efdb83c421fb35a3e` — `feat(direct)`: 扩展 `DirectFrameProof` 与 `TerrainComposite` 的 Late `DIRECT_IF_COVERED` 路径，在 DH 开启/夜间/学习帧等场景下验证已提交模型（`shapeDepth`）和无回退光学层（`waterMask`），保持 `ReadOnlyHostDepth`（`borrowedDepth`）与水体散射一致。
  - `134cd69a16eacd8785f26eeec04352ed4cabb47f` — `feat(ownership)`: 新增 `BlockEntityCandidates.Kind.HOST_OPAQUE` 释放原版站立/墙面告示牌整层地形背景，并在 `RemixClient.beginWorldEntityRender` 排除含文本告示牌保护 Angelica 2.2.53 文字；`GeometryDepthMask.renderShapes` 缓存检查前移省去移动帧冗余 GL 查询。
  - `e0803360bd72efb6427d0dd166410d0f50172d99` — `fix(pass0)`: 修复 `RemixSession.hasTranslucentGeometry()` 在 `submittingPass0 && pass0OwnedOptics` 启用水体后返回 `true` 导致 `keepHostDepth=true` 拒掉 Pass 0 的实机问题；跨 `earlyProbe.finish()` 保留 `frameHasHostOpaqueTiles`。
- **回退开关（均默认 `true`）**：`rtxremix.gtnh.pass0OwnedOptics`、`rtxremix.gtnh.pass0KnownGtDispatcher`、`rtxremix.gtnh.directOwnedOptics`、`rtxremix.gtnh.hostOpaqueTileBackground`。
- **验证证据**：
  - **JVM 单测**：**`401/401` PASS**（0 errors / 0 failures / 0 skipped）。
  - **RTX 5070 离屏探针**：`RenderOwnershipProbe`（含 Pass 1 条件跳过、模型/光学直出与水体散射、告示牌局部回退且玻璃后箱子无灰白块）全项 PASS；`NightCutoutProbe` **`224/224` PASS**。
  - **RTX 5070 隔离实机（`p0-on3` / `p0-off` / `p0-dh-on`，2560×1440 DLSS Quality，240 帧/场景）**：
    - `base`：`0% → 100%`（241/241 Early Pass 0，482 批不透明地形 GPU 跳过），`50.0 FPS` vs `56.3 FPS`（`p0-off`）。
    - `baseglass`：`0% → 100%`（241/241 Early Pass 0，482 批跳过），`48.5 FPS` vs `55.7 FPS`。
    - `baseglasswater`：`0% → 100%`（241/241 Early Pass 0 + 241/241 Pass 1 GPU 跳过），`48.4 FPS` vs `53.6 FPS`。
    - `basepanglasswater`：`0% → 100%`（220/241 Early Pass 0 + 21/241 Late Direct），`47.0 FPS` vs `52.9 FPS`。
    - `baselargeglasswatersign`：地形全彩批次 **`482 → 0`（100% `DEPTH_ONLY`）**，`48.8 FPS` vs `52.8 FPS`；告示牌 `"TEST" / "ABCD 0123"` 锐利可读。
    - `p0-dh-on`（DH 开启 `baseglasswater`）：**`241/241 (100%)` Late Direct**，**`51.7 FPS`**（P50 `19.38 ms`），`borrowedDepth=241`、`finalDepthCopies=0`。
    - 画面像素差：`ON vs OFF` `meanMaxChDiff` `1.04–1.40/255`，玻璃后箱子无灰白块，水/玻璃反射折射完好。
- **诚实阻塞与待 Codex 复核**：
  1. 独立进程 A/B 存在 GPU 升频频率差（`p0-on3` 均值 `2270 MHz` vs `p0-off` `2375 MHz`），且 Pass 0 新增 `DirectFrameProof` 2560×1440 计算着色器 + `GL_QUERY_WAIT_INVERTED` 同步开销尚未拆解；下一步请做**同进程 `ABBA` 交替对照**并加 GPU 时间戳定位 Host 开销。
  2. `TileExtendedNode` 等未知/半透明 TESR、降水、夜间、`translucentFallback` 仍触发混合或宿主路径。
  3. 真实大型玩家存档、自定义资源包与长时间动态箱子/重载回归尚未执行。

## 2026-12-22 · 大型 GTNH 基地帧率综合优化（`gemini/base-fps-optimization`，基线 `e5fb8a5`）

- **用户实机诊断**：在大型 GTNH 基地（2560×1361 / DLSS Auto，约 38–39 fps）的 `/rtx status` 显示四大主瓶颈：
  1. `788 block lights + 20 machine lamps`（大量逐格发光天花板/墙面）；
  2. 自定义预设下 `RemixSession.java:2576` 硬编码 `rtx.pathMinBounces=3` 禁用前 3 跳 Russian Roulette，且菜单反弹上限最低只到 3、缺少 DLSS 超级性能；
  3. 50 区块玻璃导致 `GeometryDepthMask` 分配 128 位 `GL_RGBA32F` 且 `0 translucent terrain mask reuses`，同时因 TESR 触发 `keepBlockEntityBackground` 落在 `COVERED_WITH_COLOR` 导致 `0 depth-only translucent composites` 与 `0 depth-only entity/chest parts`；
  4. `e5fb8a5` 在 `tryAngelicaPass0` 每帧通过 `blockEntityIterator()` 分配列表与迭代器并高频反射检查 GT 机器，外加动态图集每帧约 8.2 次重复上传（`10,348 / 1,256 frames`）。
- **全部落地改动（1 个独立工作树分支，全部可单点开关回退）**：
  1. `BlockLights.java` / `TerrainScene.java` / `GraphicsSettings.java` / `GuiRemixGraphics.java` / `en_US.lang` / `zh_CN.lang`：区块级同平面矩形面光贪心合并（保总光通量、宽面采用最近点距离、保留灯笼与微方块独立，`-Drtxremix.gtnh.mergeBlockLights=false` 可回退）；默认 `MAX_LIGHTS=384`、`MAX_LAMP_FACES=128`，`/rtx` 光照页新增 `BLOCK_LIGHT_LIMIT`（`128/256/384/512/768`）实时调优。
  2. `GraphicsSettings.java` / `RemixSession.java`：移除 `rtx.pathMinBounces=3` 硬编码，改由 `GraphicsSettings.minIndirectBounces` 默认下发 `1`（`-Drtxremix.gtnh.minIndirectBounces` 可覆写，且降档时先降 min 再改 max）；开放 `INDIRECT_BOUNCES` `1`/`2` 与 `DLSS_MODE` `0`（超级性能）。
  3. `GeometryDepthMask.java` / `TerrainComposite.java` / `RenderOwnershipProbe.java`：清玻璃合成实时读取纹理单元 17 的 `terrainPreviewDepth`，删除 `GL_RGBA32F` 附件与 `terrainPreview` 采样器（全透明掩码统一为 64 位 `GL_RG32F`），并启用包含无色玻璃在内的 `TranslucentMask` 静态复用。
  4. `TerrainComposite.java` / `RemixSession.java`：新增 `hasCoveredTerrainPreview`，在 `COVERED_WITH_COLOR`（且无 vanilla DH 宿主渐变）下解锁透明层与已捕获实体/箱子的只写深度渲染，跳过宿主透明着色与全屏 `afterWaterColor` 拷贝。
  5. `CeleritasTerrainCoverage.java` / `CeleritasTerrainDrawMixin.java` / `RemixClient.java` / `BlockEntityCandidates.java` / `BasicMachinePass.java` / `EarlyEntityProbe.java` / `RemixSession.java` / `AtlasAnimations.java`：新增零分配 `visitBlockEntities`（优先全局 TESR 快速短路）、`tryAngelicaPass0` 提前过滤透明层/实体上限/DH 渐变、`checkBackground`-only 以 `modelLimit=0` 与 `MAX_INSPECT=512` 立即退出、`BasicMachinePass` 缓存 `Class<?>` 与 `MethodHandle`；`AtlasAnimations` 增加 128 位像素指纹去重并复用离堆草稿缓冲。
- **验证结果与构建产物**：
  - **JVM 单测**：**`329/329` PASS**（`renderer-core=94`, `root=235`, 0 failures，新增 5 项测试覆盖共面面光合并与最近点预算、反弹下限与新选项、`BlockEntityCandidates` 零模型/上限短路、`AtlasAnimations` 去重与缓冲复用）。
  - **RTX 5070 离屏 GPU 探针**：`RenderOwnershipProbe`（Core + Compatibility Profile，含清玻璃 `GL_RG32F` 掩码复用、`COVERED_WITH_COLOR` 只写深度透明合成、复用掩码实时读取 `terrainPreviewDepth`）全项 PASS；`NightCutoutProbe` **`224/224` PASS**。
  - **干净发布包**：`d:\workmainGemini\rtx-remix-gtnh-base-perf\build\libs\rtxremixgtnh-0.1.0-alpha.1.jar`（`1,156,038` bytes，475 类，零 QA/测试类，SHA-256 `35D240F68499B484D5C618CAE347039B07D7EB9C90A104FFF7C2DCD9421BB7E5`）。
- **待 Codex 复核与用户实机确认项**：
  1. 在用户大型 GTNH 基地核对合并面光后的光照均匀性、阴影及方块增删更新，确认 `block lights` 计数、`depth-only translucent composites`、`translucent terrain mask reuses`、`animated atlas updates` 与实机 FPS 变化；
  2. 交叉审查 `COVERED_WITH_COLOR` + `hostTranslucentDepthOnly` 在含未捕获彩色半透明 TESR/告示牌叠层后方的表现，以及 `BasicMachinePass` 的 `MethodHandle` 缓存路径。

## 2026-12-20 · 夜间水面纯黑、月亮蓝晕与清晨暗云修复（`gemini/upstream-sky-full-parity`）

- **用户实机反馈三项视觉问题的根因与修复**：
  1. **近处夜间水面纯黑不反光（`TerrainComposite.java`、`RenderOwnershipProbe.java`）**：GPU 读回证实 RTX 自身夜间水面正常反光（`remixWater=(33,78,95,255)`），但午夜宿主半透明 Pass 中海底 `beforeWaterColor=(0,0,0,255)`、水面 `afterWaterColor=(0,0,0,180)`（`.rgb` 均为 `(0,0,0)`，仅 Alpha 改变）；`a47b9e9` 将 `visiblePhysicalSurface` 的 `sameColor` 改为只比 `.rgb` 导致暗水被整片 `discard` 露出纯黑宿主底色。已恢复 `beforeWaterColor` 与 `afterWaterColor`（仅包裹宿主 Pass 1 半透明绘制）的完整 RGBA 对比，保留其余检查点的 `.rgb` 对比以兼容 DH，并新增 `verifyDarkNightWaterAlphaDelta` 离屏回归断言。
  2. **清晨/正午天空与云层阴暗像乌云（`UpstreamSkyLights.java`、`SkyAtmosphere.java`、`SkyCloudDome.java`、`TerrainComposite.java`、`RemixSession.java`）**：移植上游 `AtmosphericSkyGenerator.atmosphereScatteringScale(sunHeight)`（昼间 `16×`、夜间 `70×` 平滑过渡）至 `sky_atmosphere.comp` 的 `AtmosphereScale` 及 `SkyCloudDome` 的日光/月光辐照度（同时统一云层月光色温为上游 `(0.85, 0.90, 1.0)`），读回 `cloud_sky.comp` `(2, SKY_HEIGHT)` 的日月云遮挡透射率并传给 `SkyCelestials`，同步为 `TerrainComposite.applyAerialPerspective` 与回退天空/地平线雾增加 `displayToneScale` 保持 DH 远景大气透视一致。
  3. **月亮巨型像素蓝方块光晕（`SkyCelestials.java` + 上述夜间 `70×` 散射）**：此前夜间穹顶暗 `70×` 且 `SkyCelestials.loadTexture` 以线性 `TextureFormat.RGBA8_UNORM` 上传 `moon_phases.png`（原版 `32×32` 区块外圈自带暗蓝渐变光晕），在 `-6 EV` 下被剧烈放大成巨大蓝方块。切换为 `TextureFormat.RGBA8_SRGB` 并配合 `70×` 夜间散射后，默认 `-2.5 EV` 与 `-6 EV` 下均恢复干净自然月亮。
- **验证与发布包**：`320/320` JVM 单测、`RenderOwnershipProbe`（含午夜暗水 RGBA 断言）、`NightCutoutProbe`（`224/224`），以及 8 场景隔离 RTX 5070 实机（`skywater_v2`，含默认 `-2.5 EV` 与用户 `-6 EV` 双测）全项通过。干净发布包：`rtxremixgtnh-0.1.0-alpha.1-20261220-7.jar`（`1,136,948` bytes，零 QA 类，SHA-256 `6AB7A92DAFD4EAE668013B2C89769CE7892FE9E99DF72272EB11CEFBB1C9804E`）。

## 2026-12-20 · 天体顶点、雨天阴云归属、DH 远山雨滴条纹与 DH 夜空修复（`gemini/upstream-sky-full-parity`）

- **承接 Codex 独立复核并补齐后续发现的两项 DH 实机问题**：
  1. **月旁红蓝三角（`SkyCelestials.java`）**：改用 `HardcodedVertex.writeTo` 写入完整 64 字节 ABI 记录并在 `flip()` 前校验总字节数，重建材质前先清零旧句柄。
  2. **雨天阴云贴图跨场景崩溃（`OvercastDome.java`、`RemixSession.java`）**：改由 `scene.textures()` 加载/销毁 `overcast_thunderstorm_bc6u.dds`，由 `resetSkyLightState()` 在场景释放天空灯光引用后统一关闭。
  3. **雨滴折射取样与 DH 远山黑白竖条纹（`TerrainComposite.java`、`RemixWeather.java`、`rain_refraction.fsh`）**：仅在 `weather.hasPendingDraws()` 时调用降水绘制；原生天空下按需复制最终合成画面到 `rasterColor` 并置 `HostColorIsComposite=true`，使雨滴在开阔天空与经过大气透视的 DH 远山/远景像素上均采样最终合成颜色，同时保留回退路径离线快照契约（DH 小雨远山黑条纹 `393 → 0`）。
  4. **DH 开启夜空回退到宿主天空（`DirectFrameProof.java`、`TerrainComposite.java`）**：实机 GPU 读回证实 DH Pass 1 透明复制将天空像素帧缓冲 alpha 从 `255` 清为 `0`（RGB 不变），将帧缓冲变更检测改为仅比较可见 `.rgb` 通道，恢复 DH 开启下 `DirectFrameProof` 整帧通过（`proof=[rej=0,grp=3600]`）与 3D 月亮/星空/夜云一致性。
- **验证与发布包**：`319/319` JVM 单测、`RenderOwnershipProbe`（含手部/DH 远山远水/DH 清零 alpha/合成雨滴折射新断言）、`NightCutoutProbe`（`224/224`），以及自定义预设下 DH 开启与关闭两轮 11 场景 RTX 5070 实机全项通过。干净发布包：`rtxremixgtnh-0.1.0-alpha.1-20261220-6.jar`（`1,135,886` bytes，零 QA 类，SHA-256 `28649A6E054285B0CBD18F10D2612445E944311E68987090303F44F60874D6CE`）。后续仍建议在大型玩家基地与第三方模组维度继续观察。

## 2026-12-20 · 上游 1.21.1 全量天空、光照、动态配置层与 2555bbc3 对齐（`gemini/upstream-sky-full-parity`）

- **目标**：整合 Runtime `2555bbc3`（C API `0.19.0`）基础与上游 1.21.1（`bf4d8711`）完整天空/光照/配置层体系，彻底对齐太阳/天空 1:1 光比、日月双平行光、3D 太阳/8 相月亮/星空光追网格、雨天 HDR 阴天穹顶、原生 RTX 天空输出及 `dawn/day/dusk/night/rain/thunder/cave/biome` 配置层。
- **新增与修改模块**：
  - `UpstreamSkyLights.java`：移植上游 `SkyLightRenderer` + `SkyLightState` + `WeatherDomeState`；`SUN`/`MOON` 双独立平行光、`30.0` 日光与大气散射 1:1 配比、`0.06` 月光、Mie `0.9`、`30°` 日轨倾角。
  - `SkyCelestials.java`（`@Lwjgl3Aware`）：移植上游 3D 太阳、8 相月亮与 1,500 颗星空球网格（`InstanceCategoryBit.SKY` + `InstanceInfoBlendEXT` 加色混合，水面与玻璃反射可见）。
  - `OvercastDome.java`：基于 C API `0.19.0` `LightInfoDomeEXT.setOpacity` 叠加 `textures/overcast_thunderstorm_bc6u.dds` 并在雨/雷时同步插值 `SKY_AMBIENT_RECT` 均值（缺贴图时安全降级）。
  - `UpstreamProfileDriver.java` + `src/main/resources/assets/rtxremixgtnh/confs/**`（11 份官方 `.conf`）：自动释放缺失配置并驱动 10 个原生 C API `0.19.0` 配置层（`dawn/day/dusk/night`、`rain/thunder`、`settling`、`view_distance`、`cave` 与群系，与 `UnderwaterLook` 无冲突）。
  - `TerrainComposite.java` / `sky_atmosphere.comp` / `SkyAtmosphere.java` / `RemixSession.java` / `GraphicsSettings.java`：启用原生 RTX 天空输出（`-Drtxremix.gtnh.nativeRtxSky=false` 可一键回退），强制 Pass 3 穹顶 Alpha=`1.0` 避免 `0.19.0` 混合压暗体积云，并将未自定义时的 `LOW_LIGHT_EV` / `SHADOW_TONE` / `SUN_SOFTNESS` 默认值对齐上游 `rtx.conf`。
- **验证证据**：
  - `315/315` JVM 单元测试通过（新增 `UpstreamSkyParityTest`）。
  - RTX 5070 离屏 `RenderOwnershipProbe` 与 `NightCutoutProbe`（`224/224`）全项 PASS。
  - RTX 5070 隔离实机（Runtime `2555bbc3`）：`PARITY2_day_motion`（288 帧，白云明亮自然、无块-天白边）、`PARITY2_night15`（400 帧 16 模式，蓝边全 `0`、月光云层平滑）、`PARITY2_functional`（11/11 步含水面/玻璃/下界/重载，`fullY 120.1 / waterY 112.8 / stoneY 97.9 / cherryY 93.9`）。
  - 干净发布包：`rtxremixgtnh-0.1.0-alpha.1-20261220-5.jar`（`1,135,064` bytes，零 QA 类，SHA-256 `ED093AD5B4B6706379ED9035B03DBD93AF87F2F23C11C7EC0402227249B04E00`）。
- **待 Codex 交叉复核项**：雨天实机 `overcast_thunderstorm_bc6u.dds` 渐变观感、日出/日落 1,000 tick 过渡曲线、地下洞穴 `cave.conf` 体积雾切换及大型基地帧时间复测。

## 2026-12-20 · 上游 1.0 天空穹顶与高空矩形环境光（`gemini/upstream-sky-ambient-rect`）

- **目标**：消除开启 DLSS 后方块/铁栏杆/树叶与天空交界处的白边问题，按 NVIDIA 上游 1.21.1 `SkyRenderer`（`bf4d8711020e01953bed13fa0eb13122ae79190e`）将穹顶曝光恢复为 `1.0`，并将夜间天空补光迁移至高空朝下矩形环境光 `SKY_AMBIENT_RECT`；同步纳入 Codex 的昼间镂空双面修复（`TerrainFaceLayers.removeIdenticalQuads`），保持 `a00da12a` / C API `0.16.1` 发行配对不变。
- **核心改动**：
  1. `TerrainScene.java` / `TerrainFaceLayers.java` / `MachineEmissionTest.java`：同步 Codex 的 `removeIdenticalQuads` 修复，保留单面 `RemixMeshStore` 实例共享镂空边界的正反两面。
  2. `SkyAtmosphere.java`：在同一异步 PBO + Fence 中额外读回 `lightingSource`（`images[3]` 或 `cloudTexture`）位于 `(0, HEIGHT)` 的 `1×1` 上半球大气均值辐亮度，提供 `hasUpperMean()` / `meanRed()` / `meanGreen()` / `meanBlue()`。
  3. `RemixSession.java`：`skyDome` 上传与 Pass 3 增益固定为 `ATMOSPHERE_DOME_EXPOSURE = 1.0f`；在 `directionalLights` 注册 `DirectionalLight.SKY_AMBIENT`，采用高版本 `DEFAULT_DAY_AMBIENT_BOOST = 0.0f`、`DEFAULT_NIGHT_AMBIENT_BOOST = 2.5f` 与 `celestialVisibility` 过渡曲线，按 `256` 格对齐相机原点 `(snap - origin, 325.0, snap - origin)`、`8000×8000`、朝下 `(0, -1, 0)`；下界/无天空维度及零倍率时立即移除。
  4. `SkyLightingCadenceTest.java`：补齐上游昼/夜倍率曲线、256 格网格对齐与 `LightInfoRectEXT` 几何单测。
- **验证结果**：
  - **JVM 单测**：300/300 通过（0 failures / 0 errors）。
  - **RTX 5070 离屏探针**：`RenderOwnershipProbe` 全项 PASS，`NightCutoutProbe` 224/224 PASS。
  - **RTX 5070 隔离实机（`a00da12a` Runtime）**：
    - 昼间轮廓白边（`day_motion` 288 帧）：DLSS Quality+RR `dY>50` 像素下降 **78%**（`2,712 -> 605`），DLSS Perf+RR 下降 **75%**（`2,830 -> 715`），方块对天空边缘白边消除；
    - 昼间水面/玻璃/石台（`functional`）：`fullY 121.3 -> 118.1`、`waterY 114.4 -> 110.3`、`stoneY 98.4 -> 96.8`、`cherryY 94.3 -> 92.0`，消除 13.9× 昼间矩形光试验导致的水面反白过曝；
    - 夜间 16 模式（`night15` 400 帧）：DLSS Quality/Perf+RR 树冠蓝边归零（`12/13 -> 0`），死黑像素下降 **33%**，地面亮度保持一致；下界切换确认移除矩形光。
  - **干净发布包**：`rtxremixgtnh-0.1.0-alpha.1-20261220-4.jar`（`1,090,746` bytes，零 QA 类，SHA-256 `C6381F40FB3435566995ECDF5EBC8FF2F52E8A10CC242F9B033F5EB6EC13EF97`）。
- **待 Codex 交叉复核项**：可复测多云阴雨黄昏过渡、用户大型基地工业框与远景水体，以及是否需在图形菜单中为 `SKY_FILL` 更新中文提示文案（说明其现在专用于调整黄昏/夜间天空补光）。

## 2026-12-19 · RTX Remix Runtime 2555bbc3 / C API 0.19.0 升级交接：`gemini/runtime-2555bbc3`（基于 `da7ebb24`）

- **结论先行**：
  1. **目标一（升级成功）**：**已达成**。GTNH 1.7.10 的 Java 绑定、本地按上游 `bf4d8711` 源码编译的 C API `0.19.0` `remixbridge.dll` 与官方 Packman Windows x64 Runtime `minecraft-rtx2-2555bbc3-win64-release`（含新增 `usdg.dll`）已在隔离实例成套运行，通过 307 项 JVM 单测、RTX 5070 离屏探针、独立 GPU 纹理读回冒烟、11 项实机功能回归，以及可复现的真实 B→A 回滚与冷启动复验。
  2. **目标二（画质与性能 A/B）**：在保持完全相同的 GTNH 合成策略下，`2555bbc3` **没有改善**午夜多层叶隙蓝白边与白天静止远树/工业框架黑影闪烁（各项指标与 `a00da12a` 持平或略高 0.3%～8%，仅横移工业框架遮挡恢复的高对比二阶残差 `|Δ²Y|>60` 在 DLSS Quality 下降 10.9%）；4 轮 A/B/B/A 720p 稳态 P50 帧时间较 `a00da12a` 高约 +4.7%～+8.9%（+0.27～+0.77 ms，显存峰值持平 ~7.24 GiB）。
  3. **是否建议替换 Test**：**暂不建议直接替换**。建议将本分支作为已验证的 C API `0.19.0` 基础（解锁 `SetWorldOrigin`、`generateWaterNormals`、`usdg`、半透明 UV 变换等能力）留待 Codex 独立审查与排查帧时间差异，待后续接入新 API 收益或确认性能优化后再评估替换。
- **独立分支与配对基线**：
  - 分支：`gemini/runtime-2555bbc3`（基线：`da7ebb2490a7b1efd1433fd168347b344d681b2c`，对应 `origin/codex/stone-mip-handoff`；未修改 Codex 工作区、主线或用户 Test 实例）。
  - 上游对照：`NVIDIAGameWorks/rtx-remix-minecraft` `bf4d8711020e01953bed13fa0eb13122ae79190e`（相对 `v0.1.1` `7d2ba9f18415a6b518b9824a3b8faa79da0d96ac`）。
  - 二进制与来源区分：
    - 官方 Packman 归档：`https://d1oqksizpb0e3d.cloudfront.net/rtx_remix_runtime@minecraft-rtx2-2555bbc3-win64-release.7z`（`370,084,534` B，SHA-256 `D93A97E95E16DA19D4603D41EBB92EC1866F22779E3073BBE3AFB172FD3C7BFD`）→ `d3d9.dll`（`ProductName = dxvk-remix (remix-main+2555bbc3)`，SHA-256 `8F3A46719838612388F50E096D687A27748321CE794A4367C71F919A1E8E185A`）、`usdg.dll`（SHA-256 `1259D2C94EEFDBBDDCB319EF7EE58A8926962CA04549F21FE164A99A6A0F4D8B`）。
    - 本地按固定上游源码编译桥（**非官方签名二进制**）：MSVC `14.44.35207` (`cl.exe 19.44.35230 x64`) + Win11 SDK `10.0.26100.0` + Zulu JDK `21.0.8+9-LTS` 编译 `remixbridge.dll`（`980,480` B，SHA-256 `BB9FE9C3D32C8E6DC06EEB97D1E56FCF67747F35FDF123065F648C42B7809463`），生成 `bridge-build-manifest.json` 明确标注 `origin=locally_built_from_upstream_source`。
- **关键改动概览（3 个可审查提交）**：
  1. 安装、回滚与原生桥构建：`tools/Stage-RemixRuntime.ps1`（保留 `v0.1.1` 官方 JAR 校验路径，新增 `-RuntimeProfile 2555bbc3` 原子切换与 `-RollbackFrom` 校验回滚）、`tools/Build-RemixBridge.ps1`、上游 `bf4d871` 的 `rtxremix-java/README.md` 与 `rtxremix-java/native/*`。
  2. Java `0.19.0` 绑定与防混载适配：同步 7 个 `rtxremix-java/src` 类、`RemixAPI.resolveBridgeFile` 严格同目录加载、`TranslucentRuntimeCapabilities.PINNED_0_19_0`（保持 `roughTransmission=false`）、`RuntimeCompatibility` 加载前 PE/资源/导出校验及 `RemixSession.open` 接入。
  3. 针对性测试与文档：`RemixBindings0190Test`、`RuntimeCompatibilityTest`、更新 `TranslucentRuntimeCapabilitiesTest` / `RetainedLightRegistryTest`，并更新 `UPSTREAM_MAPPING.md`、`ARCHITECTURE.md`、`PROGRESS.md`、`COMPATIBILITY.md`、`BENCHMARKS.md` 与本文件。
- **待 Codex 独立代码审查与实机复核清单**：
  1. **ABI 防混载与严格加载**：审查 `RemixAPI.resolveBridgeFile` 移除 `System.loadLibrary("remixbridge")` 回退的边界条件，以及 `RuntimeCompatibility` 对 PE 导出表与 `.rsrc` UTF-16LE `ProductName` 扫描的健壮性（含非标准/未来 Runtime 升级路径）。
  2. **安装与回滚脚本**：审查 `tools/Stage-RemixRuntime.ps1` 在文件被占用、部分失败回滚、`rtx-materials.zip` / `resourcepacks` / `.disabled` 保护与旧版 `v0.1.1` 路径兼容性；核验 `tools/Build-RemixBridge.ps1` 在标准 VS2022 机器与 `-ToolchainRoot` 便携工具链上的可复现性。
  3. **TextureFormat / VkFormat 与能力边界**：核对全仓库是否还有遗留硬编码数字格式常量；确认 `TranslucentRuntimeCapabilities.PINNED_0_19_0` 在 `0.19.0` 下维持 `roughTransmission=false` 无误。
  4. **性能差异排查（+4.7%～+8.9% P50）**：在另一台/同机独立复测 720p 与 1440p A/B/B/A，排查 `2555bbc3` 相比 `a00da12a` 在 `api.present` 等待增加 ~0.3–1.2 ms 的原因（例如新 Runtime 默认参数 `rtx.gpuResidentScene` / `rtx.sparseRendering`、管线编译或资源提交策略差异）。
  5. **未覆盖场景补测**：纯 Forge（无 Angelica）、Angelica Vanilla-like、GTNH 2.9.3 完整包及大型基地长时显存观测。

---

## 2026-12-13 · DH 性能与渲染回归优化 Round 1：`codex/gemini-dh-performance`（基于 `e305de1` / 第 9 版 `87b55a4`）

- **独立仓库 / 分支**：`D:/workmainGemini/rtx-remix-gtnh-dh-performance`（`codex/gemini-dh-performance`，未修改其他工作区、Test 实例、配置或存档）
- **4 个代码提交（A → B → C → D，可逐项独立回退）**：
  1. `52082cd` — *Stage DH tile rebuilds atomically and avoid rebuilding empty interior clips*（Task A）
  2. `14beee6` — *Cache static distant water depth masks and align reduced-depth ray center*（Task B）
  3. `9f44e94` — *Eliminate DH flight Piece allocations, sort only rebuild queue, and reuse scratch buffers*（Task C）
  4. `cd4eacf` — *Eliminate redundant per-entity FBO checks, GL state round-trips, and TerrainScene upload scans*（Task D）
  5. **紧急崩溃修复（同步进本分支）**：`BlockLights.java`（源自第 7 版 `7281f6f` 并带入第 9 版 `87b55a4`）当区块含 Forge Multipart/microblock 发光件但尚无普通方块光源时返回不可变 `List.of()`，导致 `TerrainFaceLayers.splitDecorativeFaces:123` 调用 `lighting.lamps().add(...)` 抛 `UnsupportedOperationException`、触发 RTX Remix 自毁并随后在 `SDL3.dll`/`USER32.dll` 事件泵触发 `EXCEPTION_ACCESS_VIOLATION (0xc0000005)`；现已修复并新增单测回归（291/291 JVM 单测 + RTX 5070 离屏探针通过）。
- **上游参考与差异分类（按 `AGENTS.md`）**：
  - **Upstream Reference**：NVIDIA `rtx-remix-minecraft` `main` `40584e2c5b849806b9c63341bac8b919dbe71b93`（发行配对 `v0.1.1` `7d2ba9f18415a6b518b9824a3b8faa79da0d96ac` / Runtime `a00da12a` / C API `0.16.1`）；GTNH `Angelica` `2.2.43` `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`（Celeritas `2.5.14-GTNH`）；`DistantHorizons` Forge17 `preview8-rple-biomes`。
  - **Reference Files**：上游 `ColumnPublicationOrchestrator.java#submitDirtyBuilds`、`TerrainAssetRetirementQueue`、`WorldRendererMixin#rtxremix$skipVanillaTerrainLayer`；本地 `DistantScene.java`、`GeometryDepthMask.java`、`TerrainComposite.java`、`RemixSession.java`、`TerrainScene.java`。
  - **Porting Strategy / Required Differences**：
    - Task A/C（E 类 GTNH/DH 特有适配）：沿用上游原子发布 + 退役队列预算约束语义，适配 DH 1.7.10 单块顶点缓冲裁剪与水面深度遮罩；保持 200 万面驻留、6.4 万源面预算与 2048 格远平面不变。
    - Task B（C/E 类）：将本地已验收的 `GeometryDepthMask.TranslucentMask` 静止遮罩复用扩展到 `renderDistantWater`（增加 `farPlane` 失效维与对象身份校验），并修正降分辨率 `remixDepth` Y 翻转射线中心对齐；保留 `@Lwjgl3Aware` 与 `-Drtxremix.gtnh.reuseTranslucentMasks=false` 回退开关。
    - Task D（B/C 类）：仅消减冗余 GL 同步查询、DSA 状态保存、缓冲重分配及上传重复遍历，保留同帧 GPU 证明、宿主深度/颜色回退与所有视觉路径不变。
- **离线与离屏验证结果（未启动游戏）**：
  - `./.local/Run-DhChecks.ps1` → **`EXIT=0`**
  - **JVM 单元测试**：**290/290 全部通过**（`root=200`, `:renderer-core=90`，0 failures / 0 errors，较基线 283 新增 7 项确定性回归与飞行压力测试；含 `FakeRendererScene` 零 GL 生命周期夹具）。
  - **Task C 80 帧高速往返飞行基准**（120 瓦片 × 240 面，1,105 次建网）：堆分配 **`96,525 KiB → 1,708 KiB`（−98.2%）**，水面位置离堆缓冲分配 **`1,008 → 10`（测量区间 1 次，reset 后零泄漏）**，CPU 耗时 **`300.3 ms → 249.6 ms`（−16.9%）**。
  - **RTX 5070 / OpenGL 4.5 `RenderOwnershipProbe`**（Core + Compatibility Profile）：**全项 PASS**，含新增 `verifyDistantWaterMaskReuse()`（覆盖负坐标远水光栅化、静止复用、以及 `farPlane` / 相机移动 / 同 GL 缓冲号替换对象身份 / 尺寸变化 / 非标准 `glDepthRange` / `invalidateCache` 六项失效）。
  - **正式 `reobfJar` SHA-256**：`CC971855959414DC5F7E26072431656FCFE91425B87626F6AA2558CD10A70FDA`
- **请 Codex 复核与 RTX 5070 实机复测清单（独立副本，关闭帧生成）**：
  1. **代码交叉审查**：核对 `DistantScene.java`（原子预备与局部水面降级、`interior`/`emptySource` 裁剪、扁平 `PieceList` 与内联水 UV）、`GeometryDepthMask.java`（`renderDistantWater` 缓存失效维度）、`TerrainComposite.java`（`distantWaterFront` 射线中心 Y 翻转与 `glGetIntegeri` DSA 恢复）、`RemixSession.java`（`wantsAngelicaEntityDepthOnly` 短路）和 `TerrainScene.java`（单遍 `groupMask` 预扫描）。
  2. **视觉回归对照**（固定近景 11 + DH 64 区块河谷，同机位 `87b55a4` vs `cd4eacf`，DLSS Performance 与 DLSS Quality 2/3 缩放及原生深度）：
     - 固定机位连续 30 帧检查河道高饱和蓝点、河岸接缝、天际线与远水倒影；
     - 连续跨正负区块边界 + 快速 180° 转头 + 抬头空帧 + 入水/出水切换，确认无过期远水穿岸、无残影实例、无卡顿毛刺；
     - 切维度与 `F3+T` 资源重载，核对显存与句柄回落。
  3. **性能 A/B 实测**（关闭 FG，轮换基线/候选顺序，记录实际颜色与深度分辨率）：
     - 静止稳态（待队列归零）：对比 `renderDistantWater` 复用命中率及整帧 P50/P95/P99；
     - 高速往返飞行：对比 P95/P99 帧时间、GC 暂停、区块上传量与显存峰值；
     - GTNH 工业基地（多实体/箱子/TESR）：对比 `wantsAngelicaEntityDepthOnly` 去除同步 FBO 查询前后的主线程 CPU 帧时间。
- **下一轮待推进项（Round 2）**：见 `GEMINI_PROGRESS.md` 顶部 D-2 / D-3 / D-4。

---

2026-12-12 请复查 AngelicaBufferSource.drawLayer 的条件绘制范围、独立猪纹理层、资源重载和 GT 基础机器识别。检查扩展渲染器能否共用同一层。未合入。

2026-12-12 请复核实体直出的模型跳过边界、原生输出证明、资源失效与延迟批处理。仅限独立分支实验。

2026-12-12 请复核 [可见性与纹理对照](UPSTREAM_MAPPING.md#可见性和纹理对照)，重点检查 Angelica 区段列表与实际分派的差异及资源重载后纹理编号失效。仅诊断，未合入。

2026-12-12 请复核 [Pass 0 实体提前采集对照](UPSTREAM_MAPPING.md#pass-0-实体提前采集对照)。重点检查早期与宿主变换的等价性、裁剪导致的回调缺失、模型缓存生命周期和回退。尚未开放实体直出或合入。

2026-12-12 请复核 [远墙与区段覆盖](UPSTREAM_MAPPING.md#远墙与区段覆盖)。检查动画底色和全面覆盖共存、天空射线限制以及未完成区段的保护。用户基地同机位仍需复查，尚未合入。

2026-12-12 请检查 [低分辨率深度与机器背景](UPSTREAM_MAPPING.md#低分辨率深度与机器背景)，重点核对全局方块实体范围、逐区段覆盖开销及倾斜表面边缘取样。尚未合入。

2026-12-12 请复核 [动画叠层与背景闪烁](UPSTREAM_MAPPING.md#动画叠层与背景闪烁)，关注保留宿主颜色时的玻璃边缘、实体叠层与未写入帧。尚未合入。

2026-12-12 请交叉检查 [夜间叶缝与天空](UPSTREAM_MAPPING.md#夜间叶缝与天空)。重点核对提前直出前的首次地形确认、同帧换附件和低分辨率边缘恢复。待复核，尚未合入。

2026-12-12 请复核 [水下与 Angelica 绘制](UPSTREAM_MAPPING.md#水下叠层与-angelica-绘制)。关注局部覆盖判定、非标准透明层回退、水下实体遮挡和开启 directRtxOutput 后的 Pass 0 条件绘制。待交叉复核，尚未合入。

2026-12-12 请复核 [Native Present 分段计时](UPSTREAM_MAPPING.md#native-present-分段计时) 的同步派发、失败帧处理和 GL 状态恢复。实机等待选项试验仅在本地夹具执行。待交叉复核，尚未合入。

2026-12-12 待 Gemini 复核 codex/stone-mip-handoff 的 [独立合成](UPSTREAM_MAPPING.md#独立水面与箱子合成)。请核对水面提前返回、箱子形状未匹配时丢弃、边缘修复及天气快照的依赖。离屏输出已验证，Forge-only 游戏内对照待补，尚未合入。

## GregTech 输入总线黑色开口与 BuildCraft 原油专项：`gemini/gt-input-bus-oil`（基于 `cffa1fe`）

- **基准 Commit**：`cffa1fe`（`cffa1feced9b88b1a352c870353fbbbcd3bbe76c`，含原油上传修复 `1df09a8`、GregTech 矿斑贴花 `be28edf` 及 Angelica 部分区块地形颜色修复 `cffa1fe`；未触碰 Codex 现有分支、工作区与测试存档）
- **独立分支 / Worktree**：`gemini/gt-input-bus-oil`（`G:/work/rtx-remix-gtnh-gt-bus-oil`）
- **3 个独立功能提交（按分支顺序，另附本交接文档提交）**：
  1. **Task 3（原油光学外观）**：`28179f4`（`28179f4f58f97984e86fb1edbc3ea2755f42b252`）— *Tune BuildCraft oil optics for near-black absorption and glossy Fresnel reflections*
  2. **Task 2（油水直接接触 RTX 体积闭合）**：`158ba7f`（`158ba7fca236221121bec3df7e6589f8c38e0b24`）— *Close vanilla water faces contacting BuildCraft oil in RTX*
  3. **Task 1（GregTech 输入/输出总线黑色开口与面板贴花）**：`a728384`（`a728384f7fe368b53ece27e0200fa005849f9276`）— *Keep GregTech hatch pipe and sign overlays on native terrain decals*
- **上游参考源码与配对版本**：
  - NVIDIA `rtx-remix-minecraft` `main`：`d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8`；发行配对 `v0.1.1`：`7d2ba9f18415a6b518b9824a3b8faa79da0d96ac`（C API `0.16.1` / Windows x64 Runtime `a00da12a`）
  - NVIDIA `dxvk-remix` 公开 `main` 参考：`0f4d2788af8667965f3c417c3d79846e632cb53e`（仅用于理解贴花/透明着色器与介质语义；实际 ABI 能力以配对 `v0.1.1` 头文件、JNI 与 Java facade 为准）
  - GTNH `Angelica` `2.2.43`：`2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6`（内嵌 `Celeritas` `2.5.14-GTNH`：`6b4f28a7b71a2048cd59c609b32b0131470d9329`）
  - GTNH `GregTech` `5.09.54.265`：`bb00f3f1023e20d3cce84cf09abb442d22a3a5a5`（结合 `gregtech-5.09.54.265.jar` 字节码与原始 PNG 实测核验）
  - GTNH `BuildCraft` `7.1.65`：`b711905ffce9867fa1c3d2e6154d95de6597f732` 与 Forge `1.7.10-10.13.4.1614`
- **离线与离屏验证结果（全栈 `cffa1fe..a728384`）**：
  - **离线 JVM 测试**（Temurin JDK 25，`cleanTest test :renderer-core:cleanTest :renderer-core:test --offline --no-daemon`）：**198/198 全部通过**（主模块 `117` + `:renderer-core` `81`，`0` failures / `0` errors / `0` skipped）
  - **正式无 QA 成品 JAR**（`reobfJar --offline --no-daemon`）：
    - `G:/work/rtx-remix-gtnh-gt-bus-oil/build/libs/rtxremixgtnh-0.1.0-alpha.1.jar`
    - SHA-256：`50065715917E7E06ECA218F203B0D89CBF68404286696DCB4055EA28C06E4D05`
    - 共 `375` 条目，`0` QA 类匹配，`META-INF/MANIFEST.MF` 仅包含 `MixinConfigs: mixins.rtxremixgtnh.json`
  - **离屏 OpenGL 4.5 `RenderOwnershipProbe`**（直连正式 `reobfJar`，`NVIDIA GeForce RTX 3060 Laptop GPU/PCIe/SSE2 / 4.5.0 NVIDIA 621.47`）：**全部通过**（Core Profile 8×21 所有权用例、4 组深度对抗用例、3 组低分辨率物理边缘用例、已覆盖镂空/天空/未写入帧的 RTX 直接输出、部分就绪区块覆盖、未解析区块边界、箱子深度释放，以及 Compatibility Profile `GL_ALPHA_TEST` 与绘制缓冲状态隔离）
- **游戏内实机状态**：**待 RTX 5070 实机验收（本轮仅执行离线 JVM、发布 JAR 构建与离屏 OpenGL 探针，尚未启动游戏验证截图、折射、反射与 RTX 开关对照）**

### 1. Task 1 — GregTech 输入总线黑色开口与面板贴花（`a728384`）

- **硬证据与根因**：
  - 经 `gt5-upstream@bb00f3f1` 与 `gregtech-5.09.54.265.jar`（`javap -c`）双核验：`MTEHatch#getTexture` 在正面调用 `MTEHatchInputBus#getTexturesActive/Inactive`，默认 `B:"Hatch Indicators"=true` 时返回 `{ aBaseTexture, OVERLAY_PIPE_IN, OVERLAY_PIPE_COLORS[color+1], ITEM_IN_SIGN }`；`MTEHatchOutputBus` 返回 `{ aBaseTexture, OVERLAY_PIPE_OUT, ITEM_OUT_SIGN }`。
  - **实测 jar 内 16×16 原始 PNG RGBA 像素**：
    - 机壳底图（`MACHINE_LV_SIDE.png` / `MACHINE_ULV_SIDE.png` 等）：256/256 像素 `A=255`（`SpriteTransparencyLevel.OPAQUE`）。
    - `OVERLAY_PIPE_IN.png`（与 `OVERLAY_PIPE_OUT.png`、`OVERLAY_PIPE.png` 相同）：中心 6×6 `(5..10, 5..10)` 为 **36 像素合法不透明深炭黑 RGB `#222222`–`#515050`（34..81）、`A=255`**；外圈 1 px 倒角边框为 **28 像素 `A=128`**（RGB 83..164）；外围 **192 像素 `RGBA(255,255,255,0)`**（Angelica 归类为 `TRANSLUCENT`）。
    - `OVERLAY_PIPE_COLORS[color+1]`：未染色（`color=-1`）指向可选纹理 `OVERLAY_PIPE_COLOR_NONE`（jar 中无此 PNG，`GTOptionalBlockIconContainer#run` 绑定 `INVISIBLE_ICON`，`GTRenderedTexture` 零绘制）；染色（`color=0..15`，如 `OVERLAY_PIPE_COLOR_RED.png`）仅在 1 px 边框有 28 像素 `A=128`、其余 228 像素 `RGBA(0,0,0,0)`。
    - `ITEM_IN_SIGN.png` / `ITEM_OUT_SIGN.png`：24 像素橙色箭头 `RGBA(239,121,18,255)`，其余 232 像素（含整个中心 8×8）为 `RGBA(0,0,0,0)`（不遮挡 `OVERLAY_PIPE_IN`）。
  - **渲染与 RTX 叠层归因**：全部图标在 Pass 0 绘制；`SBRWorldContext#render*Facing` 仅对 `double` 边界做 `Math.nextUp/nextDown`（`~2.22e-16`），在 `float` 及 Celeritas `COMPACT`（`1/65536`）量化后完全共面。Angelica `QuadMaterialSelector#demote` 将不透明机壳降级到 `SOLID_PASS`（`Layer.SOLID`，`FORCE_OPAQUE`），而将叠层留在 `CUTOUT_MIPPED_PASS`（`Layer.CUTOUT`，非不透明 AnyHit）。原 `TerrainDecals` 仅识别草边（`ef5870d`）与 GT 矿斑（`be28edf`），导致机壳与 `OVERLAY_PIPE_IN`/`ITEM_IN_SIGN` 在 `Tlas::Opaque` 同一 `DrawGroup.OPAQUE` 网格中共面竞争，`OVERLAY_PIPE_IN` 在 BVH 平局中丢失而 `ITEM_IN_SIGN` 仍可独立胜出（并非漏采、并非黑色被当透明/色键、并非被箭头遮盖）。
- **上游映射与最小适配（Strategy B/C）**：
  - 复用上游 `DirectQuadWriter#detectOverlays,isCoplanarOverlappingDecal` + `ColumnPublicationOrchestrator#installNextPage,blendExtForCategory`（`DECAL_STATIC` + `textureTimesVertexColorAlphaBlend(1)`）及本地 `TerrainDecals` 通道。
  - `AtlasMaterials#classifyDecalSprite,isGregTechHatchOverlay` 基于图集真实 RGBA 像素校验将 `gregtech:iconsets/{overlay_pipe,overlay_pipe_in,overlay_pipe_out,overlay_pipe_color_*,*_sign}`（需同时存在 `A < 255` 透明像素与 `A > 1` 可见像素）标为 `OVERLAY`，拒绝全透明占位（如资源包中的 `OVERLAY_PIPE_COLOR_NONE`）及纯不透明替换；`TerrainDecals#split,writeBounds` 保持原绘制顺序将匹配到同向、共面、等边界不透明底面的叠层迁入 `Layer.DECAL` 并归一化 `+0.0f` 避免 `-0.0f` 边界失配。
  - **保护范围**：保持草边、GT 矿斑、加热线圈（`Layer.MACHINE` + `offsetCoilForeground`）、`_glow` 指示灯（`collectLamps` 矩形光源）、其他机器的 `CUTOUT` Alpha 语义及 Forge `WorldRendererMixin` 的 `Layer.MACHINE`（`TerrainFaceLayers.separate` + `visibleMachines` 深度）完全不变。
- **离线验证与局限/风险**：
  - `TerrainFaceLayersTest` 新增真实 16×16 RGBA 分类回归（深炭黑/纯黑 `0,0,0,255` 开口、半透明边框、有色环与标识、真正透明区域、全透明占位、动画贴图及矿斑/线圈/`_glow`/通用机器隔离）与三格式（`COMPACT`/`VANILLA_LIKE`/`FORGE`）普通输入总线、染色输入总线、输出总线、关闭 Pass 优化、`-0.0f` 边界及 Forge `Layer.MACHINE` 隔离测试。
  - 局限：`dxvk-remix` `DECAL_STATIC` 主光线支持最多 4 层按 `primitiveIndex` 精确叠合（输入总线最多 3 层）；次级/反射光线对 `opacity > 0.95f` 的 6×6 开口与箭头确定可见，对 `A=128` 1 px 半透明边框采用蓄水池近似采样。非 `gregtech` 域名插件的自定义仓室叠层未纳入本次最小范围。

### 2. Task 2 — BuildCraft 原油与原版水直接接触 RTX 体积闭合（`158ba7f`）

- **上游与配对 Runtime 证据**：
  - BuildCraft `7.1.65`（`BuildCraftEnergy.java:242,266`）以 `Material.water` 注册原油，导致 1.7.10 `BlockLiquid#shouldSideBeRendered` 剔除原版水朝向原油的全部 6 个接触面；而 Forge `BlockFluidBase#shouldSideBeRendered` 按方块身份判定，原油本身已正常输出朝向水体的全部外表面（并由 `TerrainFaceLayers.retainOutwardFluidFaces` 剔除宿主反面）。
  - 核对配对 `v0.1.1` `remix_c.h` 与 `dxvk-remix`（`path_state.slangh`、`translucent_surface_material_interaction.slangh`、`integrator.slangh`）：透明光线仅携带 1-bit `insideMedium` 与单个 `mediumMaterialIndex`，无法安全表达“一侧开口的单共用界面”；但可安全表达**彼此分离的闭合介质体积**（复用已有 `TerrainMediaSnapshot` 与 `TranslucentMediaBoundary.separateMedia`，水平 `0.001+0.001 = 0.002` 格间隙、垂直 `1.0 - MEDIA_GAP` 与 `1.001` / `0.999` 与 `1.0 + MEDIA_GAP` 形成 `0.001244` 格间隙）。
- **上游映射与最小适配（Strategy B）**：
  - 复用上游 `BlockQuadEmitter#emitFluidQuads` 的流体身份邻面剔除（`!neighborFluid.isSame(fluid)`），保持宿主 `BlockLiquid#shouldSideBeRendered` 不变。
  - 新增纯逻辑 `WaterOilContactFaces`（`FORGE` 顶点格式），仅为接触 BuildCraft 原油的原版水方块补发缺失的单面朝外水侧边界，且水平侧面角点严格对齐 1.7.10 `RenderBlocks#getLiquidHeight`（避免与宿主水顶面产生裂缝）。
  - 收窄 `TerrainOptics` 回退守卫为 `touchesUnsupportedVanillaWater`（仅当接触的原版水被禁用、配置为 `host_raster`、Celeritas 未开启来源校验、或 `buildTime`/3×3×3 邻域校验失败时回退宿主）。
  - `TerrainSurface`/`TerrainScene` 为合成面增加 `synthesized=true` 标志：在 `RemixClient` 透明缓冲字节完整性校验中排除合成面；在 `TerrainScene#uploadLayer` 中当区块存在宿主水几何时将合成面设为 `includeInDepth=false`（防止高水面露边在 `GeometryDepthMask`/`TerrainComposite` 触发深度失配黑洞），而对 100% 被原油/实心块包围（0 宿主水四边形）的区块仍由 `CeleritasTranslucentMeshingMixin` / `WorldRendererMixin` 保留来源并允许 `includeInDepth=true` 满足 `ChunkManager` 深度契约；在 `uploadTranslucentFallback` 中跳过合成面。
- **离线验证与局限/风险**：
  - 新增 `WaterOilContactTest`（7 组跨 `FORGE`/`COMPACT`/`VANILLA_LIKE` 回归：静油+静水四向与开阔/池岸水高、流油+流水角点焊接、油在水上与水在油上双向上下堆叠、隔玻璃对照、水平与垂直跨区块边界、全包围 0 宿主面水体，以及禁水/配置禁水/禁油/关闭 provenance/过期 `buildTime`/邻格变更/未知油图块 7 种回退，均经 `TranslucentGeometryValidator` 校验零重叠与闭合）及 `TerrainOpticsTest` 守卫测试。
  - 局限/风险：Celeritas 在关闭 `celeritasTranslucentProvenance` 时保持油水接触回退宿主（启用 `-Drtxremix.gtnh.modFluids=true` 时会自动开启 provenance）；若第三方模组流体也以 `Material.water` 与原版水直接接触，当前仅覆盖 BuildCraft 原油。

### 3. Task 3 — BuildCraft 原油光学外观调优（`28179f4`）

- **配对 C API 0.16.1 与 Runtime 光学分析**：
  - 核对 `v0.1.1` `remix_c.h`、`remixbridge.cpp` 与 `MaterialInfoTranslucentEXT.java`：固定 C API `0.16.1` 仅支持 `refractiveIndex`、`transmittanceColor`、`transmittanceMeasurementDistance`、`transmittanceTexture`、`thinWallThickness_{hasvalue,value}`、`useDiffuseLayer` 与 `MaterialInfo.normalTexture` / `filterMode`，**无独立粗糙度字段**（`TranslucentRuntimeCapabilities.PINNED_0_16_1.roughTransmission() == false`）。
  - `dxvk-remix` 透明反射叶始终为狄拉克镜面（等效粗糙度 0），且厚体积透明材质在直接光 NEE 阴影射线上不做吸收（`visibility.slangh:215-234`），导致旧默认值（`IOR 1.46`、`RGB 0.22/0.16/0.10`、`d0=0.65`，$\sigma \approx 2.33/2.82/3.54\ \text{block}^{-1}$）在浅油池出现明显琥珀色透底。
- **参数修改与保留项（Strategy B）**：
  - `TranslucentMaterialProfile` 新增 `CRUDE_OIL_IOR = 1.55f`（重质原油区间，法向菲涅尔 $F_0 \approx 4.65\%$，较水 `2.01%` 提升约 2.31 倍，掠视角 75°→85°→90° 单调升至 ~26%→~65%→100%）。
  - `TranslucentMaterialRegistry` 将 `gtnh:buildcraft_oil` 默认值调整为 `IOR=1.55`、常量透射 `RGB 0.02/0.016/0.012`、测量距离 `0.12` 方块（$\sigma \approx 32.6/34.5/36.9\ \text{block}^{-1}$：最薄流动边缘 `0.125` 格透射 `1.0%–1.7%`，`0.25` 格 `< 0.03%`，1 格池 `0.875` 格 `< 1e-12`；且各通道 `>= 0.012` 远离 fp16 次正规数与 `log(0)` 风险），并保持平坦几何法线（`sampleAtlasNormal=false`、`normalTexture=0`）以输出锐利连贯的环境/灯具镜面反射（区别于 `WaterWaveNormals` 的波纹打散）。
  - 完整保留 Minecraft 流体几何、`TranslucentMaterialConfig` 用户配置覆写（含 `profile.gtnh:buildcraft_oil.*` 与 `fluid.oil=host_raster`）及水与玻璃的既有默认参数。
- **离线验证与局限**：
  - `TranslucentMaterialProfileTest`、`TranslucentMaterialRegistryTest`、`TerrainOpticsTest` 覆盖默认光学参数、浅/深油 Beer-Lambert 衰减、法向与掠视角菲涅尔对比、平坦法线封送及部分/十六进制/非法值配置覆写。
  - 局限：受固定 C API `0.16.1` 限制，无法独立调节透明材质镜面粗糙度或引入双瓣清漆/体散射；若需微弱非镜面柔化反射，只能等待后续升级 Runtime/JNI 或通过用户配置开启法线贴图权衡清晰度。

### 4. 待 RTX 5070 实机验收清单（均未运行游戏，交由 Codex / 实机测试执行）

共同前提：GTNH 2.9.0 测试实例独立复制存档，分别测试 **Angelica 2.2.43（Compact 与 Vanilla-like）** 与 **纯 Forge**，启动项包含 `-Drtxremix.gtnh.primaryScene=true -Drtxremix.gtnh.physicalGlass=true -Drtxremix.gtnh.modFluids=true`（并在纯 Forge / 关闭水实验对照时按项调整）。

1. **GregTech 输入/输出总线前面板（Task 1）**：
   - 并排放置普通未染色物品输入总线、染色物品输入总线（如红色喷漆）与普通物品输出总线，正面固定机位切换 RTX 开关：
     - 核对开启 RTX 后普通输入总线与输出总线正面同时清晰可见深黑方形开口、1 px 边框与外围橙色箭头，无共面闪烁或黑色开口消失。
     - 核对染色输入总线在黑色开口外缘可见对应色环，斜视角及反射中黑色开口与箭头均不缺失。
     - 核对邻近 GregTech 矿斑、草方块侧面、运行中加热线圈及带 `_glow` 指示灯机器无显示或光源回归。
2. **BuildCraft 油水直接接触（Task 2）**：
   - 同机位检查静油+静水水平四向接触、流动油+流动水斜坡接触、油在水上、水在油上、隔玻璃对照、跨水平/垂直区块接缝及被完全包围的水体：
     - 核对油与水均保持 RTX 物理体积折射/反射，无共面 Z-fighting、无开口黑洞或介质反转。
     - 禁用原版水（`-Drtxremix.gtnh.disableWater=true` 或 `rule.minecraft:water=host_raster`）或关闭 `celeritasTranslucentProvenance` 时，核对相接油体干净回退宿主且无孤立合成水面残留。
3. **BuildCraft 原油光学外观（Task 3，低穿透与高光泽分项验收）**：
   - 与旧默认值（IOR `1.46` / `0.22,0.16,0.10` / `0.65`）同机位对照：
     - **浅油层（低穿透）**：1 格深静油池与流动浅坡（下方铺浅色亮面方块及水下白色光源），核对 1 格池无底面/光源透出、无琥珀茶色透底。
     - **深油层（低穿透）**：≥2 格深油池，核对均匀漆黑体色、无池底透出或深度断层。
     - **上方白灯/反射物直视（高光泽，~0–20°）**：核对漆黑油面上可见清晰、轮廓锐利的白灯反射，亮度明显高于同机位水面。
     - **掠视角（高光泽，~75–85°）**：核对斜视角反光强度显著高于直视、环境与灯具轮廓清晰且无 DLSS 闪烁。
     - **配置覆写与无回归**：修改 `config/rtxremixgtnh-translucent.properties` 中 `profile.gtnh:buildcraft_oil.*` 后 `F3+T` 验证生效，且原版水波纹与玻璃折射未受影响。

---

## Angelica 物理透明归属、CTM 玻璃与水体背面专项：`gemini/angelica-translucent-ownership`（基于 `29fc06c`）

- **基准 Commit**：`29fc06c`（未修改 `D:/workmain`、`F:/prism/290` 或用户正式存档）
- **独立分支 / Worktree**：`gemini/angelica-translucent-ownership`（`D:/workmainGemini/rtx-remix-gtnh-angelica-translucent`）
- **离线测试与探针结果**：
  - `gradlew.bat test :renderer-core:test`：**152/152 全部通过**（root `77` + `:renderer-core` `75`，0 failures / 0 errors / 0 skipped；含新增 `CeleritasTranslucentCaptureTest` 水体向内背面与 CTM 贴图 2 组跨 `COMPACT`/`VANILLA_LIKE` 回归及 `TranslucentMediaBoundaryTest` 水体背面内收用例）
  - `tools/fixtures/RenderOwnershipProbe`（真实隐藏 OpenGL 4.5 上下文，`NVIDIA GeForce RTX 5070/PCIe/SSE2 / 4.5.0 NVIDIA 621.24`，直连正式无 QA `reobfJar`）：
    - Core Profile：`depth-write-disabled host`（Forge）与 `depth-writing host`（Angelica）各 **21/21 用例全部通过**，并新增验证 `supportsPrimaryTerrain` 接受 `GL_STENCIL_TEST + GL_ALWAYS`、拒绝背面限制模板（`GL_EQUAL`），以及 `unresolved section bounds`、`chest depth buffer release` 通过
    - Compatibility Profile：**`GL_ALPHA_TEST` + `GL_BLEND` + 非索引 `GL_COLOR_WRITEMASK` 隔离与恢复验证通过**（开启 `GL_ALPHA_TEST`、`GL_BLEND` 及 `glColorMask(false, true, false, true)` 时物理透明掩码完整写入 RGBA 四通道且绘制后三项状态准确恢复）
- **实机视觉验收结果（`GTNH RTX Biome QA`，Angelica 2.2.43 启用，RTX 5070）**：
  - 完整覆盖 **Angelica Compact**（`use_compact_vertex_format: true`）与 **Angelica Vanilla-like**（`use_compact_vertex_format: false`）双顶点格式，各 6 组同机位截图（`scene1-off` / `scene1-on1` / `scene1-on2`、`scene2-off` / `scene2-before-rebuild` / `scene2-after-rebuild`）全部通过（`ANGELICA_QA [compact] PASS`、`ANGELICA_QA [vanilla-like] PASS`）：
    - **Scene 1（水与染色玻璃及宿主回退）**：静水、流水溢流道、水上及水下红/蓝染色玻璃均在首次 `RTX on` 与 `off → on` 稳定呈现 RTX 折射波纹与介质透射/反射，无原版蓝水回漏；前景 `Blocks.portal` 与 `gregtech:gt.blockglass1@0` 完整保留宿主绘制（`0/1 translucent sections pending or host-only`）。
    - **Scene 2（工业玻璃、跨区块重建与格栅对照）**：`IC2:blockAlloyGlass` 金属边框单次绘制、窗格正常折射；`bartworks:BW_TieredGlass`（`@0`/`@6`/`@10` 跨档且跨 `X=15|16` 区块边界）与 `bartworks:BW_ExtraGlass`（`@0`/`@1`）紧贴水池无撕裂缝隙、无 Z-fighting；`gregtech:gt.blockglass1@6` 腔室格栅稳定留在宿主回退；跨 `X=15|16` 连续两次区块重建前后均保持 `0/3 translucent sections pending or host-only`（Compact `87 RTX primary terrain frames` / `112 deferred water` / `112 stained glass/ice` / `86 clear glass`；Vanilla-like `86 RTX primary terrain frames` / `111 deferred water` / `111 stained glass/ice` / `85 clear glass`）。
  - 验收结束后已将 QA 实例 `angelica-options.json` 恢复为 `use_compact_vertex_format: true`，并将 QA mods 目录替换为正式无 QA 成品 JAR。
- **正式无 QA 成品 JAR**：
  - `D:/workmainGemini/rtx-remix-gtnh-angelica-translucent/build/libs/rtxremixgtnh-0.1.0-alpha.1.jar`
  - SHA-256：`14D681CBFBA5F9608798F076FA31DB40C0F7D354E6313D60FAD2F8398F3ADDC1`
  - 已核验 `335` 条目中 `AngelicaQa*` / `ForgePassQa*` / `qa` 匹配数为 **`0`**，`META-INF/MANIFEST.MF` 无 QA coremod 引导项

### 1. 四项 Angelica 透明归属根因与修复

1. **Angelica 2.2.43 GLSM 与索引颜色掩码 / 混合状态失步（`GeometryDepthMask.java`）**：
   - 根因：Angelica 2.2.43 的 `glGetBooleani_v` 仅写入单字节且 GLSM 不追踪 `glColorMaski` / `glDisablei(GL_BLEND, 0)`，导致保存/恢复颜色掩码和混合状态时破坏宿主 GLSM 缓存。
   - 修复：统一改为非索引 `glGetBooleanv(GL_COLOR_WRITEMASK, colorMask)` / `glColorMask(...)`，并将 `GL_BLEND` 纳入 `STATES` 以非索引 `glDisable(GL_BLEND)` / 恢复方式隔离。
2. **主地形条件过严拒收非限制模板测试（`TerrainComposite.java`）**：
   - 根因：Angelica 环境下 `GL_STENCIL_TEST` 可能处于开启但 `GL_STENCIL_FUNC == GL_ALWAYS && GL_STENCIL_BACK_FUNC == GL_ALWAYS` 的无限制状态，`canCaptureDeferredRaster` 已放行，但 `supportsPrimaryTerrain` 仍硬判 `!glIsEnabled(GL_STENCIL_TEST)`，导致 `0 RTX primary terrain frames` 且清玻璃无法触发 `clear glass composites`。
   - 修复：抽取共用 `unrestrictiveStencil()`，在 `canCaptureDeferredRaster` 与 `supportsPrimaryTerrain` 保持一致（仍严格拒绝会裁剪片元的模板函数）。
3. **Angelica MCPatcherForge CTM 玻璃贴图被判未知精灵而整块回退（`AngelicaCtmSprites.java`、`CeleritasTranslucentCapture.java`）**：
   - 根因：Angelica 内置 MCPatcherForge CTM 会将玻璃相邻面替换为 CTM 连接图集精灵，原有 `GlassSprite.sides` 仅采集 `block.getIcon(side, meta)`，导致相邻染色玻璃/工业玻璃被判 `incompleteGlass` 整块回退宿主（基线日志 `0 stained glass/ice composites`）。
   - 修复：新增 `AngelicaCtmSprites.collect(block, meta, baseIcons)`，在检测到 Angelica 加载后通过 `CTMUtils` 读锁安全读取注册到该 `(block, meta)` 及基础精灵链上的合法 CTM 覆盖精灵并纳入 `GlassSprite` UV 白名单；非 Angelica 环境直接短路返回空列表，未知精灵仍整块原子回退宿主。
4. **原版 `RenderBlocks.renderBlockLiquid` 向内水体背面越界归属与介质分离反转（`CeleritasTranslucentCapture.java`、`TranslucentMediaBoundary.java`、`TerrainMediaSnapshot.java`、`TerrainScene.java`）**：
   - 根因：`renderBlockLiquid` 对水体侧面与顶面底侧均双面输出向内背面，仅内缩 `0.001 < INWARD (1/256)`；沿 `-normal` 采样会跨过方块平面落入相邻方块（如紧邻的染色/硼硅玻璃），既导致水体背面漏入 `TRANSLUCENT_FALLBACK` 并污染相邻玻璃置位 `incompleteGlass`，又在 `TranslucentMediaBoundary.separateMedia` 中被误判归属相邻介质而反方向内收。
   - 修复：`CeleritasTranslucentCapture.classify` 对 `waterSprite` 在 `-normal` 未命中且 `normal.y <= 0.5f`（排除不会双面输出的向上顶面，避免误吞下方非水体方块）时沿 `+normal` 回溯水体归属；`TranslucentMediaBoundary.separateMedia(..., expectedMedium)` 与 `TerrainMediaSnapshot.separate(..., expectedMedium)` / `TerrainScene` 同步为水体层传入 `WATER` 介质 ID，使水体背面正确向水体内部内收 `MEDIA_GAP`。

---

## Forge 同帧模式原版蓝水修复专项：`gemini/forge-sameframe-water`（基于 `codex/renderer-next` `015c90e` + 现场 Pass 1 未提交改动）

- **基准 Commit**：`015c90e`（带入 `D:/workmain/rtx-remix-gtnh` 当时未提交的 Forge Pass 1 采集改动，未修改 `D:/workmain`、`F:/prism/290` 或用户测试实例）
- **独立分支 / Worktree**：`gemini/forge-sameframe-water`（`D:/workmainGemini/rtx-remix-gtnh-forge-water`）
- **离线测试与探针结果**：
  - `gradlew.bat test :renderer-core:test`：**全部通过**（含新增 `ForgeDisplayListStateTest` 3 组状态机用例）
  - `tools/fixtures/RenderOwnershipProbe`（真实隐藏 OpenGL 4.5 上下文，`NVIDIA GeForce RTX 5070 / OpenGL 4.5.0 NVIDIA 621.24`，直连正式 `reobfJar`）：
    - Core Profile：`depth-write-disabled host`（Forge）与 `depth-writing host`（Angelica）各 **21/21 用例全部通过**（含新增染色玻璃 TIR 天空反射、水面天空反射、未追踪帧拒绝 3 项用例），以及 `unresolved section bounds`、`chest depth buffer release` 通过
    - Compatibility Profile：**新增 `GL_ALPHA_TEST` 隔离验证通过**（开启 `GL_ALPHA_TEST` + `GL_GREATER, 0.1f` 时物理透明与回退掩码正常写入且状态正确恢复）
- **实机视觉验收结果（`GTNH RTX Biome QA`，Angelica 禁用，RTX 5070）**：
  - 同机位截图覆盖 `RTX off`、首次 `RTX on`（`stage-2`）、`RTX off → on`（`stage-3`），场景包含静水、流水溢流道、染色玻璃前后的水面、同区块 `Blocks.portal` 标准 Pass 1 回退与跨区块 `gregtech:gt.blockglass1` 自定义 ISBRH 回退
  - 首次 `on` 与 `off → on` 均稳定显示 RTX 折射水面（含波纹与池底棋盘折射）与完整染色玻璃折射/全内反射，无原版蓝水回漏、无玻璃底边紫带残留，紧邻 `Blocks.portal` 与跨区块 `gregtech:gt.blockglass1` 均保留宿主画面；未解析透明区块计数从 `1499/1500` 收敛为 **`1/2 translucent sections pending or host-only`**（无跨区块自定义块时为 **`0/1`**）
- **正式无 QA 成品 JAR**：
  - `D:/workmainGemini/rtx-remix-gtnh-forge-water/build/libs/rtxremixgtnh-0.1.0-alpha.1.jar`
  - SHA-256：`ED877498D798E3EE4BB8936D3F3BA51172BFF187148BDA7B9A13BA59CB8E1766`
  - 已核验 `334` 条目中 `ForgePassQa*` / `qa` 匹配数为 **`0`**，`META-INF/MANIFEST.MF` 无 QA coremod 引导项

### 1. 三项根因与按渲染归属的修复

1. **兼容上下文 `GL_ALPHA_TEST` 丢弃 100% 物理透明/回退掩码（主因：为什么 `deferred water composites=99` 但画面仍是原版蓝水）**：
   - 诊断实测：`deferredWaterGeometry=(0,64,0 v=1392)` 顶点与相机投影均正确（视锥内 CCW），但 `waterMask` 扫描为 `hits=0`、`fallbackMask` 同样全空。
   - 根因：`GeometryDepthMask.FRAGMENT` 输出 `surface = vec4(gl_FragCoord.z, glassSurface, previewDepth, 0.0)`（`alpha = 0.0`），且未关闭 `GL_ALPHA_TEST`。Minecraft 1.7.10 运行在 OpenGL 4.5 兼容上下文，`dispatchRenderLast` 前 `GL_ALPHA_TEST (GREATER, 0.1)` 处于开启态，导致兼容上下文下 GLSL 330 core 片元着色器输出 `alpha = 0.0` 被全部丢弃；像素随后落入 `preserveLaterRaster` 检查到 `beforeLateColor != rasterColor` 而丢弃，画面全部保留 Forge Pass 1 混合后的原版蓝水与红玻璃。
   - 修复：`GeometryDepthMask.java` 将 `surface.a` 改为 `1.0`，并在 `GeometryDepthMask.java` 与 `TerrainComposite.java` 中按 `GL_CONTEXT_COMPATIBILITY_PROFILE_BIT` 检测兼容上下文并保存/关闭/恢复 `GL_ALPHA_TEST`（同时补充 `GL_COLOR_LOGIC_OP`、`GL_POLYGON_OFFSET_FILL`、`GL_RASTERIZER_DISCARD`、`GL_SAMPLE_ALPHA_TO_COVERAGE` 隔离），不影响 Core Profile 探针上下文。
2. **ArchaicFix `MixinWorldRenderer.forceRender` 导致 `1499/1500 translucent sections pending or host-only`**：
   - 字节码与实机日志证实：`archaicfix-0.8.2.jar` 在 `WorldRenderer.markDirty()` 尾部强制置 `skipRenderPass[0] = false; skipRenderPass[1] = false;`。`RenderGlobal.loadRenderers()` 创建的全部未初始化空 `WorldRenderer` 因此被 `renderSortedRenderers` 放入 `glRenderLists`（`verZero=1552/1553, dirty=1552`）。修复 `GL_ALPHA_TEST` 后，若不过滤这些空显示列表，其包围盒会通过 `nearSectionBounds` / `fallbackTranslucencyMask` 误挡正常 RTX 水面。
   - 修复：在 `ForgeTerrainBuild.DisplayListState` + `WorldRendererMixin` 中无条件追踪 `setDontDraw()` 重置与 `updateRenderer()` 实际编译结果（`compiledPass0/1` 与 `pass0/1ListNonEmpty`），在 `RenderGlobalMixin.remixGtnh$translucentBuilds`（先校验 `rendered == glRenderLists.size()`）和 `remixGtnh$submitOpaqueLayer` 中仅过滤确定从未编译过的空列表（`EMPTY_DISPLAY_LIST`），对“曾编译过但现已清空、又被 ArchaicFix `markDirty` 强行开启”的过期列表返回 `STALE_DISPLAY_LIST (-1)` 走保守宿主回退；`TerrainSection.discarded` 同步改用 `!hasAnyCompiledPass()`。
3. **染色玻璃/水面全内反射（TIR）与天空反射被 `hitsAtOrBeyond` 误拒（实机审图发现的底边紫带与零星蓝点）**：
   - 诊断实测：红色染色玻璃底边 40% 区域发生底面全内反射（入射 35° → 折射 22.2° → 底面入射角 67.8° > 临界角 41.1°）反射至天空，DXVK-Remix 输出 `remixDepth = 1.00000`；原 `hitsAtOrBeyond` 仅接受 `0 < traced < 1`，在 `background < 1.0` 时拒绝该像素导致底边露出宿主混合紫带（`#6D549C`）。
   - 修复：`TerrainComposite.java` 中已通过 `visiblePhysicalSurface` 归属校验的物理透明表面允许 `traced >= 1.0`（保留 `traced <= 0.0` 未追踪帧拒绝与 `0 < traced < front` 前景遮挡拒绝）。

---

## 工业玻璃归属与介质边界专项：`gemini/industrial-glass-ownership`（基于 `codex/renderer-next` `c1c75d5`）

- **基准 Commit**：`c1c75d5` (`origin/codex/renderer-next`，未改动主分支、未触碰 `D:/workmain`、未启动 Minecraft、未改主帧调度与整层停画回退)
- **独立分支 / Worktree**：`gemini/industrial-glass-ownership`（`D:/workmainGemini/rtx-remix-gtnh-industrial-glass`）
- **离线测试结果**：
  - `gradlew.bat test :renderer-core:test`：**146/146 全部通过**（root `72` + `:renderer-core` `74`，0 failures / 0 errors / 0 skipped；含新增 `IndustrialGlassOwnershipTest` 5 组跨三格式实调测试）
  - `tools/fixtures/RenderOwnershipProbe`（真实隐藏 OpenGL 4.5 上下文，`NVIDIA GeForce RTX 5070 / OpenGL 4.5.0 NVIDIA 621.24`）：**`depth-write-disabled host`（Forge）与 `depth-writing host`（Angelica）各 16/16 用例全部通过（32/32）**，含新增 3 项 IC2 Pass 0 边框/窗格/回退用例
- **实机视觉状态**：全部游戏内光追画面留待 Codex 在 RTX 5070 实机验收

### 1. 本轮接入改动清单

1. **IC2 强化玻璃（`IC2:blockAlloyGlass` / `BlockTexGlass`，Pass 0）**：
   - `TerrainScene.Layer` 新增 `IC2_REINFORCED_GLASS("gtnh:ic2_reinforced_glass")`，`isClearGlass() == true`（与 `CLEAR_GLASS` 同享 `ClearGlass(CLEAR_CUTOUT, CLEAR_VOLUME)` 双网格、`ChunkManager.drawClearGlass` 严格互斥提交：物理玻璃启用时隐藏 `CLEAR_CUTOUT` 仅提交一次 `CLEAR_VOLUME`（`useDiffuseLayer=true`, `transmittanceTexture=0`, `IOR=1.54`），未启用/预览不可用时隐藏 `CLEAR_VOLUME` 仅提交一次 `CLEAR_CUTOUT`）。
   - `TerrainOptics` 缓存并解析 `IC2:blockAlloyGlass`；启用时返回 `IC2_REINFORCED_GLASS`，配置禁用（`enableIndustrialGlass=false` 或 `rule.IC2:blockAlloyGlass=host_raster`）时返回 `HOST_CUTOUT`。
   - `CeleritasTranslucentCapture.captureOpaque` 将 `IC2:blockAlloyGlass` 由写死 `HOST_CUTOUT` 改为按 `GlassSprite.sides(...)` 校验实时图集 UV（支持资源包替换），任一面未知 UV、`clearGlass=false` 或配置禁用时整块原子回退 `HOST_CUTOUT`。
   - `WorldRendererMixin`（Forge Pass 0）接入 `ForgeGlassCapture.classifyPass0`：校验 `GL_QUADS` / 对齐 / 纹理状态与 6 面 `getIcon` UV，捕获时置 `captureAlbedo=true` 剥离 Forge 方向阴影与顶点 AO 防止污染 `useDiffuseLayer=true` 金属边框；挖掘裂纹覆盖、未知 UV、配置禁用或不完整捕获时回退 `HOST_CUTOUT` 并置 `opaqueSupported = false`。
2. **BartWorks 硼硅玻璃（`bartworks:BW_TieredGlass@0..10` / `BWBlocksGlass` 与 `bartworks:BW_ExtraGlass@0..5` / `BWBlocksGlass2`，Pass 1）**：
   - 经 `gregtech-5.09.54.265.jar` 字节码二次核验：`bartworks.MainMod` 实际以 `BW_TieredGlass` / `BW_ExtraGlass` 注册，无 `colorMultiplier`，`getIcon(side, meta)` 越界回落 `texture[0]`；`BWBlocksGlass.shouldSideBeRendered` 跨全部 `0..10` 档位剔除共享面，`BWBlocksGlass2.shouldSideBeRendered` 跨 `0..5` 剔除，但 **两者互不剔除**。
   - `TerrainScene.Layer` 新增 `BW_BOROSILICATE_GLASS("gtnh:bw_borosilicate_glass")`（`BW_TieredGlass@0..5`）、`BW_HIGH_TIER_BOROSILICATE_GLASS("gtnh:bw_high_tier_borosilicate_glass")`（`BW_TieredGlass@6..10`）、`BW_EXTRA_BOROSILICATE_GLASS("gtnh:bw_borosilicate_glass")`（`BW_ExtraGlass@0`）、`BW_TRANSPARENT_BOROSILICATE_GLASS("gtnh:bw_transparent_borosilicate_glass")`（`BW_ExtraGlass@1..5`，`useDiffuseLayer=true`）；`TerrainAtlas` 改按 `layer.profileId()` 缓存原生材质，复用共享 profile 句柄。
   - `TerrainMediaSnapshot` 通过 `mediumFor(block, meta, optics, waterEnabled)` 统一解析工业玻璃介质 ID：`IC2_REINFORCED_GLASS = 37`，全部 `BW_TieredGlass@0..10` 共享 `38`（与 `BWBlocksGlass` 跨档面剔除及统一 `IOR=1.47` 严格对齐，避免 `separateMedia` 在无内部面的垂直邻面上撕开缝隙），全部 `BW_ExtraGlass@0..5` 共享 `39`（与 `BW_TieredGlass`、水 `1`、冰 `2`、IC2 `37` 及原版玻璃相邻时自动在双侧内收 `1/4096`，跨区块 `X=15|16` 同样生效）。
   - `CeleritasTranslucentCapture.capture` 与 `WorldRendererMixin`（经 `ForgeGlassCapture.classifyPass1`）均按 `getIcon(side, meta)` 动态校验 UV，支持资源包替换与单档 `host_raster` 禁用；`BW_ExtraGlass@1..5` 在 Forge Pass 1 同步剥离方向阴影/AO；未知 UV 整块回退 `TRANSLUCENT_FALLBACK`，不完整捕获回退宿主。
3. **GregTech 显式回退对照**：
   - `gregtech:gt.blockglass1@6`（腔室格栅）与 `meta 10`（含动态 `RenderOverlay`）在 `TerrainOptics.glassLayer` 中保持返回 `null`，介质为 `NO_MEDIUM (0)`，在 Forge / Celeritas Compact / Vanilla-like 下均稳定留在宿主回退（`TRANSLUCENT_FALLBACK`），且相邻 BartWorks 外表面保持平齐不误内收。
4. **验证代码与探针**：
   - 新增 `src/test/java/com/nvidia/rtxremix/gtnh/terrain/IndustrialGlassOwnershipTest.java`（直接调用 `TerrainOptics`、`CeleritasTranslucentCapture.captureOpaque`/`capture`、`ForgeGlassCapture.classifyPass0`/`classifyPass1`、`TerrainMediaSnapshot.capture`/`mediumFor` 覆盖 Forge、Celeritas Compact、Celeritas Vanilla-like）。
   - 扩展 `tools/fixtures/RenderOwnershipProbe.java`（`13 -> 16` 用例），补充 `ic2 clear glass opaque frame`、`ic2 clear glass transparent pane`、`ic2 clear glass host cutout fallback`，在真实 RTX 5070 OpenGL 4.5 上下文验证无重复混合、无双画边框与宿主回退保留。

### 2. 剩余 RTX 5070 实机验收清单（交由 Codex 执行）

1. **IC2 强化玻璃（Pass 0）**：
   - 在 Forge 与 Angelica（Compact / Vanilla-like）下放置 `IC2:blockAlloyGlass` 墙体，核对金属镂空边框在 RTX 下仅绘制一次（无原版边框与 RTX 边框双叠、无 Forge 方向阴影发暗），透过窗格看水/冰/实体无双重透射。
   - 切换资源包替换 `blockAlloyGlass.png`（`F3+T`），以及使用破坏裂纹挖掘或配置 `rule.IC2:blockAlloyGlass=host_raster` / `enableIndustrialGlass=false` 时确认无缝回退宿主绘制。
2. **BartWorks 硼硅玻璃（Pass 1）**：
   - 同区块与跨区块边界（`X=15|16`）并排放置 `BW_TieredGlass@0`（HV）、`@6`（UHV）、`@10`（UXV 帧动画贴图）、`BW_ExtraGlass@0`、`BW_ExtraGlass@1..5`（透明强化硼硅），核对跨档位接缝无撕裂开口、`BW_TieredGlass` 与 `BW_ExtraGlass` 交界无 Z-fighting、动画帧与自发光贴图正常刷新。
   - 验证 `BW_TieredGlass` / `BW_ExtraGlass` 与水、冰、`IC2:blockAlloyGlass` 直接相邻时介质边界清晰无闪烁，且水→玻璃与玻璃→水两个视线方向均无宿主叠色残留。
3. **GregTech 回退对照**：
   - 同区块紧邻放置 `gregtech:gt.blockglass1@6`（格栅）与 `meta 10`（含 GT 覆盖板/多方块 `RenderOverlay`）于 BartWorks 旁，核对两类对照方块保持宿主渲染且不被 RTX 覆盖或产生接缝错位。

---

## AE2 Round 3：`codex/renderer-next` (`42f389b`) 交叉审查与离线验证交付

- **审查对象**：`codex/renderer-next` `42f389b` (`Wire verified AE2 chunk capture into Forge and Angelica`，只读审查，未修改主分支与 Codex 主工作区)
- **独立分支 / Worktree**：`gemini/ae2-capture-audit` (`G:\work\rtx-remix-gtnh-ae2-capture`，仅新增离线测试与审查文档，未触碰主渲染与 Mixin 文件，便于零冲突 cherry-pick)
- **测试结果**：`gradlew.bat test :renderer-core:test` **137/137 全部通过（root 63 + renderer-core 74）**
- **实机视觉状态**：全部游戏内光追画面仍标为**待 RTX 5070 实机验证**（未启动游戏）

### 1. 本轮交叉审查发现清单（详证见 `AE2_MODEL_CAPTURE.md` §6）

1. **`[42f389b-AN-01]`（高）— Angelica `WorldSlice` 延迟主线程绘制遇到 `TileCableBus -> TileCableBusTESR` 升级或拆块时的失效 TE 漏判**
   - **文件**：`src/main/java/com/nvidia/rtxremix/gtnh/mixin/CeleritasAe2MeshingMixin.java` (L39-47)、`src/main/java/com/nvidia/rtxremix/gtnh/terrain/Ae2ModelCapture.java` (L177-181, L237-271)
   - **触发条件**：`createRebuildTask` 浅拷贝 `TileCableBus` 引用进入 `ClonedChunkSection`；在 `DeferredMeshScheduler` 执行 `captureDeferred` 前，玩家向该总线添加动态 TESR 部件（AE2 `TileCableBus.copyFrom` 将旧 TE 的 `CableBusContainer` 交换为空容器并 `invalidate()`）或拆除线缆。`captureDeferred` 通过 `mesh.slice` 仍读到已失效旧 TE，而 `snapshotFromTile` 未查 `tile.isInvalid()`，导致 `before == after == EMPTY_BUS` 未触发 `HOST_FALLBACK`。
   - **复现步骤**：运行 `Ae2ModelCaptureTest.angelicaDeferredFacadeLifecycleCancellationAndChunkUnload`（文末复现 `invalidatedOldTile.isInvalid() == true` 却返回 `EMPTY_BUS`）。
   - **建议 Codex 主分支修复**：`Ae2ModelCapture.snapshotFromTile` 增加 `if (tile == null || tile.isInvalid()) return null;`；`CeleritasAe2MeshingMixin` 在主线程额外比对 `Minecraft.getMinecraft().theWorld.getTileEntity(x, y, z) == sliceTile`，不一致即降级 `HOST_FALLBACK`。

2. **`[42f389b-AN-02]`（高）— `RemixAngelicaLoader.getMixins` 在晚期 Mixin 发现期调用 `Ae2ModelCapture.enabled()`**
   - **文件**：`src/main/java/com/nvidia/rtxremix/gtnh/loading/RemixAngelicaLoader.java` (L5, L20)、`src/main/java/com/nvidia/rtxremix/gtnh/terrain/Ae2ModelCapture.java` (L32, L171)
   - **触发条件**：`UniMixins` `LateMixinOrchestrationMixin.beforeConstructing` 在 `LoaderState.CONSTRUCTING` 且**早于 `selectConfigs`/`prepareConfigs`** 调用 `getMixins(Set<String> loadedMods)`。L20 调用 `Ae2ModelCapture.enabled()` 既绕开了入参 `loadedMods`（调 `Loader.isModLoaded`），又在晚期 Mixin 注册前提前触发 `Ae2ModelCapture` 类加载（引用 `Block`/`TileEntity`/`IBlockAccess`/`TerrainScene`）。
   - **复现步骤**：启用 `-Drtxremix.gtnh.captureAe2=true` 启动 GTNH + Angelica + AE2，观察 `LateMixinOrchestrationMixin.beforeConstructing` 字节码调用序（`getMixins` 在 offset 313，`invokeSelectConfigs`/`invokePrepareConfigs` 在 offset 541/548）。
   - **建议 Codex 主分支修复**：`RemixAngelicaLoader.getMixins` 改为 `Boolean.getBoolean("rtxremix.gtnh.captureAe2") && loadedMods.contains("appliedenergistics2")`，移除 `Ae2ModelCapture` import。

3. **`[42f389b-FG-01]`（高）— Forge Pass 0 全遮挡 `BlockCableBus` 因 AE2 `BusRenderHelper.renderThis()` 先递增 `itemsRendered` 导致误判 `opaqueSupported = false`**
   - **文件**：`src/main/java/com/nvidia/rtxremix/gtnh/mixin/WorldRendererMixin.java` (L148-152)
   - **触发条件**：Forge（非 Angelica）下，一个 `BlockCableBus`（纯 `PartCableSmart` / `PartInterface`）被 6 个不透明方块完全遮挡，Pass 0 写入 0 顶点（`end == start`）。字节码证实 `BusRenderHelper.renderThis()` 在面剔除**之前**即执行 `itemsRendered++`，故 `RendererCableBus.renderInWorld` 返回 `drew == true`。L148 `if (stable && !drew && end == start && ...)` 因 `!drew` 为假而跌入 `coversForgeBlock(..., start, start, ...)` 返回 `false`，将整个区块的 `opaqueSupported` 置为 `false`。
   - **复现步骤**：运行 `Ae2ModelCaptureTest.forgeRealPass1AlphaPassEmptyDrawPreservesWaterAndIceWhileUnknownVerticesFallback`（Case D 复现条件），或在 Forge 下用 6 个石块包住一根智能线缆。
   - **建议 Codex 主分支修复**：Pass 0 L148 移除 `!drew`（改为 `if (stable && end == start && (before.isNativeCapturable() || before == CaptureDisposition.EMPTY_BUS)) return drew;`）；Pass 1 L142 保持 `!drew && end == start` 不变。

4. **`[42f389b-AN-03]`（中）— `CeleritasAe2MeshingMixin` 未对 `after` 对称检查 `renderer.hasOverrideBlockTexture()`**
   - **文件**：`src/main/java/com/nvidia/rtxremix/gtnh/mixin/CeleritasAe2MeshingMixin.java` (L43-46)
   - **建议 Codex 主分支修复**：在 `textureOverride` 时同步将 `after` 置 `HOST_FALLBACK`，与 `WorldRendererMixin` L135/139 对齐。

5. **已验证通过的关键链路与观察项（`[42f389b-FG-02]`）**：
   - **Angelica 2.2.43 延迟绘制 / 取消 / 卸载**：`DeferredSectionMesh.isObsolete()`（`isCancelled || isDisposed || lastBuiltFrame > buildTime`）、`RenderSectionManager.filterChunkBuildResults`、`RenderRegionManagerMixin`、`TerrainSectionStore` 以及 Worker1 -> Main -> Worker2 队列 happens-before 链经字节码核验完整闭环。
   - **Forge 真实 `WorldRenderer` + `Tessellator` Pass 1 (`AlphaPass=true`)**：`WorldRenderer.preRenderBlocks` 的 `setTranslation(-posX, -posY, -posZ)` 保证局部坐标 `[0, 16)` 正确；纯智能线缆在 Pass 1 实测 `itemsRendered == 0`（`drew == false && end == start`），与水/冰同区块时完整保留透明覆盖，写入未知 Pass-1 顶点时可靠回退宿主（关注项：同区块水/冰 + 未知 Pass-1 线缆混排时留待 RTX 5070 复核无重绘叠影）。

### 2. 本轮新增可重复离线用例（零冲突追加于 `Ae2ModelCaptureTest.java`）

- 复现命令：
  ```powershell
  .\gradlew.bat test --tests "com.nvidia.rtxremix.gtnh.terrain.Ae2ModelCaptureTest" `
    -PgtnhGameDir="C:\Users\1\AppData\Roaming\PrismLauncher\instances\290\.minecraft" `
    -PprismLibraries="C:\Users\1\AppData\Roaming\PrismLauncher\libraries" --no-daemon
  ```
- `angelicaDeferredFacadeLifecycleCancellationAndChunkUnload`：跨 `COMPACT` 与 `VANILLA_LIKE` 完整覆盖“干净智能线缆 (`T0`) -> 加伪装板 (`T1`) + 取消构建丢弃 -> 拆伪装板 -> 旧 `T1` 延迟上传保守落入 `HOST_CUTOUT` 不泄露进 `MACHINE` -> 新 `T2` 上传恢复 `MACHINE` 接管 -> 迟到旧 `T1` 拒收 -> 区块卸载 (`isDisposed()`) 干净退役”，并附 `[42f389b-AN-01]` 失效 TE 复现断言。
- `forgeRealPass1AlphaPassEmptyDrawPreservesWaterAndIceWhileUnknownVerticesFallback`：直接驱动真实 Minecraft/Forge `Tessellator`（`startDrawingQuads` + 非零区块 `setTranslation(-32, -64, 48)` + `addVertexWithUV`），在同区块“智能线缆 + 水 + 冰”下验证：① `AlphaPass=true` 空 Pass 1 完整保留 `WATER`/`ICE` 覆盖与局部坐标；② 不支持部件写入未知 Pass-1 顶点触发 `translucentSupported = false` 宿主回退；③ 即便 disposition 标为 `isPass1NoOp()` 但实际写出顶点仍触发宿主回退；④ 附 `[42f389b-FG-01]` Pass 0 全遮挡线缆 `!drew` 复现断言。

---

## AE2 Rounds 1–2：GTNH 2.9.0 AE2 模型采集专项（历史归档，已合入 `42f389b`）

- **基准 Commit**：`fdb0716` (`codex/renderer-next`)
- **独立分支 / Worktree**：`gemini/ae2-capture-audit` (`G:\work\rtx-remix-gtnh-ae2-capture`，未修改 Codex 主工作区与主渲染核心类，保留原版绘制)
- **测试结果**：`gradlew.bat test :renderer-core:test` **135/135 全部通过（root 61 + renderer-core 74）**
- **实机视觉状态**：游戏内光追显示、频道条/状态灯观感与实机并发切换均标为**待 RTX 5070 实机验证**（未启动游戏）

### 可单独 Cherry-Pick 的提交

| 顺序 | Commit SHA | 内容 | 冲突风险 |
| --- | --- | --- | --- |
| 1 | `67acfe8` | `Add first-batch AE2 smart cable and interface capture classifier and offline tests`（Round 1：`Ae2ModelCapture.java` 与 `Ae2ModelCaptureTest.java`，纯新增） | **无** |
| 2 | `7ffd3c1` | `Add GTNH 2.9.0 AE2 render entrypoint audit and Codex integration handoff`（Round 1：`AE2_MODEL_CAPTURE.md` 与 `GEMINI_HANDOFF.md`） | 仅 `GEMINI_HANDOFF.md` 增量 |
| 3 | `07a17cc` | `Fix AE2 partial-overlap overlay leak, add versioned snapshots, and test reflection bridge`（**AE2 Round 2 代码与回归**：修复部分重叠叠层漏判、新增 `SectionSnapshot` / `splitPass0SurfaceVersioned`、升级 `ClassValue` 线程安全反射桥、补齐 3 组跨三后端离线回归与实际反射桥用例） | **无**（仅更新 `Ae2ModelCapture.java` 与 `Ae2ModelCaptureTest.java`） |
| 4 | 本次文档提交（见 `git log -n 1`） | `Document AE2 partial-overlap fix, Angelica build-version hooks, and Round 2 handoff`（更新 `AE2_MODEL_CAPTURE.md` §4 与 `GEMINI_HANDOFF.md`） | 仅 `GEMINI_HANDOFF.md` 增量 |

### AE2 Round 2 修复、复现步骤与 Angelica 版本绑定挂钩说明（详证见 `AE2_MODEL_CAPTURE.md` §4）

1. **修复部分重叠叠层漏判（`07a17cc`）**：
   - **改动**：`Ae2ModelCapture.splitPass0Surface` 将叠层检测从精确 6 元组 `BlockFaceKey` 改为按 `PlaneKey(owner, direction, plane)` 收集 2D 矩形 `FaceRect(minA, minB, maxA, maxB)`；同平面出现任意**不同边界但 2D 内部严格重叠**的四边形（包含 3 层同尺寸 + 1 层更小或跨缝重叠，以及即使总层数 `<=3` 但 `TerrainFaceLayers.separate` 无法分离的小贴片）立即整块原子回退 `HOST_CUTOUT`；**同平面但 2D 内部不相交**（仅共边相接的中心盒+左右臂、或带间隙的同平面子面）与**正常 3 层同尺寸频道面**保持在 `MACHINE`。
   - **离线复现命令**：
     ```powershell
     .\gradlew.bat test --tests "com.nvidia.rtxremix.gtnh.terrain.Ae2ModelCaptureTest" -PgtnhGameDir="..." -PprismLibraries="..." --no-daemon
     ```
     - `partialOverlapSmallerOverlayFallsBackWhileThreeLayerAndDisjointCoplanarStayMachine` 覆盖 `FORGE`、`VANILLA_LIKE`、`COMPACT`：验证 `x=2`（正常 3 层）与 `x=3`（同平面共边/带间隙 7+2 个互不重叠四边形）留在 `MACHINE` 且分离后 `isClean()==true`；`x=4`（3 层 + 缩小内含第 4 层）、`x=5`（3 层 + 跨缝第 4 层）、`x=6`（1 层 + 缩小重叠）整块回退 `HOST_CUTOUT`。
2. **Angelica 网格与 AE2 总线状态版本核对（“旧网格含伪装板，上传前已拆掉”）**：
   - **当前接口结论**：`angelica-2.2.43.jar` 的 `ClonedChunkSection.tileEntities` 仅浅拷贝 `TileEntity` 引用，`FacadeContainer.removeFacade` 原地修改 `TileCableBus`，且 `RenderRegionManager.uploadMeshes` 的 `ChunkBuildOutput` 不含构建期部件快照——**因此仅靠当前 `RenderRegionManagerMixin` 无法把 `uploadMeshes` 与 `T0` 部件状态绑定**。
   - **可挂钩精确位置（供 Codex 接线，统一覆盖工作线程与主线程延迟构建）**：
     - **采样点**：`com.gtnewhorizons.angelica.rendering.celeritas.AngelicaChunkBuilderMeshingTask.drawBlock(Block, int, int, int, int, Tessellator, RenderBlocks)`（反汇编确认 `execute()` 与 `captureDeferred()` 共同调用此处）。`pass == 0` 绘制 AE2 方块前后各调一次 `Ae2ModelCapture.inspectBlock(block, blockAccess.getTileEntity(x, y, z))`，写入 `SectionSnapshotBuilder.recordBlock(lx, ly, lz, before, after)`（若绘制瞬间主线程并发修改导致 `before != after`，自动保守降级 `HOST_FALLBACK`）。
     - **版本绑定点**：`AngelicaChunkBuilderMeshingTask.finalizeSection(...)` `@At("RETURN")`（`execute()` 与 `finishDeferred()` 共同收敛于此），将 `builder.build(this.buildTime)` 挂到返回的 `ChunkBuildOutput`（Mixin 载体接口）。
     - **上传消费与保守回退条件**：`RenderRegionManagerMixin.remixGtnh$captureMeshes` 调用 `Ae2ModelCapture.splitPass0SurfaceVersioned(cutout, build.buildTime, snapshot, liveFallback)`：
       - `snapshot != null && snapshot.buildTime() == build.buildTime`：严格使用构建期 `snapshot::at`（`T0` 含伪装板旧网格进 `HOST_CUTOUT`，`T1` 无伪装板重建网格进 `MACHINE`）；
       - 快照缺失或 `snapshot.buildTime() != build.buildTime`：保守把所有 `BlockCableBus` 强制降级为 `HOST_FALLBACK`（`HOST_CUTOUT`），绝不用实时世界状态把未知版本的线缆网格提升进 `MACHINE`（仅无部件/无伪装板的完整方块 `BlockInterface` 仍可进 `MACHINE`）。
   - **离线复现用例**：`staleMeshWithRemovedFacadeFallsBackWithVersionedSnapshotAndConservativeGuard` 跨三格式复现 `T0`（含 1 层未遮盖伪装板旧网格）-> `T1` 拆伪装板 -> `T2` 上传：证明纯实时查询会漏入 `MACHINE`，而 `splitPass0SurfaceVersioned`（含 `T0` 绑定快照、缺失快照、版本失配快照与绘制期 `before!=after` 撕裂）均安全回退 `HOST_CUTOUT`，`T1` 重建到达后再升回 `MACHINE`。
3. **实际 AE2 反射桥离线用例与线程安全加固**：
   - `Ae2ModelCapture.ReflectionBridge` 升级为 `ClassValue<ReflectionBridge>`（线程安全且支持 `TileCableBus` 与 `TileCableBusTESR` 多子类无抖动缓存）。
   - `reflectionBridgeInspectsRealAe2MethodContractForSmartCableFacadeAndDynamicTesr` 使用真实 `TileEntity` 子类（`FakeTileCableBus` + `FakeTileCableBusTESR`）、真实 `ForgeDirection` 与内存类加载器构造的精确 AE2 FQCN（`PartCableSmart` / `PartInterface` / `PartTerminal`），直接调用 `Ae2ModelCapture.snapshotFromTile(tile)` 验证纯智能线缆、智能线缆+面板接口、伪装板、动态 TESR、未知部件及非 AE2 TE 回退。

### 仍待验证事项（留待 Codex 接线后与 RTX 5070 实机验收）

1. **主渲染接线验证（Codex 侧）**：Forge `WorldRendererMixin`（Pass 0 放行 + Pass 1 `isPass1NoOp()` 空绘制保护）与 Angelica `AngelicaChunkBuilderMeshingTask`（`drawBlock` / `finalizeSection`）+ `ChunkBuildOutput` + `RenderRegionManagerMixin` 实装后，需在 GTNH 2.9.0 客户端实测真实 `TileCableBus`（含 `ApiPart.getCombinedInstance` ASM 合并类）与 `TileCableBusTESR` 的反射命中。
2. **RTX 5070 实机画面验收**：
   - ME 智能线缆 3 层频道条与面板 ME 接口状态灯在 Forge / Celeritas Compact / Vanilla-like 下是否彻底无共面 Z-fighting；
   - 线缆连断、增删面板接口、拆除伪装板瞬间切换及动态 TESR 部件（如存储监控器）拆装时无残留几何与闪烁；
   - 全亮频道灯 / 状态灯与 `BlockInterface` 堵料红染在 RTX 光照下的实际观感（评估是否补充 `AtlasMaterials.isMachineIndicator` 自发光映射）。

### 1. Forge & Angelica 实际渲染入口汇总（详证见 `AE2_MODEL_CAPTURE.md` §1）

- **完整方块 ME 接口（`appliedenergistics2:tile.BlockInterface` / `TileInterface`）**：
  - `WorldRender.INSTANCE`（ISBRH，`@ThreadSafeISBRH(perThread=true)`）-> `RenderBlockInterface.renderInWorld` -> `RenderBlocks.renderStandardBlock`（或堵料时 `renderStandardBlockWithColorMultiplier`）-> `Tessellator`。
  - **无 TESR**（`hasTESR()==false`）、**无缓存模板**、世界渲染**无原始 `GL11`**；Forge 走 Pass 0，Angelica 走工作线程 `IsbrhDispatch` -> **`solid` pass**（`isOpaque==true`）。
- **ME 智能线缆（`PartCableSmart`）与面板 ME 接口（`PartInterface`）**：
  - 挂载于 `appliedenergistics2:tile.BlockCableBus` / `TileCableBus`。两者均返回 `requireDynamicRender()==false`，因此**无 TESR**（仅当同一总线挂了动态部件时才升级为 `TileCableBusTESR` 绑定 `TESRWrapper`）。
  - 经 `WorldRender` -> `RendererCableBus.renderInWorld` -> `CableBusContainer.renderStatic` -> `CableRenderHelper.renderStatic` -> `RenderBlocksWorkaround` (`extends RenderBlocks`) -> `Tessellator`，世界渲染**无原始 `GL11`**。
  - `ISimplifiedBundle` 实为 `RenderBlocksWorkaround$LightingCache`（仅缓存 AO/亮度，**不是**网格/显示列表模板，每次重建仍实时写 `Tessellator`）。
  - **关键 Pass 与叠层特征**：GTNH 2.9.0 配置确认 `B:AlphaPass=true`，`BlockCableBus.canRenderInPass(0)` 和 `canRenderInPass(1)` 均为 `true`，但 `PartCableSmart` 与 `PartInterface` **仅在 Pass 0 输出顶点**（Pass 1 输出 0 顶点）；其中 `PartCableSmart` 每条连接臂暴露面同平面叠绘 **3 层**（底色 + 暗频道 + 亮频道），`PartInterface` 第 3 盒 4 个侧面同平面叠绘 **2 层**（底面 + `PartMonitorSidesStatusLights`）。Forge 走 Pass 0（目前进 `Layer.MACHINE`），Angelica 走工作线程 `IsbrhDispatch` -> **`cutout_mipped` pass**（`Layer.CUTOUT`）。

### 2. 已复用现有接口的最小实现与离线用例（`67acfe8`）

- **`Ae2ModelCapture.java`**：
  - `classify(registryId, BusSnapshot)` / `inspectBlock(block, tile)`（无 AE2 编译期强依赖的安全反射桥）：精确识别 `BlockInterface` (`NATIVE_OPAQUE_INTERFACE`)、纯 `PartCableSmart`/`PartInterface` 总线 (`NATIVE_CABLE_BUS_PASS0`)、清空总线 (`EMPTY_BUS`)，其余未知部件/伪装板 (`IFacadeContainer`)/动态 TESR (`TileCableBusTESR`) 统一判为 `HOST_FALLBACK`。
  - `splitPass0Surface(TerrainScene.RawSurface, BlockDispositionAt)`：复用现有 `TerrainScene.Layer.MACHINE`（自动触发 `TerrainFaceLayers.separate` 消除共面 Z-fighting）与 `TerrainScene.Layer.HOST_CUTOUT`（未知部件/伪装板/TESR/同面超过 3 层的未知叠层整块原子回退宿主）。
- **`Ae2ModelCaptureTest.java`**（覆盖 `FORGE`、`VANILLA_LIKE`、`COMPACT` 三后端）：
  - 线缆连接拓扑变化（孤立中心 -> 2 向连接 3 层共面频道条分离验证 -> 挂载 `PartInterface` 状态灯分离验证）；
  - 部件移除与整块清空（通过 `TerrainSectionStore` 验证 `PartInterface` 移除精准减面并退役旧网格、清空为 `EMPTY_BUS` 与 Forge `isDisposed` 后干净退役无残留）；
  - 未知 4 层叠层整块回退 `HOST_CUTOUT` + 不支持部件/伪装板/TESR 回退 + `BlockInterface` 堵料染色同区块共存验证。

### 3. 需由 Codex 整合的主渲染管线入口（详见 `AE2_MODEL_CAPTURE.md` §2）

1. **Forge Pass 0（`WorldRendererMixin.java` L100-L108, L153-L156）— `[AE2-GAP-01]` & `[AE2-GAP-04]`**：
   - 在 `if (!remixGtnh$standardDraw(type)) remixGtnh$opaqueSupported = false;` 前查询 `Ae2ModelCapture.inspectBlock(block, renderer.blockAccess.getTileEntity(x, y, z))`；
   - `isNativeCapturable()` 时路由至 `Layer.MACHINE` 且**不**置位 `opaqueSupported = false`；`EMPTY_BUS` 不置位 `opaqueSupported = false`；`BlockCableBus` 返回 `HOST_FALLBACK` 时路由至 `Layer.HOST_CUTOUT` 并置 `opaqueSupported = false`（保留宿主绘制）。
2. **Forge Pass 1（`WorldRendererMixin.java` L85-L89）— `[AE2-GAP-02]`**：
   - 针对 `B:AlphaPass=true` 下 `BlockCableBus.canRenderInPass(1) == true` 的空绘制，当 `disposition.isPass1NoOp()` 且本次 `draw.call` 实际 `end == start`（0 顶点）时，**不**将 `remixGtnh$translucentSupported` 置为 `false`，避免有 AE2 智能线缆的区块连带关闭 RTX 水/玻璃/冰。
3. **Angelica / Celeritas Pass 0（`RenderRegionManagerMixin.java` L60 / `RemixClient.capture`）— `[AE2-GAP-03]`**：
   - 在主线程对 `Layer.CUTOUT` 表面调用 `Ae2ModelCapture.splitPass0Surface(cutout, dispositionAt)`（与 `CeleritasTranslucentCapture.captureClearGlass` 并列），将已核验的 `BlockCableBus` 切入 `Layer.MACHINE` 复用 `TerrainScene.java:390-392` 的 `TerrainFaceLayers.separate`，消除 Angelica 下智能线缆 3 层频道条与面板接口状态灯的共面 Z-fighting；未知/不支持总线切入 `Layer.HOST_CUTOUT` 保留宿主绘制。

---

## Round 2 增量交付摘要（历史归档，已整合至 `fdb0716`）

- **当前开发分支与历史**：`gemini/translucent-materials`（独立 Worktree `G:\work\rtx-remix-gtnh-translucent`，保留原提交历史未 rebase）
- **审查读取基准**：`5a39ff9478aa19140c8d8f12b618fc2170570ded` (`codex/renderer-next`，只读审查，未触碰 Codex 工作区及 `WorldRendererMixin` / `CeleritasTranslucentCapture` / `TerrainScene` / `TerrainAtlas` / `RemixSession` / `TerrainComposite` / `renderer-core` 提交入口，未运行游戏)
- **测试结果**：`gradlew.bat test :renderer-core:test` **121/121 全部通过（root 48 + renderer-core 73）**

### Round 2 新增提交（Round 1 的 `61616be`、`7f954e3`、`831b55f`、`2ebf1b9` 已整合至 `5a39ff9`）

| 顺序 | Commit SHA | 内容 | 冲突风险 |
| --- | --- | --- | --- |
| 5 | `ee1007e` | `Align GT and BartWorks glass profiles with verified bytecode and PNG alpha`（纯材质规则与单测校准：`gt.blockglass1@0` 校准为图集透射、`BW_TieredGlass` / `BW_ExtraGlass` 统一 `IOR=1.47`、新增首批工业玻璃契约与单方块 `host_raster` 单测） | **无**（仅修改 `TranslucentMaterialRegistry.java` 与 `TranslucentMaterialRegistryTest.java`） |
| 6 | `44833e6` | `Add 5a39ff9 clear glass and water/glass occlusion review`（**独立交付 Part A**：`5a39ff9` 清玻璃与水/玻璃遮挡的 5 项可复现风险 + Round 1 闭环核对） | **无**（仅更新 `GEMINI_REVIEW.md`） |
| 7 | `91d68bf` | `Add verified GTNH industrial glass qualification, Pass 0 contract, and Round 2 handoff`（**独立交付 Part B**：首批工业玻璃字节码/PNG 证据、工业 Pass 0 覆盖条件、Pass 1 差异与交接） | 仅 `GEMINI_HANDOFF.md` 需与 `5a39ff9` 合并注释行 |
| 8 | 本次提交（见 `git log -n 1`） | `Verify GT meta 10 overlay UV limits and meta 6 grate fallback`（**Part B 续**：`gt.blockglass1@10` 有/无 `RenderOverlay` 覆盖板 UV 识别可靠性字节码实证、`TranslucentGeometryValidator.inspectOverlaySafety`、4 组跨三后端单测含 `meta 6` 格栅相邻回退验证） | **无**（仅修改 `TranslucentGeometryValidator.java`、`TranslucentGeometryPipelineTest.java` 及文档） |

### Part A：`5a39ff9` 清玻璃与水/玻璃遮挡可复现风险（详见 `GEMINI_REVIEW.md`）

1. **`[5a39ff9-CG-01]`（严重，建议优先修复）**：`TerrainComposite.java:178-181, 285-293` — `GeometryDepthMask.renderPhysicalTranslucency` 不含不透明地形与实体深度；当任意前景不透明墙体或实体/机器挡在后方清玻璃前时，`waterMask.g == 2.0` 触发 `visibleClearGlass == false` 并直接 **`discard;` 截断整个片元着色器**，导致前景实体丢失终帧 RTX 光照、前景墙体在后方清玻璃剪影处丢失终帧实体阴影与反射。修复须将“前景遮挡（跳过清玻璃分支并向下落入 L311+ 常规合成）”与“清玻璃最前但安全校验失败（保留 `discard`）”拆开，并给 L294 `deferredWater` 加 `physical.g < 1.5` 保护。
2. **`[5a39ff9-CG-02]`（高，按协商待实机确认 `remixDepth`）**：`TerrainComposite.java:194-197` — 实体位于清玻璃后方（`background != previewDepth`）或水位于清玻璃后方时，若 `remixDepth` 输出前表面 `depth` 或折射水面深度，会触发清玻璃回退至宿主 cutout。
3. **`[5a39ff9-CG-03]`（中）**：`TerrainComposite.java:286 vs 295` — 统一 `waterMask` 为一次 `texelFetch`，避免 `texture(waterMask, uv)` 采样差异并杜绝落下后误入染色玻璃分支。
4. **`[5a39ff9-CG-04]`（中）**：`TerrainAtlas.java:133-136` — 用户配置 `thinWallGlassPanes=true` 会使 `materialClass() == THIN_TRANSLUCENT`，直接抛 `IllegalArgumentException` 导致整类玻璃永久熔断；另捕获层后续按 `BlockMatch.isEligibleForNativeCapture()` 即可自动尊重单方块 `host_raster` 禁用。
5. **`[5a39ff9-CG-05]`（中）**：`TerrainScene.java:358-361` — `CLEAR_GLASS` / `CLEAR_GLASS_PANE` 尚未接入跨介质分离（清玻璃↔水/冰/染色玻璃共面）；接冰建立区块采集期邻接介质快照后，请对 `DrawGroup.CLEAR_VOLUME`（**不要**对 `DrawGroup.CLEAR_CUTOUT`）一并调用 `TranslucentMediaBoundary.separateMedia`。

### Part B：首批工业玻璃核验结论与工业 Pass 0 覆盖条件（详见 `TRANSLUCENT_MATERIALS.md` §3.1~§3.3）

1. **工业 Pass 0 覆盖条件（`IC2:blockAlloyGlass`）**：
   - 字节码确认 `getRenderBlockPass() == 0`、`getRenderType() == 0`、`isOpaqueCube() == false`；反汇编 `angelica-2.2.43.jar` 确认其在 Celeritas 中落入 `CUTOUT_MIPPED`（与 `Blocks.glass` 同批），可直接复用 `CeleritasTranslucentCapture.captureClearGlass`。
   - **Forge 必改项**：`WorldRendererMixin.remixGtnh$usesStandardAlbedo`（L138）目前限定 `name.startsWith("minecraft:")`，接入 `IC2:blockAlloyGlass` 时须同样去除 Forge 方向阴影/AO（顶点色归一为 `-1`），否则会污染 `useDiffuseLayer=true` 金属框。
   - **材质多路与边界**：`DrawGroup.CLEAR_VOLUME` 按 `BlockMatch.profile().id()` 绑定 `gtnh:ic2_reinforced_glass`（IOR `1.54`，`useDiffuseLayer=true, sampleAtlasTransmittance=false`），复用现有 `TerrainSectionMeshes.ClearGlass` 结构；`CLEAR_VOLUME` 须做跨介质分离（`BlockTexGlass` 仅剔除同方块）。
2. **首批 Pass 1 工业玻璃**：
   - **BartWorks (`BW_TieredGlass@0..10`, `BW_ExtraGlass@0..5`)**：无 ISBRH（`renderType=0`），Forge/Celeritas 直通；因 `BWBlocksGlass` 跨 `0..10` 全部档位剔除共享面，`ee1007e` 已将全部 BartWorks 硼硅玻璃统一为 `IOR=1.47`；`BW_ExtraGlass@1..5` 保持 `useDiffuseLayer=true, sampleAtlasTransmittance=false`；注意 `BW_TieredGlass` 与 `BW_ExtraGlass` 相邻时不剔除面，需跨介质分离。
   - **GregTech (`gregtech:gt.blockglass1@10` 强化玻璃，兼核 `0..9`)**：实测返回自定义 ISBRH `GTRendererCasing.mRenderID`（非 `0`），其 `renderWorldBlock` 无原始 `GL11` 调用；`meta 10` 为纯二值贴图 (`useDiffuseLayer=true`)，`meta 0` 已在 `ee1007e` 校准为图集透射 (`sampleAtlasTransmittance=true`)。
   - **覆盖板 (`RenderOverlay`) UV 识别实证结论（详见 `TRANSLUCENT_MATERIALS.md` §3.4）**：**不能仅凭 UV 100% 可靠识别**——异贴图 Pass-1 覆盖板与 Angelica CTM 可被 UV 拦截，但同贴图/染色/发光叠加覆盖板经 `SBRWorldContext` 两次 `Math.nextDown`/`Math.nextUp`（仅 `double` ULP 偏移）在 `float` 与 Celeritas `COMPACT` 下量化为完全同面的重复四边形且 UV 仍在 `REINFORCED_GLASS` 内，实测会绕过当前纯 UV `CeleritasTranslucentCapture.capture`。建议双保险：**主闸门查询 `RenderOverlay.get(world, x, y, z)` 非空即回退宿主**，**副闸门在分类循环为每块维护 6-bit 轴向面掩码（同主轴面出现第 2 个四边形即置位 `incompleteGlass`）**。
3. **显式保持宿主回退（已补 `meta 6` 格栅相邻单测）**：`gregtech:gt.blockglass1@6`（格栅，`CUTOUT`，Pass 1 与 `meta 10` 同区块相邻时 100% 路由至 `TRANSLUCENT_FALLBACK` 且 `TranslucentMediaBoundary` 不对其内收）、AE2/TecTech/EnderIO/Railcraft/Chisel（CTM/自定义 ISBRH）、所有储罐与 `IronChest:BlockIronChest@5` 水晶箱（TESR）。

---

## Round 1 基准与全量归档记录

## 1. 基准与分支信息

- **基准 Commit**：`3ecc39590e8fed3ccb0d26d5b463d4c918b209a7` (`codex/renderer-next`)
- **独立开发分支**：`gemini/translucent-materials`
- **独立 Worktree 路径**：`G:\work\rtx-remix-gtnh-translucent`
- **主工作区保护**：全程未修改、未重置、未污染 `G:\work\rtx-remix-gtnh`（未触碰 Codex 正在修改的 `ChunkManager.java`、`TerrainSectionMeshes.java` 等核心类）。

---

## 2. 已实现功能清单

1. **`:renderer-core` 物理透明材质核心模型（零冲突新增）**
   - 5 类明确光学分类 (`MaterialClass`: `OPAQUE`、`CUTOUT`、`ALPHA_BLEND`、`PHYSICAL_TRANSLUCENT`、`THIN_TRANSLUCENT`) 与 3 类回退策略 (`TranslucentFallbackPolicy`: `HOST_RASTER`、`ALPHA_BLEND`、`CUTOUT`)。
   - 固定版本 C API `0.16.1` 能力清单 (`TranslucentRuntimeCapabilities`)，如实标示 `roughTransmission = false`，不虚构原生接口。
   - 复用 Codex `TranslucentSurface` 的高级描述对象 (`TranslucentMaterialProfile`)：封装图集透射 vs 漫反射边框覆盖 (`useDiffuseLayer` / NVIDIA `L_GLASS` 模式)、法线/自发光开关、薄壁变体生成、Beer-Lambert 吸收公式、精确菲涅尔反射与全内反射临界角计算、sRGB↔Linear 转换。
   - 泛化跨介质界面分离 (`TranslucentMediaBoundary`)：支持任意物理透明介质（清玻璃、染色玻璃、冰、水、工业玻璃）在跨区块及相邻面处的 `1/4096` 内收分离。
2. **GTNH 透明材质分类规则、原版 6 大族 + GTNH 2.9.0 工业玻璃目录与用户配置**
   - `TranslucentMaterialRegistry`：统一规则映射原版普通玻璃、普通玻璃板、16 色染色玻璃、16 色染色玻璃板、冰、水（含寒冷/沼泽群系与 `WaterMaterial` 参数完全一致），以及经本机 GTNH 2.9.0 Mod JAR 字节码核实的 GregTech / BartWorks / GTNH-Lanthanides / IC2 / AE2 / TecTech / EnderIO / Railcraft / Chisel / AE2FC / OpenBlocks / BuildCraft / TConstruct / IronChests 规则（明确排除 `gregtech:gt.blockglass1@6` 腔室格栅，将 CTM/ISBRH/TESR 储罐与水晶箱安全归入 `HOST_RASTER` 回退）。
   - `TranslucentMaterialConfig`：解析 `config/rtxremixgtnh-translucent.properties`（独立 `key=value` 解析，无需转义 `:`），支持资源包优先 (`respectResourcePack=true`)、可选薄壁玻璃板模式 (`thinWallGlassPanes`)、工业玻璃总开关 (`enableIndustrialGlass`)、sRGB `#RRGGBB` 自动转线性与异常条目安全回退。
   - `TranslucentGeometryValidator`：覆盖 Forge、Celeritas Compact、Celeritas Vanilla-like 的透明几何质量检验工具。
3. **自动化测试与扩展测试大厅模板**
   - 新增 5 个 JUnit 5 测试类（覆盖物理光学公式、ABI 封送、跨介质边界、全部 6 类原版材质 + GTNH 2.9.0 工业玻璃规则、配置文件覆写与容错、全部 16 种玻璃板连接拓扑 × 3 种顶点格式面积守恒）。
   - 新增 `tools/New-TranslucentValidationSuite.py` 与 NBT 自校验通过的 `tools/fixtures/rtx-translucent-validation-suite.schematic`。
4. **上游研究、架构对接设计与交叉审查报告**
   - `TRANSLUCENT_MATERIALS.md`：NVIDIA 上游与 C API `0.16.1` 能力核实、GTNH 2.9.0 工业玻璃字节码清单、配置规范与管线接入设计。
   - `GEMINI_REVIEW.md`：针对 `codex/renderer-next` (`3ecc395`) 的 10 项具体代码审查意见（含文件、行号、触发条件、风险与修复方案）。

---

## 3. 新增 / 修改文件列表

**全部为纯新增文件，零修改已有核心类（与 `codex/renderer-next` 冲突面为 0）：**

- `renderer-core/src/com/nvidia/rtxremix/core/MaterialClass.java`
- `renderer-core/src/com/nvidia/rtxremix/core/TranslucentFallbackPolicy.java`
- `renderer-core/src/com/nvidia/rtxremix/core/TranslucentRuntimeCapabilities.java`
- `renderer-core/src/com/nvidia/rtxremix/core/TranslucentMaterialProfile.java`
- `renderer-core/src/com/nvidia/rtxremix/core/TranslucentMediaBoundary.java`
- `renderer-core/test/com/nvidia/rtxremix/core/TranslucentMaterialProfileTest.java`
- `renderer-core/test/com/nvidia/rtxremix/core/TranslucentMediaBoundaryTest.java`
- `renderer-core/test/com/nvidia/rtxremix/core/TranslucentRuntimeCapabilitiesTest.java`
- `src/main/java/com/nvidia/rtxremix/gtnh/terrain/TranslucentMaterialRegistry.java`
- `src/main/java/com/nvidia/rtxremix/gtnh/terrain/TranslucentMaterialConfig.java`
- `src/main/java/com/nvidia/rtxremix/gtnh/terrain/TranslucentGeometryValidator.java`
- `src/test/java/com/nvidia/rtxremix/gtnh/terrain/TranslucentMaterialRegistryTest.java`
- `src/test/java/com/nvidia/rtxremix/gtnh/terrain/TranslucentGeometryPipelineTest.java`
- `tools/New-TranslucentValidationSuite.py`
- `tools/fixtures/rtx-translucent-validation-suite.schematic`
- `TRANSLUCENT_MATERIALS.md`
- `GEMINI_REVIEW.md`
- `GEMINI_PROGRESS.md`
- `GEMINI_HANDOFF.md`

---

## 4. 测试结果

在独立 Worktree (`G:\work\rtx-remix-gtnh-translucent`) 使用本地 JDK 25 + GTNH 2.9.0 编译依赖执行完整测试：

```powershell
.\gradlew.bat test :renderer-core:test `
  -PgtnhGameDir="C:\Users\1\AppData\Roaming\PrismLauncher\instances\290\.minecraft" `
  -PprismLibraries="C:\Users\1\AppData\Roaming\PrismLauncher\libraries" --no-daemon
```

- **`:renderer-core:test`**：**73 项全部通过**（含新增 10 项物理透明核心单测）
- **`:test`（GTNH 模组）**：**43 项全部通过**（含新增 6 项注册表/配置/三后端几何单测）
- **总计**：**116 项 JVM 自动化测试 100% 通过，0 失败，0 跳过**
- **Schematica 模板校验**：`py tools/New-TranslucentValidationSuite.py --force tools/fixtures/rtx-translucent-validation-suite.schematic` 生成并内置反序列化验证通过 (`64x10x42`, 1109 bytes gzip)。

---

## 5. 可独立 Cherry-Pick 的 Git Commits 与推荐合并顺序

按以下顺序可直接 `git cherry-pick` 到 `codex/renderer-next`，**预计 0 冲突**：

| 顺序 | Commit SHA | 内容 | 冲突风险 |
| --- | --- | --- | --- |
| 1 | `61616be` | `Add renderer-core physical translucent material profiles and media boundaries` | **无**（纯新增 `:renderer-core` 类与测试） |
| 2 | `7f954e3` | `Add GTNH translucent material registry, user config, and geometry tests` | **无**（纯新增 `gtnh.terrain` 类与测试） |
| 3 | `831b55f` | `Add expanded GTNH 2.9.0 translucent optical validation schematic generator` | **无**（纯新增脚本与 fixture，未改 `New-TransparencyTestRoom.py`） |
| 4 | 文档提交（见 `git log -n 1`） | `Add translucent material technical docs, code review, progress, and handoff` | **无**（纯新增 `TRANSLUCENT_MATERIALS.md` / `GEMINI_*.md`） |

---

## 6. 与 Codex 代码的潜在冲突点及建议对接接口

### 6.1 潜在冲突位置（已主动规避）
当前 Codex 工作区正在修改 `ChunkManager.java` 与 `TerrainSectionMeshes.java`。本分支未触碰这两个文件，也未触碰 `TerrainScene.java`、`TerrainAtlas.java`、`TerrainComposite.java`、`RemixSession.java`、`WorldRendererMixin.java`、`CeleritasTranslucentCapture.java`。

### 6.2 推荐由 Codex 在主渲染管线侧接入的最小接口

1. **修复 `GEMINI_REVIEW.md` 中高优先级问题 `[R-01]` ~ `[R-05]`**（建议优先于扩展新玻璃块）：
   - `[R-01]` `RemixSession.java:616` 补充 `|| glassAllowed(game)`。
   - `[R-02]` `TerrainScene.java:127` 解耦 `waterUploadFailed` 与 `glassUploadFailed`。
   - `[R-03]` `TerrainComposite.java:268-276` 为玻璃补齐 `applyAerialPerspective(...)` 并放宽折射深度验证，避免斜角真实折射像素被误 `discard`。
   - `[R-04]` 将 `StainedGlassFaces.separateMedia` 切换至 `TranslucentMediaBoundary.separateMedia`，覆盖清玻璃/染色玻璃/冰/水/工业玻璃跨介质边界。
   - `[R-05]` `CeleritasTranslucentCapture.java:47-50` 核对 `side = 0..5` 去重贴图。
2. **用 `TranslucentMaterialRegistry` + `TranslucentMaterialConfig` 驱动 `TerrainAtlas`、`WorldRendererMixin`、`CeleritasTranslucentCapture`**：
   - 会话启动时加载 `TranslucentMaterialConfig.load(game.mcDataDir.toPath())`。
   - `TerrainAtlas` 按 `profile.id()` 懒创建并缓存 `Material`（调用 `profile.toMaterialInfo(nextHash.getAsLong(), texture, pbr.normal(), pbr.emission(), 100f)`），自动支持普通清玻璃的 `useDiffuseLayer=true, transmittanceTexture=0`（NVIDIA `L_GLASS` 方案）以及冰、GTNH 工业玻璃的自发光与法线。
   - Pass 0 (`WorldRendererMixin` / `RenderRegionManagerMixin`) 将 `match.isEligibleForNativeCapture() && match.expectedRenderPass() == 0` 的方块（`minecraft:glass`、`minecraft:glass_pane`、`IC2:blockAlloyGlass`）分流到物理透明层而非不透明/镂空层。
   - Pass 1 (`WorldRendererMixin` / `CeleritasTranslucentCapture`) 将 `match.isEligibleForNativeCapture() && match.expectedRenderPass() == 1` 的方块（染色玻璃/板、冰、`gregtech:gt.blockglass1` 非 meta 6、`gt.blocktintedglass`、`bartworks:BW_TieredGlass` / `BW_ExtraGlass`、`gtnhlanth:casing.shielded_accelerator_glass`）统一接入物理透明网格；其余 `CUSTOM_CTM_HOST_FALLBACK` / `TANK_OR_TESR_HOST_FALLBACK` 保持原版宿主绘制。
   - `WaterMaterial` 可直接从 `registry.waterProfile(layer).surface()` 读取统一光学参数，实现水与玻璃的单一配置来源。

---

## 7. 尚未解决与待 RTX 5070 实机验收项

1. **RTX 5070 实机视觉验证**（按协作约束，未占用 Codex 的游戏测试实例）：
   - 使用 `tools/fixtures/rtx-translucent-validation-suite.schematic` 在 Forge、Angelica Celeritas Compact 与 Vanilla-like 三种后端实测：清玻璃边框漫反射叠加 (`useDiffuseLayer=true`)、16 色染色玻璃与玻璃板、冰 (IOR 1.31)、多层同/异色吸收、日光穿过染色玻璃在白石英地面上的彩色阴影、萤石穿透染色玻璃、水与玻璃介质边界、GTNH 工业玻璃及 `gt.blockglass1@6` 格栅对照、资源重载 (`F3+T`)。
2. **Rough Transmission（粗糙透射）**：固定 C API `0.16.1` 不支持；如需磨砂玻璃/毛玻璃效果，须按 `TRANSLUCENT_MATERIALS.md` §1.3 同步升级 `d3d9.dll` + `remixbridge.dll` + `rtxremix-java`。
3. **ISBRH / CTM 工业玻璃捕获**：AE2 石英玻璃、TecTech 量子玻璃、EnderIO 熔融石英、Railcraft 强化玻璃、Chisel CTM 玻璃使用自定义 `renderId` 或 CTM 渲染器，当前已安全标记为 `CUSTOM_CTM_HOST_FALLBACK` 并预置光学 profile，待后续主管线支持自定义 ISBRH 顶点捕获后直接开启。

## 8. 后续并行开发约定

| 工作区与维护方 | 负责实现 | 交付接口 |
| --- | --- | --- |
| Gemini `gemini/translucent-materials` | NVIDIA 源码和版本配对研究、光学参数、16 色与工业玻璃规则、配置解析、独立验证场景与代码审查 | `TranslucentSurface`、`TranslucentMaterialProfile`、`TranslucentMaterialRegistry`、`TranslucentMaterialConfig`，通过独立提交和本文件交接 |
| Codex `codex/renderer-next` | Forge/Celeritas 几何来源和覆盖判定、Renderer Core 网格生命周期、同帧主场景调度、原版兼容回退、最终发布与回归 | `TerrainScene.RawSurface`、`ChunkManager`、`RendererFrameCoordinator`、`RemixSession`、`TerrainComposite` |

材质规则提供几何类别、原版渲染层、体积或薄壁语义以及原生材质描述。主渲染器根据实际捕获到的顶点、UV、区块版本和覆盖情况决定能否提交。`toMaterialInfo(...)` 绑定当前场景拥有的原生图集、法线和自发光纹理，实际句柄、缓存与释放由主分支负责。新增规则先交付方块注册名、元数据、确认过的渲染入口、所需贴图和回退条件，再由主分支接到实际绘制入口。

已按原作者提交整合 `61616be`、`7f954e3`、`831b55f` 和 `2ebf1b9`。主分支当前接入无色和染色玻璃的四个固定原版 `profile.*`，几何保持有厚度的原版体积。按方块、元数据和纹理重映射、薄壁选项以及工业目录仍需接到对应的几何入口后验证。Gemini 的独立工作区和分支继续由 Gemini 维护。后续提交从该分支审查并挑入主分支，主分支统一记录构建和 RTX 5070 验收。

## 2026-12-13 · Codex 复核 DH Round 1 和微方块光源

- 基于 367ceec，包含 59c0722 和玻璃映射。BlockLights.sectionLighting 的实际调用方在有普通光源时传入 ArrayList，只有微方块时由该方法补建可变列表。TerrainFaceLayers.splitDecorativeFaces 可以追加发光面，空区块仍复用 EMPTY。对应的 microblockOnlySectionProvidesMutableLampsListForFaceEmitters 回归通过。未在原崩溃存档复现 SDL 异常，无法据此证明原生崩溃原因。
- 修复固定视角水面创建失败后长期不恢复的问题。首次重试等待 30 帧，后续退避，不挤占新地形预算。80 帧往返夹具在预热后重置世界，测量段内分配 3 次水面位置暂存区，含预热共 6 次。原有测试复用适配器而游戏每帧创建，现统一在 DistantScene 构造时绑定。
- 294 项 JVM 测试、reobfJar 及 RTX 5070 OpenGL 离屏探针通过。游戏对照方法和结果见 BENCHMARKS.md。未合入其他分支，未向 Test 安装。

## 2026-12-13 · Pass 0 多对象交叉复核

Codex 在 codex/dh-recovery 上完成多对象与低分辨率提前接管，尚未合入其他分支。复核重点是同材质多所有者的批次边界、活动机器区段更新、降分辨率下后绘制物体的深度边缘。已测实际打粉配方、移动猪、牛、双普通单箱、陷阱箱、末影箱和告示牌回退。仍需大型基地、额外 TESR 和移动细轮廓长期对照。见 UPSTREAM_MAPPING.md 和 BENCHMARKS.md 的 2026-12-13 多对象记录。

## 2026-12-18 · DLSS 地形轮廓稳定性

待 Gemini 交叉审查。请核对 UPSTREAM_MAPPING.md 同日条目的上游覆盖语义，检查 displayEdge 对靠近天空的 RTX 独立几何及部分接管区块的影响，并评估四次 gather 的耗时。当前仅验证固定镜头与离屏轮廓切换。

## 2026-12-20 · 请独立复核显示覆盖

基线 da7ebb2，保留 a00da12a。请复核暗色冷光源靠近天空间隙时的误判、DH 缓冲遗漏和半径边界回退、旧版窗口销毁顺序，以及 GTNH 2.9.3 的实际 DH 着色器匹配。验证记录见 BENCHMARKS.md。未合主线。按用户后续要求，Test 只更新了 b51f609 的模组 JAR，原有 Runtime 和配置保留。

## 2026-12-20 · Gemini 独立复核与夜间樱花树冠黑影修复 (`gemini/fix-night-canopy-shadows`)

基于 `dcd2344`（保留 `a00da12a` 配对）。复核验证了用户在 Test 实测到的 DLSS 夜间樱花树冠黑影回归：`b51f609` 的 `layeredCutout` 以 `max(r,g)-b` 与 `v.b >= max(v.r,v.g)` 选择混色和 `dome`，在 `skyMissTiles` 32×32 主射线邻域内将受光粉樱花/紫粉叶片（`B >= R > G`）及近中性灰表面本身当作 `dome`，并混向 16 像素内的暗枝/背阴像素造成整块瓦片变黑；同时核查出 `coveredLodStart` 缺少 `discardTerrainPreview` 与 `keepLods && useLod` 门控复位。现已用 `skyDomeWeight`（要求 `B > G > R` 且 `G` 处于 `R..B` 中段及最小蓝色占比）同时约束目标与 `dome` 采样，并把 `coveredStart` 改为与 `distantStart` 对称的 Java 字段。299 项 JVM 单测、新增离屏樱花/冷灰断言、224 项 `NightCutoutProbe` 及隔离实机双场景 A/B 全部通过，请 Codex 交叉复核极浅夜云边缘与真实受光青蓝材质（如银树叶/海晶石）紧贴夜空时的边界。

## Codex 交叉审查待办（codex/early-scene-coverage）

请对照 UPSTREAM_MAPPING.md 的 Pass 0 扩展条目，重点审查不同部件数量复用、双箱另一半替换、Angelica 批次归属和 GT MTEHatch 派生类是否存在绕过 IMTERenderer 的额外绘制。新增范围默认关闭。本轮未编译或测试，尚无审查结论。

## Codex 的覆盖与回退复核（2026-12-21）

本轮分支 `codex/coverage-overdraw` 以 `342ec817d7e78865818e424d771c3e3babfb9fcf` 为基线。代码路径和上游定位见 UPSTREAM_MAPPING.md 末尾，数字和限制见 BENCHMARKS.md。普通 Pass 0 仍默认开启，扩展模型和舱室仍需显式开启。

建议交叉审查以下边界，合入前保留独立复核。

1. 核对 Angelica 2.2.43 和 2.2.46 的块实体迭代器是否同时枚举可见区段与全局条目。确认区段整体接受时不会误用单个包围盒裁掉模型。Viewport 的整数重载解释为中心和半长，角点需要六个 double。
2. 核对 `BlockEntityCandidates` 对出界、未知、区段预建、普通 GT 机器和箱子的分流。复测多方块机器、动态 TESR、自定义渲染距离及跨区段双箱更换半箱。验证同帧加载列表与渲染器列表不一致时不会越过真实 TESR。
3. 核对 `ChunkManager.opaqueStatus` 不会把带光学资产的区段交给 Pass 0，提交后仍检验所有者、版本、网格和附件。特别检查延迟透明、DH 淡入及未建立条件查询的回退。实际 GPU 写入只在测试包采样，正式包没有新增同步读取。
4. 保持相同时间、镜头和视距，先记录宿主颜色、深度与条件批次，再比较关闭插帧的帧时间。保留改动前后的原始序列，勿将候选次数直接解释成 GPU 成功数。

### Codex 2026-12-22 · codex/frame-pacing

基于 `gemini/base-fps-optimization`，独立重编译与 Test SHA-256 一致。请复核 `setSectionColorCoverage` 在重定位、待上传位变化、DH 与透明物同屏时的行为。保留所有权判定和每帧 fallback，尚未合入主线。

请交叉检查 RTX 5070 自动模式的 G-buffer 请求和不同驱动上的慢帧情况。


## 2026-12-26 · 灯光复核

Antigravity 对 edcc597 配置与 P0-1 分别做独立审查。已核实 2555bbc3 初始化请求 RGS 后实际仍为 CS。灯光依同帧发布结果和同值选择保留迟滞，封闭场景实测未达到默认切换条件。暂不扩大实心模组墙和独立指示灯的排除范围。

### P0-2 交接

Antigravity 已独立核对配对选项与实验分组。实机确认延迟写入后可回读 RGS，夜间与 DH 未稳定受益，改为显式开启。请在合入前复核 PrimaryRayQuery 对用户设置、预设时序和读取失败的处理。不要用首次请求日志替代运行中的解析值。

### P0-3 交接

保留 DirectFrameProof、GeometryDepthMask 和 GPU 条件回退。请在合入前复核 ReadOnlyHostDepth 对附件、深度采样器、天气及生命周期的限制，及混合着色器对实体颜色变化的保护。未新增逐帧 GPU 回读。主机房早期阻塞项为 OPTICS，不透明颜色保留原因为 TILE_BACKGROUND。缩小范围前必须确认同帧透明材质及未知 TESR 的背景需求。

### P0-3 缓存箱子与混合帧

待独立复核。请检查 Angelica 缓存模型和 GT 通用分派器的边界，尤其是第三方替换材质、双箱与末影箱。核对 visibleClearGlass 对提交形状和两处宿主检查点的要求，以及后续未知 TESR 能否否决整份列表。保留未覆盖对象及原有 Pass 0 条件回退。

## 2026-12-27 · Codex 交叉审查 35c7556

交接中的 100% 等数字应视为候选比例。RemixSession 在 GPU 校验前计数，drawPass0Fallback 返回 true 只代表条件绘制已发出。请复核诊断抽样的跨帧与重置隔离。后续同进程 ABBA 分开统计候选、GPU 校验通过和实际呈现，补上 GPU 时间戳、CPU 扫描耗时、故障恢复、真实基地和资源包验证。未合并主线。

### 同进程复核

opt1 证实提前路径在相近频率下有节省，后期光学路径的候选数会高估校验通过数。opt2 定位到清玻璃叠水和模型之后的局部深度变化。请复核独立遮挡查询的生命周期与统计重置，后续局部化仅作用于晚期合成。

### 区域直出审查

独立分支 `codex/p0-optics-review` 延续 35c7556。请复核 DirectFrameProof 的全局无效位、奇数组填充、重用后的写入顺序，以及 TerrainComposite 对手部、深度、混合回退的限制。RenderOwnershipProbe 可在默认和 `-Drtxremix.gtnh.regionalDirect=false` 下运行，覆盖移动的未知片段、跨行、扩缩容与无效光追输入。opt3dh 固定场景平均值改善但 P99 仍不稳定。未合并。

### 恢复边界

opt4 模拟早期提交后无法消费互操作图像，已验证全彩回退、自动恢复和 refreshResources 后重新接管。真实提交抛错仅有 JVM 模拟，该场景会关闭失败会话，不应在同一会话盲目重试。

### 标准告示牌复核

在 `codex/p0-optics-review` 复核 DIRECT_UNCHANGED_HOST。不要将该模式套用到未识别的 TESR。已在 RenderOwnershipProbe 覆盖深度重合的模型与宿主叠层，opt7 复用了同一帧的光追与光栅输入。重点检查高对比边界、动态文字、手持物和不同资源包。生产包无截帧器，QA 图像与脚本留在独立实验目录。

## 2026-12-27 · 本轮暂停点与待办

- 代码停在 `7b765d3a019f76ab5951d0326700efed19e82835`，GitHub 已核实。该提交包含 `2ff4391` 与 Antigravity 的 `35c7556`。独立分支 `codex/p0-optics-review`，没有合并主线或更新正式、Test 实例。
- 7 轮隔离游戏 opt1 至 opt7 均退出 0，共 82 张截图及 82 个计时段。opt5 至 opt7 的 32 张游戏截图逐像素匹配同帧最终 RGB。405 项 JVM 测试、默认与关闭 regionalDirect 的离屏探针及 224 组夜间回归通过。构建摘要见 PROGRESS，量测细节见 BENCHMARKS。
- P0-1 的可达性筛选在封闭场景减少候选，但灯光切换和亮度仍需校准。继续在 128 灯预算下对照开门、拆墙、玻璃隔断、彩灯和工作线圈，保留旧默认策略。
- P0-2 保持 Runtime 自动选择。夜间和 DH 尾帧没有稳定改善，若继续调整需读回预设生效后的值，不能由请求日志推断实际执行模式。
- P0-3 下一步优先复核开 HUD 时的 P99 和高对比边界。用获准的真实基地副本在 DH 关闭与 64 区块下复跑同路线，检查动态文字、手持物、工业玻璃、复杂 TESR 和资源包切换。排查 opt6 隐藏 HUD 后的 35、7 个后续改色像素。两类提交失败的恢复范围见 COMPATIBILITY。原生异常仅做了状态机模拟。
- 暂不勾选 GOAL 的 P0 验收。合入前仍需独立交叉审查，确认与最新上游版本的适配边界。

### 第一人称深度复核

检查 TerrainComposite.draw 的两类深度源。手物绘制后绝不能把清除过的深度用作世界深度。离屏已验证开关、相同 RGB 的遮挡和采样器恢复。实机待对照手持工具、雨雪、替换手部渲染的模组与 HUD。

### P0-1 增量失效复核

请关注实际走过的空气与挡路实心体素的区别、发光坐标所在区段装卸、断开区域内的灯位变化。400 步 CPU 差分测试通过。亮度与预算边界的选灯变化仍需独立核对。

### 近灯选择复核

对比可达性开关与原选择策略。已验证同一区域 129 选 128 的小幅晃动，待实机验证不同颜色竞争、移动过本地配额边界与工作线圈切换。

### 仓库尾部检查

复核模型上限与列表检查上限的区别。超限时不能提前提交任何前缀。后期以严格宿主保护处理大列表。待验证大量双箱、打开的箱盖及混合模组 TESR。

### 2026-12-27 · Pass 1 列表与回退交叉复核

请复核 TerrainSection.TranslucentDraw.visit 的提前终止契约和 CeleritasTerrainDrawMixin 的实际注入，尤其是在排序上传或加载新地图后同坐标 owner 替换。另查多次宿主绘制时 DeferredTranslucentPass 对直出的否决，以及首次仅写深度后新增绘制对局部像素的影响。已测列表借用、异常恢复、等值实例、额外绘制和 RGB / 深度变化，未测实际包内的额外 pass。

### 2026-12-27 · 本轮交接与待办

本轮在 codex/p0-optics-review 上接续 ab40839。5f91ba9 复用手部实时深度，459112f 修正可达性失效，f888622 修正光源坐标和近灯排序，7d18ec3 区分大量箱子的背景与预提交预算，c3964a2 复用半透明列表并修正多次绘制，最后增加 mixedOpticsRegions 实验。独立分支保留，不合入主线。

1. 交叉复核 MASKED_HOST_OPTICS 仍阻止提前直出和省略宿主颜色。检查第一个宿主材质之后的过期区块、同帧新上传、资源重载、区域边界和标牌。mixedOpticsRegions 默认关闭，开关与计数定义见 COMPATIBILITY 和 BENCHMARKS。
2. 后续开发优先用存量离屏样例与 CPU 测试验证，补多模组回调顺序和动态遮罩边缘。实机验收集中在一次受控窗口，留下开启 HUD 的 606 台机器、仓库、真实基地、工业玻璃与水边、DH 关闭和 64 区块对照。对照 P99、区域接管率、颜色差异，保留旧版对照和回退。
3. P0-1 可达光与近灯稳定仍需真实机房开关、彩灯、线圈及负坐标移动核验。P0-2 不改 Runtime 自动选择和用户配置，需实测各模式的生效值与同画质尾帧。本轮没有启动 Minecraft 或改动用户实例。

### 2026-12-27 · P0-1 局部连通复核

核对相机洪泛接触未知边界后从区段六面反向查找的必要条件与队列复用。关注同值区段替换、封闭机房外的合并灯面以及 pending 期间回退。localFloods 与 localPending 仅在开放边界模式显示。实机留验多层基地内外换位时的亮度切换和切换次数。

### 2026-12-27 · P0-2 设置复核

复核 ResolvedUpscaler 的图像计数与失败重试，特别是自定义和自动预设之间切换、DLAA 与原生同尺寸、连续缩放。RuntimeSampling 只对状态命令读 29 项，原日志回放一致。下次实机检查输出与主深度尺寸、queued、compositorUpscaler 和 upscalerType，分别记录过渡帧和稳定值。切勿用配置文件声明替代缺失的 Runtime 证据。

### 2026-12-27 · P0-3 区段遮罩复核

请核对 SectionDepthBuffers.Page.write 和模型缓存是否全部遵守对象身份不变期间顶点不变的前提，并检查切世界、刷新资源、机器退场和箱盖动画。对照 RenderOwnershipProbe.verifySectionMaskReuse，后续 Forge 实机只切 reuseSectionDepthMasks。未合并，未改实例。

### 2026-12-27 · P0-3 普通地形区域实验

优先复核 DirectFrameProof 中区域校验的中间快照绑定及完整性，关注临时对象、手部、原生与 DLSS 切换、无效深度。RenderOwnershipProbe 不带参数跑功能检查，`--time-opaque` 只计时。实验默认关闭。下一次实机宜对照树林与移动路线，分开记录同一帧确实没有模型和透明层的候选及区域通过率。

### 2026-12-27 · 本轮暂停点

独立分支 codex/p0-optics-review，本轮从 2ff6231 继续。复核 836fc9e 的机房连通证明、62dcdeb 的预设延迟读值、95962be 的区段遮罩、6cc4842 的普通地形实验和本次样本归属。未改 Antigravity 分支。待交叉审查，暂不合并。

1. P0-1 同 128 灯预算对照 reachableLights 开关，检查拆墙、门、彩灯和工作线圈。默认关。
2. P0-2 对照 1440p 下预设切换后真实的分辨率、解析值及 RTXDI 复用证据。状态仍返回 n/a 的项不能由文件声明推断。未改 Runtime 采样默认值。
3. P0-3 先看树林移动和纯地形下的 terrainChecks 与三类样本。对照 opaqueTerrainRegions 开关，按相同 HUD 和稳定驻留条件核对 P95/P99。再测 Forge 叶片和机器，以及 606 台机器、箱子、玻璃、水、告示牌、DH 和回退后的重接管。大型基地 50–60 FPS 尚未验收。

### 2026-12-27 · 复核 9ffcc02 与局部深度

已核对 9ffcc02 的两个父提交及四个冲突文件。合并分支在本地，未推送其私有变更。复跑原版 529 项 JVM、RenderOwnershipProbe、224 项夜间检查。既有 merged_codex_v1 四个场景记录完整，2.9.3 安装包与合并目录正式包哈希相同。合并后的手部仍使用完整深度或借用的实时深度，透明层保留原来的逐像素判定。要继续检查原生文字捕获失败时的文字保护，wantsNativeSignText 表示能力，不能证明特定告示牌文字已经提交。

确认一个灯光问题。256 个零亮度火把仍占预算，剩余 128 盏有亮度的灯只保留 8 盏。亮度四倍的 96 格火把也没有按 64 格参考距离进入。隔离补丁提前排除零亮度并按最终倍率筛选，保留固定参考功率，含自定义规则的三项回归。未改 Gemini 工作树。复核新的 GeometryDepthMask 时请重点看拆分排序后盖子和锁扣、投影边界、动态顶点是否更换对象以及重载回退。

### 2026-12-27 · 集成复核结论

9ffcc02 原包和隔离版各通过原生手部 32 组离屏检查。在 9ffcc02 应用本轮渲染改动时保留原生手部、告示牌与光源规则分支，灯光倍率补丁只适用于已有 BlockLightIntensityControls 的合并树。请独立检查 GeometryDepthMask 的待解析框只依赖坐标这一点，尤其是排序、同址区段重建和相机靠近时的保守回退。记录局部更新、跳过部件和回退框命中率。实机继续对照 606 台机器、箱盖、透明层与未知 TESR，不能用图元数推算游戏 FPS。

### 2026-12-28 · 水面行间漏色

保留合并版原生手部与法线初始化。请对照 `TerrainComposite.matchesWaterPlane`、`visibleWater` 和 1.21.1 GlInterop 的最近邻降采样深度，检查同一行全分辨率颜色、上下遮罩缺口与前景安全。旧包与新包的离屏结果见 BENCHMARKS。正式实例未动，建议后续只做一次河道固定视角和缓慢转头对照，记录实际深度尺寸。

### 2026-12-28 · 同帧颜色快照

请检查合并树的 isHandPixel 也使用 rasterAt，分别覆盖颜色变化、仅深度手部、未写入 RTX 和天气。统计 finalColorCopies、tiledColorFrames 与 writtenColorTiles / sampledColorTiles，前两项为提交数，后两项为异步样本。部分覆盖下耗时有回退，先不开默认。

### 2026-12-28 · 视锥外变更

检查 SectionMask 在旧列表和当前列表分别跳过视锥外元素时的可见顺序。保留与 drawSections、drawSectionBounds 完全相同的包围盒与外扩。重建的可见网格即使 GL 名称相同也要求重画。下一轮应在机器房背景区段刷新、河岸转头和透明层交界检查真实命中率与回退。

## 2026-12-28 · P0-1 跨区段密室灯光

请核查共享面两侧孔洞错开和邻区换代。重点检查已证明密室的无灯半间卸载是否立即恢复选灯，以及未完成双段计算时是否保留灯源。5070 复测时同时记录 pairFloods、pairPending、sealed、added/removed 和门口往返亮度。

## 2026-12-28 · P0-2 延迟超分切换与稀疏采样条件

请复核调用方缓冲的大小与终止符、连续缩放节流、固定率与自适应率分支，以及公开源码推算和配对 DLL 实测的证据边界。后续 5070 需观察同尺寸 DLAA 切换及稀疏采样实际执行。

## 2026-12-28 · P0-3 宿主透明层周围的不透明区域直出

请核对主地形与透明列表的二次版本检查、纯宿主模式和物理遮罩失败的区分、手部颜色及深度保护。保留带字告示牌与所有未知对象的宿主绘制。5070 复验需交替有无水面、宿主透明模型、告示牌和手持物，比较 hostOnly 与 mixed 延迟样本。

## 2026-12-28 · P0-3 同一绘制目标变更尺寸后重新绑定（待复测）

复核目标切换是否保持只读深度、宿主绑定和 GL 状态，核对同名 FBO 改变尺寸后的整幅像素。上一次 453 项 JVM 与两轮 50 项离屏通过属于修正前记录，不能代替此提交回归。

## 2026-12-28 晚 · 复核下午分支

已在 RTX 5070 上完成 `b4adb2b` 的离屏复测及独立 2.9.3 集成检查，见 BENCHMARKS 同日记录。请在原先失败的 AMD 环境优先复跑 mixedOpticsRegions=true、borrowHostDepth=false，核对 33×33 的 1088 个 RTX 像素和新增单轴切换。保留正式实例和其他工作树。

## 2026-12-28 晚 · P0-1 面灯距离与跨区段检查

请检查自定义灯仍按其原有功率和位置处理，并复核双区段出口缓存对邻区卸载的失效。2.9.3 本地合并副本已通过全量 JVM。

## 2026-12-28 晚 · P0-2 持续变更主深度尺寸时的模式同步

复核项为分辨率持续变化时的延迟切换、同帧读取去重和无效缓冲保护。统计按成功取得的图像计数，未开启逐帧 JNI。

## 2026-12-28 晚 · P0-3 按需重放宿主透明遮罩

重点复核 RemixSession.canCheckMixedOptics 的纯宿主准入、TerrainComposite.draw 的请求时序与原生手部路径。复测有无区域检查时的等待重叠和回退，不改变混合实验默认值。

## 2026-12-28 晚 · P0-3 机器区段上方的动态模型深度

请复核部分重画的相机偏移、边界保守性和相交物顺序。原生手部版本已通过两组集成回归，新改动未替换 28e 试玩包。真实机房中仅统计同时存在可见区段和动态模型的遮罩帧。

待交叉审查叶缝水面。请对照 NVIDIA TextureOverlay #111 与 UPSTREAM_MAPPING.md，核查 ownsEnclosedCutout 对部分区段、未写入颜色、前景和宿主独占透明层的保护。游戏验证待做。

## 2026-12-29 · 主线合并与灯光、手部回归

Codex 已复核 Antigravity 的 `9ffcc02` 与 `713af04` 的合并结果。两处手部冲突统一使用 `isHandPixel`，当前颜色通过 `rasterAt` 获取。熔炉、高炉、副手和自定义灯逻辑保留，关闭的类别不再占用名额。旧代码的失败对照和通过条件见 [BENCHMARKS.md](BENCHMARKS.md)。

后续从 `codex/gtnh-rtx-remix` 新建独立工作分支。游戏内待复核满灯场景切换类别、主副手交替、粒子透过玻璃与水面时的遮挡。本次未部署。

待交叉审查 · 核对 Et Futurum ModelHead 双层 UV、材质 alpha 测试和无纹理深度重放。重点检查资源包非空外层、图集及复用 GL 纹理 ID 的行为。

## 2026-12-29 · P0-3 独立贴图重用与实体深度失效

复核 `45ea0e2` 的独立贴图覆盖后，补测同编号贴图变空再恢复。请重点检查已绑定的命名资源与数字 ID 共用材质时，是否在下一次实例更新结束后才回收旧资源。

## 2026-12-29 · P0-3 复用本帧纯水深度

请复核新路径是否应继续仅限无玻璃、无 DH 的纯水，特别检查水边、流动水、深度量化与实体后方水面。现有离屏与诊断通过，真实基地及 AMD 未验收，保留默认关闭。

## 2026-12-30 · P0-1 相机从无效位置返回后的灯光恢复

请复核实心起点、未知区段和返回原空间的顺序。复现只需移动镜头，无需重建区块。保留跨区段、开门、拆墙、玻璃和动态光源的对照。

## 2026-12-30 · P0-2 补齐稀疏模式的关闭条件

复核对象是公开的 `SparseRenderingMode` 和配对 DLL 的解析值。GPU 常驻场景分配、SHaRC 激活有日志支持，不能从配置文本推导稀疏采样的实际像素数。

## 2026-12-30 · P0-3 第一人称手部的分区检查

请核对手部所有权失败和近裁剪面穿越。不要恢复早期直接取色的试验。重点检查持物、动态地图、不同 DLSS 尺寸和 AMD 驱动，保持默认关闭。

请复核 aaa8113 后的启动期保护，特别是首次查询未完成、切世界、无地形视角以及恢复后实体和透明层的颜色归属。5070 计时受后台游戏干扰，先重测再判断手部分区开销。

P0-1 · 请核对区段功率上界、合并灯边缘、静音和滞回。实机需比较相同灯光预算的开销与画面。

请审查隐藏手部和玩家投影的时序。5070 在同样投影设置下切 F1 前后核对 HAND、PLAYER_SHADOW、CANDIDATE、pass0WrittenSamples 和 pass0FallbackSamples。另测模组自定义手部、屏幕覆盖和半透明对象，不能仅凭候选计数判定直出。

## 2026-12-30 · P0-1 混合灯组与独立距离预算

从 `6394317` 继续。请复核 `SectionReach.outside` 混合预算与 `hasRangedAccents` 的回程重筛。另在未改动的 `6394317` 上遇到 5070 离屏 `verifyTerrainColorOwnership` 断言失败，单独调查。

## 2026-12-30 · P0-3 将预热确认绑定到当前输出

`6394317` 的 5070 测试失败已隔离到异步查询时序，`RenderOwnershipProbe` 只在夹具中同步。请关注同尺寸附件替换和 `GlInterop.recreateImagesIf` 路径，以及多次 `prepareTarget` 不消耗重试间隔。AMD 驱动待复测。

## 2026-12-30 · P0-3 纯玻璃深度与 F1 机房验证

请复核玻璃前表面与水的分类和拒绝条件，尤其是透明边框、连片玻璃和多层水。机房 QA 只覆盖投影开启时 HAND / PLAYER_SHADOW 的安全拦截，未验证关闭玩家投影后的提前输出。后续按同一采样边界核对颜色复制。

## 2026-12-31 · Antigravity 视觉更新与 P0 整合审查

- Codex 从 `gemini/visual-and-gtnh-parity` 的 `551a3b53004e1844cc654de074b35ec0e856c28d` 建立 `codex/review-visual-gtnh-parity`。两个父提交为 `ab59e6c2c9673552bf3c7659e57b3344c3286c3d` 和 `1f62901c3323e705f79e7bb9116ae432bf740af4`。未改 Antigravity 工作树。
- 审查修复依次为 `522794a` 炉灯，`f559657` 附魔，`d692edb` 流体接触面，`ae76e2b` 动画材质。后续开发从含四项修复的主线切出，避免单独重放旧补丁。
- 实机待检查一座运转中的焦炉和高炉、炼金炉冷热切换、持物与盔甲附魔叠加、模组流体与原版水相接以及资源重载后的动画贴图。此前两批 QA 都未找到 `etfuturum:sea_lantern`，复测需采用当前包注册的方块。实机覆盖与离屏结果分列于 [BENCHMARKS.md](BENCHMARKS.md)。

## 2026-12-31 · 手持物品图集 PBR

请交叉核对 `5c95ef5` 的主副手、GT 工具头与握柄、附魔、资源重载和关闭 AutoPBR 后的回退。优先量取大型整合包首次读取物品伴随贴图的耗时。未修改正式游戏实例，未合入主线。

## 2026-12-31 · 手持物品图集动画

请交叉检查 AtlasAnimations 去重中的 FrameSampling、Angelica 只推进计数时的条带帧以及物品重拼后 GL 名复用。实机切换原版时钟、GT 多层工具与附魔物，核对颜色、镜面与资源重载。

## 2026-12-31 · 第一人称手臂与独立模型材质

请核对 HandTextureSource 的活动皮肤与静态模型边界，重点看玩家投影先上传时的材质分键、GL 名回收与异常释放。对照 NVIDIA deriveLabPBRSpriteId 以及 1.7.10 的 skins/<玩家标识>。

## 2026-12-31 · P0-3 隐藏手部时的玩家投影提前提交

请交叉核对 NVIDIA RemixEntityPass.captureOffFrustum 与旧版 RenderGlobal 时序、RenderPlayer 装备/附加层、视野外对象回退和 Forge pass 还原。关注 shadowPublished 与 GPU 结果的区别。六个部件与提交回执仅是前置条件，第三方原始 GL 或自定义模型仍需实机对照，暂不扩大默认接管。

## 2026-12-31 · 第一人称手部与水面深度复用（RTX 5070）

在独立分支 `codex/p0-dec31-ownership` 复核 `f873b13`、`b3a791c` 与 `5bf27c1`。基线为 `codex/held-item-pbr@432a33f`，无需再次合入 #2。请分别审查 LWJGL3ify 的类级注解、分块参考纹理与手部深度的独立性、无模型遮罩时的手部检查以及 `waterClearFront` 与 Angelica 深度精度。确认缺少配对深度和纯水判据时没有省掉原回退，并复查 NVIDIA 与 Angelica 对应方法，见 UPSTREAM_MAPPING.md。

余项按 GOAL.md 执行。先测多层高灯数基地的切换和灯光稳定性，再核对配对 Runtime 的实际调度。P0-3 尚需同帧原始 RTX 与最终颜色、纯透明玻璃、关闭投影对照、装备与皮肤重载、失败恢复及 DH。保留分支和实验默认值，未合入主线。

## 2027-01-01 · P0-3 · 减少重复深度绘制和整幅副本（待实机验证）

`codex/p0-jan01-render-reuse` 自 `51d6cde` 至 `99b5149` 的源码及[上游映射](UPSTREAM_MAPPING.md)已复核，JVM 测试见本文开头。以下是保留的实机复核项目。

1. 检查实体从视锥外阴影、手部或提前提交转到可见世界时的位置缓冲创建，换肤、资源重载和切世界时的引用释放。相同坐标、不同姿态或材质必须保留各自的 RTX 输出。
2. 检查局部清深度后前景移除、背景重现、同名 GL 缓冲复用、镜头移动和未知边界。机器与模型同时变化仍要全量回退。水和玻璃的分类更新默认关闭。
3. 检查纯雪、混合雨雪、手部和世界深度的生命周期。混合帧颜色分块不得授予直出，切换区块表和临时颜色时不得留下旧内容。镂空玻璃边缘重新入镜必须恢复原判定。
4. 对照 NVIDIA 的提交、网格管理和最终输出，确认这些宿主层适配仍有必要。后续按[验收记录](BENCHMARKS.md) 补同帧图像、交错帧时间和异常回退。

## 2027-01-02 · P0 第二批（A–J）隔离集成交接给 Codex

- **集成分支**：`gemini/p0-r2-integration`（基线 `2890643e1cd719b1bd63da85d55917b6067dfb3f`，祖先校验 `411005e` 通过，各主题 `--no-ff` 独立可回退）。
- **产物校验**：`rtxremixgtnh-0.1.0-alpha.1.jar` SHA-256 = `1FE9F841056E9234C8BE963F80F75942EEABDCC767E02BC4735E9255C4E8F08C`（863 条目，无测试/探针/QA 类）。
- **测试汇总**：JVM `784/784`（`renderer-core` 245 + root 539）；Python 3.12.14 `9/9`；离屏 GPU 探针 `34/34` 全通过（0 失败）。详见 `BENCHMARKS.md` 与 `docs/p0/20270102-r2-A.md` 至 `docs/p0/20270102-r2-J.md`。
- **留待后续排期的跨任务改进建议**（本轮未越界修改）：
  1. **B 提示**：`interleavedAB N=32` 去重到 2 个实例后会低于 `GeometryDepthMask.MIN_SHAPE_INSTANCES=3`，以减少 30 个图元/实例换取 +1 次 GL 调用；是否评估降至 2 留待后续决定。
  2. **G 建议 1**：在 `ChestScene` 增加只读 `hasOffFrustumChest(...)` 检查（不触发 `checkForAdjacentChests()`、纹理绑定或网格上传），进一步省去提前玩家投影中无阻塞实体但仅有视锥外箱子时的无效捕获。
  3. **G 建议 2**：将 `RemixSession.compositeOpaque` 中的 `shadowPublished()` 移至 `earlyProbe.published(...)` 与 `composite.drawPass0(...)` 成功之后，避免发布失败时误计数。
  4. **G 建议 3**：在 `WorldEntityCapture` 暴露纹理代际或校验 `AbstractTexture` 对象身份，强化跳过 `invalidateTexture` 的模组换肤防护。
- **操作边界**：未推送远端、未合入正式主线、未启动游戏、未修改正式 293 目录。等待 Codex 审核与用户决定下一步合并或实机验收。

## 2027-01-02 · Codex 复审结论

已核对 `gemini/p0-r2-integration` 的 `35e7d3b7842cf78e37416432e31b194dcc18ff88` 和全部十个主题。各合并树与从父提交重新合并的结果一致，保留 `411005e` 和 `c03ba82`。复审未发现仍阻止合入的问题。

| 范围 | 修复提交 | 回归验证 |
| --- | --- | --- |
| E 天气 | `7ddedde` | 换目标保留宿主绘制，嵌套异常恢复外层采集 |
| H 双箱 | `d91d6d9` | 主箱缺席、被剔除或重复时保留背景，反序及零模型预算路径单测通过 |
| G 投影 | `d57f228` | 收到皮肤失效后允许同名重传，提前绘制成功后才记发布 |
| F 透明遮罩 | `6b64dfc` | 分开计回退、实际重放帧、调用和缓存命中。新旧口径见 [兼容性说明](COMPATIBILITY.md) |
| J 采样工具 | `a595c94`、`6b64dfc`、`b498227` | 一组完整对照成功，11 组冲突、缺失、重复或乱序的反例均返回 2 |

复审版使用 JDK 25 重新执行 `:renderer-core:test`、`:test` 和 `:reobfJar`。245 + 542 项 JVM 测试和 13 项 Python 测试通过，无失败、错误或跳过。发布包 SHA-256 为 `DCF1EA135A1A7FC8A438F02E7CAB0019392918E55F58092C040D240FDC403799`，863 个条目，CRC 检查通过，无测试、QA、探针和日志文件。

默认和多开关两组 `RenderOwnershipProbe` 在中间包 `178FDF971C99366819838970CBE7F33DD756FA0AB80763D78C083AD2F52BE3A9` 上均通过。最终包与中间包逐条解压比较，仅 `BlockEntityCandidates`、`EarlyEntityProbe` 及其内部类共 5 项发生变化。最终源码通过双箱专项单测和 43 组离屏检查，其中 42 组从发布包加载，玩家投影探针需用 MCP 名称，从同次构建的类目录加载。

未启动游戏或更换正式 293 的模组。跨模组未通知换肤、视锥外箱子只读预判、实体实例化阈值和实机画面仍待后续验证。保留原画质、灯光预算和实验开关默认值。
