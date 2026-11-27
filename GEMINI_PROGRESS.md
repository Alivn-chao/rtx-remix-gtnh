# Gemini 透明材质专项开发进度 (`GEMINI_PROGRESS.md`)

- **开发基准提交**：`3ecc39590e8fed3ccb0d26d5b463d4c918b209a7` (`codex/renderer-next`)
- **独立 Worktree**：`G:\work\rtx-remix-gtnh-translucent`
- **独立开发分支**：`gemini/translucent-materials`
- **协作状态**：未修改、未重置、未切换 Codex 主工作区 (`G:\work\rtx-remix-gtnh`，检查时 Codex 正处于 `ChunkManager.java` 与 `TerrainSectionMeshes.java` 的未提交开发中)。

## 2026-11-27

### 1. 仓库状态核查与独立工作区建立
- 完整阅读 `GOAL.md`、`ARCHITECTURE.md`、`PROGRESS.md`、`COMPATIBILITY.md`、`BENCHMARKS.md` 与 `README.md`，确认 Codex 已在 `ab0157d` / `ac92d24` / `3ecc395` 落地 `TranslucentSurface`、16 色原版染色玻璃方块与玻璃板体积采集及初始测试室，避免重复实现。
- 基于最新已提交的 `codex/renderer-next` (`3ecc395`) 创建独立 Git Worktree `G:\work\rtx-remix-gtnh-translucent` 与分支 `gemini/translucent-materials`。
- 验证本地 JDK 25 (`G:\work\rtx-remix-gtnh\.local\temurin25`) + GTNH 2.9.0 实例依赖可离线完成完整 Gradle 编译与测试。

### 2. NVIDIA 原生透明材质能力实测调研
- 直接核对上游 `G:\work\rtx-remix-minecraft-upstream` 的 `remix_c.h`、`remixbridge.cpp`、`BlockTextureManager.java`、`BlockQuadEmitter.java`、`TerrainRenderLayer.java` 及本项目 `rtxremix-java`。
- 确认固定版本 C API `0.16.1` (`v0.1.1` / `minecraft-rtx2-a00da12a-win64-release`) 的 `MaterialInfoTranslucentEXT` 完整支持：IOR、透射色、测量距离、透射贴图、薄壁模式 (`thinWallThickness`) 与漫反射覆盖层 (`useDiffuseLayer`)，**不支持粗糙透射 (`roughness`)**。
- 明确 NVIDIA 官方对普通无色玻璃 (`L_GLASS`) 采用 `useDiffuseLayer = true` + `transmittanceTexture = 0`（防止原版 `glass.png` 透明区灰白 RGB 将清玻璃染暗），区别于染色玻璃的 `transmittanceTexture = atlasAlbedo` + `useDiffuseLayer = false`。

### 3. GTNH 2.9.0 工业玻璃与透明方块字节码核实
- 使用 `javap` 直接核查本机 GTNH 2.9.0 (`C:\Users\1\AppData\Roaming\PrismLauncher\instances\290\.minecraft\mods`) 实际 Mod JAR：
  - `gregtech-5.09.54.265.jar`：`gregtech:gt.blockglass1` (`meta 0..10`，确认 **`meta 6` 是 `Spinmatron_Chamber_Grate` 格栅而非玻璃**，**`meta 10` 才是 `ReinforcedGlass`**)、`gregtech:gt.blocktintedglass` (`meta 0..15`)、`bartworks:BW_TieredGlass` (`meta 0..10` HV..UXV)、`bartworks:BW_ExtraGlass` (`meta 0..5`)、`gtnhlanth:casing.shielded_accelerator_glass`、`tectech:tile.quantumGlass` & `spatiallyTranscendentGravitationalLens`（自定义 `RenderDoubleSidedGlass`）。
  - `industrialcraft-2-2.2.828-experimental.jar`：`IC2:blockAlloyGlass`（确认 `Pass 0` 标准立方体）。
  - `appliedenergistics2-rv3-beta-1095-GTNH.jar`、`ae2fc-1.5.116-gtnh.jar`、`EnderIO-2.10.51.jar`、`Railcraft-9.17.36.jar`、`chisel-2.17.34-GTNH.jar`、`OpenBlocks-1.12.22-GTNH.jar`、`IronChest-6.1.13.jar`、`TConstruct-1.14.123-GTNH.jar`、`buildcraft-7.1.65.jar`。

### 4. 代码实现、自动化测试与提交
- **`61616be`**：在 `:renderer-core` 新增 `MaterialClass`、`TranslucentFallbackPolicy`、`TranslucentRuntimeCapabilities`、`TranslucentMaterialProfile`、`TranslucentMediaBoundary` 及 3 组 JUnit 5 测试（物理 Beer-Lambert 吸收、精确菲涅尔与全内反射临界角、sRGB↔Linear 颜色空间、跨区块玻璃↔水/冰介质分离、C API `0.16.1` 能力验证）。
- **`7f954e3`**：在 GTNH 模块新增 `TranslucentMaterialRegistry`（覆盖全部 6 类原版透明材质 + 已核实 GTNH 2.9.0 工业玻璃/储罐/水晶箱/CTM 规则）、`TranslucentMaterialConfig`（`config/rtxremixgtnh-translucent.properties` 独立 `key=value` 解析，支持 `#RRGGBB` 自动转线性与资源包优先）、`TranslucentGeometryValidator` 及 2 组 JUnit 5 测试（覆盖 Forge、Celeritas Compact、Celeritas Vanilla-like 全部 16 种玻璃板水平连接拓扑面积守恒与混合介质分离）。
- **`831b55f`**：新增 `tools/New-TranslucentValidationSuite.py` 与自验证通过的 `tools/fixtures/rtx-translucent-validation-suite.schematic` (64×10×42，涵盖原版清玻璃/16色染色方块与玻璃板/冰/水/多层同异色/跨区块接缝/金属镜面/日光天窗与萤石人工光/GTNH 工业玻璃全对照与格栅负向对照)。
- **测试结果**：`gradlew.bat test :renderer-core:test` **全部通过（116/116：root 43 + renderer-core 73）**，无失败、无跳过。

### 5. 交叉代码审查与交付文档
- 完成 `codex/renderer-next` (`3ecc395`) 深入交叉审查，记录 10 项具体到文件行号、触发条件、风险、修复建议与复现方法的发现，写入 `GEMINI_REVIEW.md`。
- 完成技术文档 `TRANSLUCENT_MATERIALS.md` 与交接文档 `GEMINI_HANDOFF.md`（提交 `2ebf1b9`；Round 1 全部 4 个提交已由 Codex 按原作者整合至 `codex/renderer-next` 的 `5a39ff9`）。

---

## Round 2 协同开发（基于 `5a39ff9` 审查 + 首批工业玻璃核验）

- **审查基准提交**：`5a39ff9478aa19140c8d8f12b618fc2170570ded` (`codex/renderer-next`，只读审查，未重写本分支历史、未触碰主渲染文件与 Codex 工作区)

### 1. 首批工业玻璃字节码 + PNG RGBA 像素实证与规则校准 (`ee1007e`)
- 对 GTNH 2.9.0 本地 JAR 反汇编 `BlockGlass1`、`BlockCasingsAbstract`、`BlockTintedIndustrialGlass`、`GTRendererCasing`、`BWBlocksGlass`、`BWBlocksGlass2`、`BWBlocks`、`BlockTexGlass`、`BlockMetaData`、`BlockBase` 及 `angelica-2.2.43.jar` (`BlockRenderLayer`、`AngelicaChunkBuilderMeshingTask`)，并逐张解析所有原始 PNG 的 RGBA 分布：
  - **`IC2:blockAlloyGlass`**：确认 Pass 0 / `renderType=0` / `isOpaqueCube=false`，Angelica 下稳定落入 `CUTOUT_MIPPED`；PNG 为纯二值窗格 (`a0=59%`, `amid=0%`, `a255=41%`)，须 `useDiffuseLayer=true, sampleAtlasTransmittance=false`，仅剔除同方块。
  - **`bartworks:BW_TieredGlass` (`0..10`) & `BW_ExtraGlass` (`0..5`)**：确认 Pass 1 / `renderType=0`（无 ISBRH）；发现 `BWBlocksGlass.shouldSideBeRendered` 使用 `neighbor instanceof BWBlocksGlass` 跨全部 `0..10` 档位剔除共享面，因此在 `ee1007e` 中将所有 BartWorks 硼硅玻璃 profile 统一为 `IOR=1.47` 防止跨档剔除产生开口 IOR 接缝；确认 `BW_ExtraGlass@1..5` (`*Transparent.png`) 为 `a0=77%, amid=0%`（含 `UniversiumTransparent` 纯黑 `a0` RGB），须保持 `useDiffuseLayer=true, sampleAtlasTransmittance=false`。
  - **`gregtech:gt.blockglass1` (`meta 10` 及 `0..9`)**：发现 `BlockCasingsAbstract.getRenderType()` 返回自定义 ISBRH **`GTRendererCasing.mRenderID`**（非 `0`），但反汇编确认其 `renderWorldBlock` 不调用原始 `GL11`、仅用 `Tessellator` 输出 6 面四边形加可选 `RenderOverlay`；确认 **`meta 10` (`REINFORCED_GLASS.png`)** 为纯二值窗格 (`a0=50% (0,0,0,0), amid=0%, a255=50%`) 须 `useDiffuseLayer=true, sampleAtlasTransmittance=false`，而 **`meta 0` (`GLASS_PH_RESISTANT.png`)** 为半透明窗格 (`a0=0%, amid=75%`)，已在 `ee1007e` 中由 `diffuseLayer` 校准为 `sampleAtlasTransmittance=true`；继续明确将 `meta 6` (`SPINMATRON_GRATE.png`) 标记为 `CUTOUT` 宿主回退。
- 在 `TranslucentMaterialRegistryTest` 新增 `enforcesVerifiedFirstBatchIndustrialOpticalAndPassContracts` 覆盖上述契约与单方块 `host_raster` 回退校验。
- **测试结果**：`gradlew.bat test :renderer-core:test` **117/117 全部通过（root 44 + renderer-core 73）**。

### 2. 拆分交付：`5a39ff9` 清玻璃/水遮挡审查 (`44833e6`) vs 工业 Pass 0 覆盖条件
- **`GEMINI_REVIEW.md` (`44833e6`)**：独立交付 `5a39ff9` 的 5 项可复现风险（重点包含 `[5a39ff9-CG-01]` 严重缺陷：前景不透明墙体或实体遮挡后方清玻璃时 `TerrainComposite.java:288` 直接 `discard` 截断终帧 RTX 合成），并逐项核对 Round 1 `[R-01]`~`[R-06]` 在 `5a39ff9` 中的修复状态。
- **`TRANSLUCENT_MATERIALS.md`**：独立交付 §3.1 首批工业玻璃字节码与 PNG 实测表、§3.2 工业 Pass 0 覆盖条件（含 Forge `remixGtnh$usesStandardAlbedo` 去方向阴影/AO 条件、Angelica `CUTOUT_MIPPED` 路由实证与 `CLEAR_VOLUME` 多材质绑定）及 §3.3 Pass 1 工业玻璃接入差异（BartWorks 无 ISBRH 直通 vs GregTech `GTRendererCasing` + `RenderOverlay` 保护）与显式回退清单。

### 3. GregTech `gt.blockglass1@10` 覆盖板 UV 识别可靠性与 `meta 6` 格栅回退验证
- 全链路反汇编 `GTRendererCasing`、`RenderOverlay`、`SBRWorldContext`、`GTCopiedBlockTextureRender`、`GTRenderedTexture`、`GTMultiTextureRender`、`IIconContainer.canRenderInPass`、`GTCustomAlphaBlockIconContainer`、`AngelicaChunkBuilderMeshingTask` 及 GTNH 2.9.0 全 Mod JAR 内所有 `RenderOverlay` 调用方（含 `vendingmachine.OverlayHelper`）。
- 证实：**仅凭 UV 不完全可靠**——异贴图 Pass-1 覆盖板与 Angelica CTM 可被 UV 拦截，但同贴图/染色/发光叠加的 `RenderOverlay` 经 `SBRWorldContext` 两次 `Math.nextDown`/`Math.nextUp`（仅 `double` ULP 偏移）在 `float` 与 Celeritas `COMPACT` 下量化为完全同面的重复四边形且 UV 仍在 `REINFORCED_GLASS` 内，会绕过纯 UV 检查。
- 在 `TranslucentGeometryValidator` 新增 `inspectOverlaySafety(...)`（UV + 区块格 6-bit 轴向面唯一性 + 染色检查），在 `TranslucentGeometryPipelineTest` 新增 4 组覆盖 `FORGE` / `VANILLA_LIKE` / `COMPACT` 的自动化测试，分别验证：无覆盖板 `meta 10` 正常采集、异贴图覆盖板整块 UV 回退、同贴图覆盖板绕过纯 UV 但被重复面守卫捕获、以及 `meta 6` 格栅与 `meta 10` 同区块相邻时 100% 保持宿主回退且不触发跨介质误内收。
- 在 `TRANSLUCENT_MATERIALS.md` §3.4 与 `GEMINI_HANDOFF.md` 补充完整证据与双保险接入建议（`RenderOverlay.get` 主闸门 + 6-bit 轴向面唯一性副闸门）。
