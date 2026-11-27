# Angelica / Celeritas 渲染所有权、双重混合与 `primaryScene` 双提交审计报告 (`ANGELICA_RENDER_OWNERSHIP.md`)

- **审计基准**：`origin/codex/renderer-next` `fa74919`（`Preserve AE2 coverage across culled draws and stale tiles`）
- **独立分支 / Worktree**：`gemini/angelica-render-ownership`（`D:\workmainGemini\rtx-remix-gtnh-angelica-ownership`，未触碰 `D:\workmain` 与生产渲染代码，未启动 Minecraft）
- **复用实机验收场景基准**：`origin/gemini/ae2-runtime-qa` `f644bfe`（`tools/fixtures/AE2_RUNTIME_QA.md` 中的 `S0`/`S1` 区块对齐场景，含智能线缆 3 层频道条、整块与面板 ME 接口、同区块水/冰槽、石头/染色玻璃伪装板及动态 TESR `ME Storage Monitor`）
- **本机字节码核验源**：`F:\prism\290\.minecraft\mods\angelica-2.2.43.jar`、`appliedenergistics2-rv3-beta-1095-GTNH.jar`、`gregtech-5.09.54.265.jar`

---

## 1. 实际绘制入口与逐层渲染所有权矩阵（Angelica 2.2.43 OpenGL，`primaryScene=true` + `physicalGlass=true` + `captureAe2=true`）

### 1.1 实际调用序（源码与 Angelica 字节码追踪）

1. `EntityRendererMixin.remixGtnh$worldFrame`（L23-33）→ `RemixClient.beginWorldFrame()` → `RendererFrameCoordinator.beginWorld()`。
2. `EntityRendererMixin.remixGtnh$renderTerrainPass(pass=0)`（L38-44）→ `CeleritasWorldRenderer.drawChunkLayer(SOLID / CUTOUT_MIPPED)` → **`CeleritasTerrainDrawMixin.remixGtnh$drawTerrain`**（L21-24）：
   - `CeleritasTerrainCoverage.captures(pass)` 对 `solid` 与 `cutout_mipped` 为 `true`。
   - 调用 `RemixClient.claimPrimaryTerrain` → `RemixSession.claimPrimaryTerrain`（L302-312）→ `RendererFrameCoordinator.renderPrimaryTerrain`（L100-131）：
     - 若所有可见段满足 `CeleritasTerrainCoverage.covers`（`resident.buildTime == remixGtnh$meshVersion && opaqueComplete`），执行**第 1 次 RTX 提交**（`publishPrimaryTerrain`），由 `TerrainComposite.drawPrimaryTerrain` 写主帧缓冲颜色与深度（`gl_FragDepth = remixDepth`），拍下 `terrainPreviewDepth`，随后 `return;` **跳过** Angelica `solid` 与 `cutout_mipped` 的原版绘制。
     - 若任意可见段未覆盖（例如 `opaqueComplete == false` 或新区块未上传），返回 `false`，放行 Angelica `original.call(...)` 绘制 `solid` 与 `cutout_mipped`（`AngelicaPipelineState.setup()` 启用 `glDepthMask(true)`，写颜色与深度），并在 `afterOpaqueTerrain` 进入 `beginOpaqueCapture`。
3. `EntityRendererMixin.remixGtnh$renderOpaqueEntities`（L65-71）→ 宿主绘制首轮实体、普通 TESR 与 Angelica 缓存 TESR（写颜色和深度），同时 `AngelicaModelPartMixin` / `AngelicaTesrBatchMixin` / `TessellatorDrawMixin` 捕获几何进入 `WorldEntityCapture` → `afterEntities`（`RemixSession.java:635-643`）调用 `deferOpaqueCapture(checkpointLateRaster)` 拍下 `beforeLateColor` / `beforeLateDepth`。
4. `EntityRendererMixin.remixGtnh$renderTerrainPass(pass=1)` → `CeleritasWorldRenderer.drawChunkLayer(TRANSLUCENT)` → **`CeleritasTerrainDrawMixin.remixGtnh$drawTerrain`**（L25-26）→ `RemixClient.renderCapturedTranslucent` → `RemixSession.captureDeferredTranslucency`（L745-780）：
   - 拍 `beforeWaterColor` / `beforeWaterDepth` → **始终执行 `original.call(...)`**（字节码证实 `AngelicaRenderPassConfiguration$AngelicaPipelineState.setup()` 无条件执行 `glDepthMask(true)`，同时 `TRANSLUCENT` 启用 Alpha Blend，因此 **Angelica 在此完整写了混合后的颜色与深度**）→ 拍 `afterWaterColor` / `afterWaterDepth`。
5. 第二轮实体/TESR 与粒子绘制（写颜色；视各渲染器状态写或不写深度）。
6. `EntityRendererMixin.remixGtnh$beforeRenderLast` / `afterForgeHand` / `captureFirstPersonItem` → `RemixSession.submitCapturedScene(true)` → `RendererFrameCoordinator.submitLateCapturedOpaque()`：
   - 执行**第 2 次 RTX 提交**（含地形 + 水 + 染色玻璃/冰 + `CLEAR_VOLUME` + 全部两轮捕获实体），随后 `TerrainComposite.drawTerrain(..., preserveRaster=true, deferred)` 覆写主帧缓冲。

### 1.2 逐层所有权总表

| 类别与代表对象 | 接管状态 | Angelica 是否写颜色 | Angelica 是否写深度 | RTX 是否提交相同几何 | 最终像素颜色写入者（当前 `fa74919`） | 关键隐患 |
| --- | --- | :---: | :---: | :---: | --- | --- |
| **Opaque (`solid`)**<br>原版石块、完整方块 `BlockInterface`、GT 机器底壳 | `primaryTerrain=true`（全覆盖） | **否**（跳过） | **否**（跳过；由第 1 次 RTX `drawPrimaryTerrain` 写 `remixDepth`） | **是**（Pass #1 与 Pass #2 均提交 `SOLID`） | **RTX 独占**（Pass #1 写底图，Pass #2 覆写最终带实体阴影结果） | 双提交；且 Pass #1 写入的是低分辨率/带抖动 `remixDepth`（`[OWN-TR-03]`） |
| **Opaque (`solid`)**<br>含回退段时（`opaqueComplete=false`） | 混合回退 | **是** | **是** | **是**（仍进 `SOLID`） | Pass #2 `TerrainComposite` 按 `confidence` 与 `rasterColor` 插值（L385） | 边缘 `0 < confidence < 1` 混入宿主色 |
| **Cutout (`cutout_mipped`)**<br>原版树叶/草、GT 机器覆盖层 | `primaryTerrain=true` | **否**（跳过） | **否**（由 Pass #1 RTX 写深度） | **是**（`CUTOUT`/`LEAVES`/`TALL_GRASS`） | **RTX** | **GT 机器覆盖层与草侧面在 Angelica 下未进 `MACHINE`/`GRASS_BLOCK`，跳过 `TerrainFaceLayers.separate`（`[OWN-DB-04]`）** |
| **AE2 `PartCableSmart`（3 层频道条）& `PartInterface`（2 层状态灯）** | `captureAe2=true` 且合法 | `primaryTerrain=true` 时 **否**；回退时 **是** | 同左 | **是**（经 `Ae2ModelCapture.captureCeleritasCutout` 切入 `Layer.MACHINE`，经 `TerrainFaceLayers.separate` 分离） | Pass #2 `TerrainComposite`（命中 `machineMask` 即 `matchesShape=true`） | **暗部阴影触发 L376-384 `mix(result, original, blend)`（最高 72%），洗白实体阴影或在回退帧混入原版色（`[OWN-DB-02]`）** |
| **普通 Alpha（实体/TESR/缓存 TESR，`SRC_ALPHA`）** | 首轮（`beforeLate` 前） | **是**（与背景混合） | 视原版状态（常为 **否**） | **是**（`WorldEntityCapture` / `AngelicaTemplateCapture`） | 深度写关闭时常按背后地形深度判定，易 `discard` 或按 `confidence` 二次混入宿主色 | **双写且所有权分裂（`[OWN-DB-03]`）** |
| **普通 Alpha 与不透明实体/TESR** | 第二轮（`beforeLate` 后） | **是** | 视原版状态 | **是**（仍进 Pass #2 RTX） | **100% 宿主**（L315-317 `beforeLateColor != rasterColor` 必然 `discard`） | **RTX 重复提交却在主视角永远被宿主原版颜色覆盖（`[OWN-DB-03]`）** |
| **物理透明 — 清玻璃及边框（`minecraft:glass` / `glass_pane`）** | `primaryTerrain=true` + `physicalGlass=true` | **否**（Pass 0 跳过；边框无 Pass 1） | **否**（Pass #1 RTX 画 `CLEAR_CUTOUT` 边框深度，透明区透空） | **是**（Pass #1 提交 `CLEAR_CUTOUT`，Pass #2 切换为 `CLEAR_VOLUME` 含 `useDiffuseLayer=true` 边框） | 校验通过时 **RTX**；若后方有水/折射深度失配或后台有 `TRANSLUCENT_FALLBACK` 则 **`discard` 回退为 Pass #1 镂空或宿主混合色** | 同帧 `CLEAR_CUTOUT ↔ CLEAR_VOLUME` 翻转（`[OWN-DB-05]`）；清玻璃→水易 `discard` 且连带丢水（`[OWN-DB-01]`） |
| **物理透明 — 水、原版冰、16 色染色玻璃/板、水与冰交界** | `physicalGlass=true` + `coversTranslucent=true` | **是**（Angelica `TRANSLUCENT` 始终执行 Alpha Blend） | **是**（`AngelicaPipelineState.setup()` 强制 `glDepthMask(true)`） | **是**（水/冰/染色玻璃经 `TerrainMediaSnapshot` `1/4096` 分离后提交 RTX） | 内部匹配像素由 **RTX 覆写**；岸边 1px 混入 20% `rasterColor`；折射深度失配或后台存在 `TRANSLUCENT_FALLBACK` 时 **`discard` 暴露宿主双混颜色** | **岸边双重混合 + 玻璃→水折射失配回退 + `fallbackDepth < before` 误杀前景物理透明（`[OWN-DB-01]`）** |
| **工业玻璃（IC2 / BartWorks / GT `gt.blockglass1@10`）** | 当前 `fa74919` 未接入 `TerrainOptics` | Pass 0（IC2）被 `primaryTerrain` 跳过；Pass 1（BW/GT）**是** | Pass 0 跳过；Pass 1 **是** | Pass 0（IC2）**错误按普通 `CUTOUT` 进 RTX**；Pass 1（BW/GT）**否**（进 `TRANSLUCENT_FALLBACK`） | Pass 0（IC2）被 RTX 当不透明镂空画；Pass 1（BW/GT）由宿主绘制，并触发 L169 误杀其前方的物理水/玻璃 | **Pass 0 工业玻璃失真 + Pass 1 工业玻璃作为 `TRANSLUCENT_FALLBACK` 误杀前景物理透明（`[OWN-DB-04]` / `[OWN-DB-01]`）** |
| **宿主回退（`HOST_CUTOUT`：AE2 伪装板 / `TileCableBusTESR` / 禁用清玻璃；`TRANSLUCENT_FALLBACK`）** | `opaqueComplete=false` 或 `fallbackMask` 命中 | **是**（`HOST_CUTOUT` 使整段 `opaqueComplete=false`，放行宿主 Pass 0；`TRANSLUCENT_FALLBACK` 放行宿主 Pass 1） | **是** | **否**（`TerrainScene.java:95, 128` 丢弃 `HOST_CUTOUT`；`TRANSLUCENT_FALLBACK` 仅生成 GL `DepthGeometry`） | **宿主独占** | 当物理透明位于 `TRANSLUCENT_FALLBACK` **前方**时，L169/L184 仍因 `fallbackDepth < before` 强制把前景物理透明回退宿主 |

---

## 2. 双重透射、双重混合与贴图覆盖专项审计（三类问题区分）

### 核心结论：宿主已混合的玻璃/水面颜色是否再次进入 RTX 透射或最终合成？

1. **不会进入 RTX 路径追踪器内部透射**：RTX 仅接收方块图集纹理（`TerrainAtlas`）与独立物理材质（`MaterialInfoTranslucentEXT` / `WaterMaterial`），绝不读取 Minecraft 主帧缓冲颜色，因此不存在“光栅混合色进入光追射线再透射”。
2. **但会通过 3 条明确路径进入最终屏幕输出或覆写 PBR**：
   - **直接双重混合**：`TerrainComposite.java:220-226, 251` 在水面岸边像素直接将 **`rasterColor`（宿主已混合帧缓冲）按 20% `mix` 进 RTX 光追水色**。
   - **折射/回退误判导致宿主双混色覆盖 PBR**：`TerrainComposite.java:169, 184, 193-195, 291, 301-303` 在 `glass → water`、`clearGlass → water` 或前景物理透明叠加后台 `TRANSLUCENT_FALLBACK` 时触发 `discard`，将宿主 Pass 1 已经做过 Alpha Blend 的**原版水+玻璃混合色**直接留在屏幕上。
   - **机器/AE2 暗部回混**：`TerrainComposite.java:376-385` 对所有 `Layer.MACHINE`（含 AE2 智能线缆与面板接口）在暗部将最多 **72% 的 `rasterColor`**（原版光栅色，或 `primaryScene` 下无实体阴影的早期主地形色）混回 RTX 最终像素。

### 问题分类总览与详细条目

#### 问题分类映射
- **类别 A（原版颜色覆盖 PBR / 双重混合）**：`[OWN-DB-01]`、`[OWN-DB-02]`、`[OWN-DB-03]`
- **类别 B（同一几何重复进入 RTX / 同帧材质翻转 / 缺叠层分离）**：`[OWN-DB-04]`、`[OWN-DB-05]`、`[OWN-DS-01]`
- **类别 C（相机、深度、抖动、投影或版本不一致）**：`[OWN-TR-01]`、`[OWN-TR-02]`、`[OWN-TR-03]`、`[OWN-DS-01]`

---

### `[OWN-DB-01]`（严重 | 类别 A）— 物理透明合成中的岸边双重混合、折射深度误弃与后台 `TRANSLUCENT_FALLBACK` 误杀前景

- **代码位置**：
  - `src/main/java/com/nvidia/rtxremix/gtnh/client/TerrainComposite.java` L161-178（`visiblePhysicalSurface`）、L179-196（`visibleClearGlass`）、L220-226 & L251（`waterColor` shoreline 20% 混合）、L283-312（主分发逻辑）
  - `src/main/java/com/nvidia/rtxremix/gtnh/client/GeometryDepthMask.java` L72-83（`renderPhysicalTranslucency`）
- **触发条件**：
  1. **水 → 玻璃/岸边（岸边双重混合）**：物理水面像素紧邻任意深度 `<= water` 的非水像素（包括岸边固体块、露出水面的玻璃/冰框），开启默认 `repairEdges=true`。
  2. **玻璃 → 水 / 清玻璃 → 水（折射深度失配回退）**：染色玻璃、冰或清玻璃位于水面前方，RTX 路径追踪输出折射后的水底或水面深度 `traced`，既不等于前表面 `nearest` 也不等于直线背景 `background`。
  3. **前景物理透明 + 后台 `TRANSLUCENT_FALLBACK`（深度比较基准错用）**：物理水、染色玻璃、冰或清玻璃（深度 `z_phys`）位于未接入透明物（深度 `z_fb`，如工业玻璃或 AE2 染色玻璃伪装板）**前方**，且均在不透明底面（深度 `z_bg`）之前（`z_phys < z_fb < z_bg`）。
- **当前颜色/深度写入顺序**：
  1. Pass 0 写入不透明底色 `OPAQUE_BG` 与深度 `z_bg`。
  2. Angelica `TRANSLUCENT` 执行 `glDepthMask(true)` + Alpha Blend，按从远到近把水与玻璃叠加写入主帧缓冲（`rasterColor = HOST_DOUBLE_BLENDED`，深度写为最近透明面）。
  3. Pass #2 RTX 对同一组水/玻璃几何做完整物理路径追踪，输出 `remixColor` 与 `remixDepth`。
  4. `TerrainComposite` 执行：
     - 触发条件 1：L251 执行 `mix(remixColor, rasterColor_neighbor, 0.20)`，将宿主帧缓冲颜色直接混入 RTX 水面；
     - 触发条件 2：L291（清玻璃）或 L303（染色玻璃/冰）`discard`，直接暴露宿主已双重混合的 `HOST_DOUBLE_BLENDED`（且清玻璃 L286 命中后不走 `else if (deferredWater)`，连带放弃后方水面 RTX）；
     - 触发条件 3：L169/L184 判断 `translucentFallbackDepth < before`（即 `z_fb < z_bg`，恒为真，**未与 `surfaceDepth` 比较**），误把前景物理透明也整片 `discard` 为宿主混合色。
- **预期所有权**：
  - 完整被 RTX 覆盖的物理透明像素（含水 ↔ 玻璃/冰任意前后叠放与岸边像素）必须由 **RTX 100% 独占最终颜色**，不得向其混入 `rasterColor`；
  - 仅当像素**无物理透明覆盖**，或 **`TRANSLUCENT_FALLBACK` 位于最前 / 需要宿主透明几何本身可见**时，才由宿主保留该像素颜色。
- **修复建议（所有权与提交顺序，禁止深度偏移/透明度/曝光掩盖）**：
  1. 移除 L251 `mix(result, shoreline / shoreSamples, 0.20)`（物理水面边缘由已覆盖的 RTX 邻域采样或完整地形接管解决，不混入宿主 `rasterColor`）。
  2. 区分物理透明的**所有权判定**与**深度校验**：对所有已确认在 `coversTranslucent` 区块内且无前景遮挡的物理透明像素（`water`/`stainedGlass`/`ice`/`clearGlass`），校验只需确认 `traced` 落在有效折射区间（`surface(traced) && viewDepth(traced) >= viewDepth(surfaceDepth) - tol`，或清玻璃透过至天空 `background >= 1.0 && traced >= 1.0`），不应要求折射光线深度严格等于直线 `background` 或前表面 `nearest`；且清玻璃失败时若后方是已覆盖水面，不得阻断水面所有权判定。
  3. 明确 `TRANSLUCENT_FALLBACK` 的层级所有权：对无 `TRANSLUCENT_FALLBACK` 的全覆盖透明区块，直接跳过 Angelica `TRANSLUCENT` 宿主颜色写入（从根源消除双重混合）；对含 `TRANSLUCENT_FALLBACK` 的像素，须在 `GeometryDepthMask` 与合成中按 `fallbackDepth < surfaceDepth` 区分前后关系，且当 `TRANSLUCENT_FALLBACK` 位于物理透明后方时，要么将该回退几何以基础 Alpha 材质同步纳入 RTX 场景，要么显式记录该像素退回宿主单路径绘制（避免两端半截叠画）。

---

### `[OWN-DB-02]`（高 | 类别 A）— `TerrainComposite` `matchesShape` 向暗部 `MACHINE`（AE2 智能线缆/接口、GT 机器）混入最高 72% `rasterColor`

- **代码位置**：`TerrainComposite.java` L342-345, L374-385；`RemixSession.java` L449-453；`TerrainScene.java` L172, L362-363
- **触发条件**：场景中存在任意 `Layer.MACHINE` 几何（Angelica `captureAe2=true` 下的 `PartCableSmart` / `PartInterface`、Forge 下的 GT/AE2 机器），且该表面在晚期 RTX 帧中处于阴影中（`rayLuma < 0.72 * originalLuma`）。
- **当前颜色/深度写入顺序**：
  - `primaryScene` 接管帧：`original = rasterColor` 是**第 1 次 RTX 提交写入的无实体阴影早期地形色**；当实体/玩家走到 AE2 线缆前投下阴影使晚期 `rayLuma` 变暗时，L381-383 将最多 **72% 的无实体阴影早期色**混回晚期帧，直接洗白实体阴影。
  - 混合/回退帧（例如挂载伪装板导致 `opaqueComplete=false`）：`original = rasterColor` 是**无 PBR 的原版光栅色**，最高 72% 的原版平面贴图颜色直接覆盖 RTX PBR 阴影表面。
- **预期所有权**：所有已提交进 RTX `Layer.MACHINE` 的像素，最终颜色应由 **RTX 100% 独占**，暗部可读性应由 PBR 反照率/自发光贴图（`AtlasMaterials`）与光追间照决定，绝不由宿主/早期帧亮度混回。
- **修复建议**：移除 `TerrainComposite.java:376-384` 的 `matchesShape` 颜色回混路径（及其对应的 `RemixSession.java:449-453` `machineMask` 额外渲染开销），对真正需要发光的 AE2 频道条/状态灯与 GT 指示灯统一走 `AtlasMaterials` 自发光纹理路径，而非在合成阶段回混 `rasterColor`。

---

### `[OWN-DB-03]`（高 | 类别 A + B）— 标准 Alpha 混合与双轮实体/TESR 在宿主与 RTX 间双写，第二轮与透明实体在主视角被宿主颜色覆盖

- **代码位置**：`EntityRendererMixin.java:65-78`、`RemixSession.java:437-444, 635-643, 675-679`、`WorldEntityCapture.java:105-140, 160-186`、`AngelicaTemplateCapture.java:34-56`、`TerrainComposite.java:313-319, 385`
- **触发条件**：`primaryScene=true` 下绘制任何被 `WorldEntityCapture` 或 `AngelicaTemplateCapture` 捕获的实体、TESR（含第二轮实体与 `SRC_ALPHA / ONE_MINUS_SRC_ALPHA` 混合部件）。
- **当前颜色/深度写入顺序**：
  1. 宿主在首轮（`beforeLate` 前）完整写出实体的原版颜色和深度；`WorldEntityCapture` 同步将其几何提交进 RTX。
  2. 宿主在第二轮（`beforeLate` 后）完整写出透明/二轮实体和 TESR 的原版混合颜色；`WorldEntityCapture` 仍将其几何提交进 RTX。
  3. 晚期合成中，L315-317 因 `beforeLateColor != rasterColor` 对第二轮全部像素强制 `discard`，使第二轮已提交进 RTX 的实体/混合 TESR **100% 保留宿主原版颜色**；首轮不写深度的透明实体也因深度仍为背后地形而触发深度失配回退或二次混合。
- **预期所有权**：
  - 已被完整捕获进 RTX 且无需宿主特种着色器的实体/TESR 批次，应在主视角由 RTX 独占最终颜色，并仅对未捕获/特种宿主实体保留宿主绘制；
  - 若当前阶段刻意将透明混合实体保留给宿主主视角（仅用 RTX 提供反射/阴影），则必须在架构文档和状态统计中明确标示为“宿主主视角所有权 + RTX 反射代理”，且避免在首轮不写深度透明像素上触发二次混合。
- **修复建议**：建立实体级捕获确认标记，对确认进入 RTX 主场景的不透明实体取消宿主颜色写入（仅在未收敛到单提交前按需写深度）；对明确保持宿主主视角所有权的透明/特殊实体，在合成遮罩中显式标为宿主独占而非依赖隐式颜色比对。

---

### `[OWN-DB-04]`（高 | 类别 B）— Angelica 下 GT 机器覆盖层与草侧面跳过 `TerrainFaceLayers.separate`，以及工业玻璃 Pass 0/Pass 1 所有权错配

- **代码位置**：
  - `src/main/java/com/nvidia/rtxremix/gtnh/mixin/RenderRegionManagerMixin.java` L63-69
  - `src/main/java/com/nvidia/rtxremix/gtnh/terrain/TerrainScene.java` L313-355, L390-392
  - `src/main/java/com/nvidia/rtxremix/gtnh/terrain/TerrainOptics.java` L22-33, L60-67
  - `src/main/java/com/nvidia/rtxremix/gtnh/terrain/CeleritasTranslucentCapture.java` L34-79
  - 字节码核验：`gregtech-5.09.54.265.jar` `BlockMachines.canRenderInPass(int)` 对 `pass=0` 和 `pass=1` 均返回 `true`。
- **触发条件**：
  1. 在 Angelica 下渲染任何带 `RenderOverlay` / 多层面板的 `gregtech:gt.blockmachines` 或原版 `minecraft:grass` 侧面叠层。
  2. 在 Angelica + `primaryScene=true` + `physicalGlass=true` 下渲染 `IC2:blockAlloyGlass`（Pass 0）或 BartWorks / GT 强化玻璃（Pass 1）。
- **当前颜色/深度写入顺序**：
  - GT 机器 Pass 0 几何（底壳 + 面板覆盖 + 发光覆盖）进入 Angelica `cutout_mipped` → `RenderRegionManagerMixin.java:63` 标为 `Layer.CUTOUT` → `TerrainScene.java:390` **仅对 `Layer.MACHINE || Layer.GRASS_BLOCK` 调用 `TerrainFaceLayers.separate`** → GT 机器多层共面四边形在 Angelica RTX 场景中**严格共面 Z-fighting**（原版 `Blocks.grass` 侧面叠层同理）。
  - Pass 0 工业玻璃（`IC2:blockAlloyGlass`）未接入 `TerrainOptics` → 进入 `Layer.CUTOUT` 作为普通不透明镂空网格送进 RTX，失去折射/透射语义；Pass 1 工业玻璃（BartWorks / GT）落入 `TRANSLUCENT_FALLBACK`，保留宿主绘制，同时触发 `[OWN-DB-01]` L169 误杀其前方原版水/玻璃。
- **预期所有权**：
  - Angelica 需与 Forge 对齐，在区块构建或切分阶段将 `gregtech:gt.blockmachines` 路由至 `Layer.MACHINE`、将 `minecraft:grass` 路由至 `Layer.GRASS_BLOCK`（复用同一共面叠层分离逻辑，且在 GT 机器带不支持 Pass-1 覆盖板时回退 `HOST_CUTOUT` + `TRANSLUCENT_FALLBACK`）；
  - 工业玻璃在正式接入 `TerrainOptics` / `CeleritasTranslucentCapture` 之前，Pass 0 工业玻璃（如 `IC2:blockAlloyGlass`）应归入 `HOST_CUTOUT` 保持宿主正确透明绘制，接入后再转入物理透明 `CLEAR_VOLUME` / `GLASS` 所有权。

---

### `[OWN-DB-05]`（中 | 类别 B）— 清玻璃边框漫反射层与镂空预览层的同帧切换

- **代码位置**：`TerrainScene.java` L249-261, L360-366；`ChunkManager.java` L175-189
- **核验结论（明确区分正常叠层 vs 重复/翻转提交）**：
  - **非同提交重复几何**：单次 RTX `ChunkManager.draw` 内，`drawClearGlass`（L179-188）通过 `cutout.mesh.hide()` 与 `translucent.mesh.hide()` 互斥切换，**不会**在同一次 `api.submit` 内同时提交 `CLEAR_CUTOUT` 和 `CLEAR_VOLUME`；`CLEAR_VOLUME` 的玻璃边框通过单层材质 `useDiffuseLayer = true` 表达，属于**正常单层材质特征**。
  - **存在同帧材质翻转**：在 `primaryScene=true` 双提交下，同一 Minecraft 帧的 Pass #1 显示 `CLEAR_CUTOUT`（不透明镂空）、Pass #2 立即切换为 `CLEAR_VOLUME`（物理透射体积），造成 DXVK-Remix 同一帧内清玻璃材质与拓扑状态来回切换（随 §4 单提交方案一并消除）。

---

## 3. 覆盖切换、所有权边界与几何/相机一致性核对

### 3.1 四类生命周期事件的所有权流转

| 事件 | 源码路径 | 当前所有权变化与核验结论 |
| --- | --- | --- |
| **区块发布与替换** | `RenderRegionManagerMixin` (`HEAD` 捕获 → `RETURN` 置 `remixGtnh$meshUploaded(buildTime)`) → `ChunkManager.update()` → `TerrainSectionStore.publish()` | 仅当 `TerrainSectionStore` 驻留了 `buildTime == remixGtnh$meshVersion` 且 `opaqueComplete == true` 的资产时，`CeleritasTerrainCoverage.covers` 才允许跳过宿主 Pass 0。**隐藏失步点（`[OWN-TR-01]`）**：当图集重载屏障期（`terrainReload.pending()`）或压力队列拒绝（`TerrainCapturePressure`）发生时，`HEAD` 未写入新 `buildTime`，但 `RETURN`（L87）仍将 `RenderSection` 推进到新 `buildTime`，导致 `coversOpaque`/`coversTranslucent` 立即失配回退宿主，直到后续 `drainRecaptures` 或 `loadRenderers` 重建。 |
| **透明索引重排（`ChunkSortOutput`）** | Angelica `RenderSectionManager.processChunkBuildResults`（字节码证实同时对 `ChunkBuildOutput` 与 `ChunkSortOutput` 调 `setLastBuiltFrame`）；`RenderRegionManagerMixin.java:85-87` 仅对 `ChunkBuildOutput` 更新 `CeleritasSectionVersionMixin` | **设计正确**：纯相机移动引起的透明面重排（`ChunkSortOutput`）不改变 `remixGtnh$meshVersion()`，因此 `coversTranslucent` 保持有效，不会因转动视角频繁失效回退。 |
| **AE2 部件替换与 `TileCableBus ↔ TileCableBusTESR`** | `CeleritasAe2ThreadingMixin` → `DeferredMeshScheduler` → `CeleritasAe2MeshingMixin` → `Ae2ModelCapture.inspectCeleritasCableBus` → `RenderRegionManagerMixin.java:40, 65-66` | 挂载石头/染色玻璃伪装板或 `ME Storage Monitor`（升级为 `TileCableBusTESR`）→ 主线程 `captureDeferred` 检出 `HOST_FALLBACK`（含 `tile.isInvalid()` 或 `sliceTile != liveTile` 保护）→ `ae2Snapshot.coversOpaque(buildTime) == false` → `S0` 的 `opaqueComplete` 翻为 `false` 且总线进 `HOST_CUTOUT` → 整帧退回宿主 Pass 0；拆回合法线缆后新 `buildTime` 恢复 `MACHINE` 与 `opaqueComplete=true`，`WorldEntityCapture.isPresent`（L254-255）同步退役旧 TESR 实例。**过渡窗口（`[OWN-TR-02]`）**：从主线程升级为 `TileCableBusTESR` 到 `DeferredMeshScheduler` 完成 `T1` 重建的 1–2 帧内，旧 `T0` 的静态 `MACHINE` 线缆仍在 RTX，而新 `TileCableBusTESR` 已开始在宿主绘制动态面板；待 `T1` 上传后收敛至宿主独占。 |
| **区块卸载（`isDisposed`）** | `RenderSection.delete()` → `CeleritasTerrainCoverage.covers` 立即忽略或拒绝 → `ChunkManager.update()` 调 `capture.pruneDisposed()` + `sections.pruneDisposed()` → `TerrainAssetRetirementQueue` | 卸载后实例立即移出场景，原生网格在 `framePresented()` 后安全销毁，宿主 GL `DepthGeometry` 同步释放，无残留。 |

### 3.2 何时允许跳过整层宿主颜色 vs 何时必须回退

- **允许跳过整层宿主颜色的条件（需全部满足）**：
  1. **Pass 0（`solid` + `cutout_mipped`）**：视野内所有含几何的可见区块段均满足 `resident.buildTime == remixGtnh$meshVersion`、`!isDisposed()`、`opaqueComplete == true`（无 `HOST_CUTOUT`、无未识别顶点格式、无 AE2 `HOST_FALLBACK` 或缺快照）、图集已就绪且非重载屏障期、无 Iris 光影包且非 SDL_GPU 后端。**但在单提交方案下，跳过宿主颜色仍须保留 Depth-Only Pre-Pass 供早期宿主叠层深度测试**（见 §4.3）。
  2. **Pass 1（`translucent`）**：视野内所有含透明几何的可见区块段均满足 `coversTranslucent == true` **且** 全部段 `assets.translucentFallback() == null`（即视野内不存在任何未接入的工业玻璃、模组流体或染色玻璃伪装板），此时才允许彻底跳过宿主 `TRANSLUCENT` 颜色混合，避免双混污染。
- **必须保留宿主绘制的条件（命中任一即回退）**：
  1. 任意可见段未完成上传、版本失配、`opaqueComplete == false`（含 `HOST_CUTOUT` / AE2 伪装板 / `TileCableBusTESR` / 缺失 AE2 快照 / `host_raster` 禁用清玻璃）→ 必须保留宿主 Pass 0 颜色与深度（理想演进为按段/按回退缓冲只画 `HOST_CUTOUT`）。
  2. 任意可见段 `translucentComplete == false` 或存在 `TRANSLUCENT_FALLBACK` → 必须保留宿主 Pass 1 绘制，且在合成中按像素深度前后严格划分物理透明与回退透明所有权。
  3. 玩家处于水下/岩浆内、开启红蓝立体、多重采样/非标准帧缓冲、或目标帧缓冲状态变化。

### 3.3 宿主与 RTX 的深度、投影、抖动与场景原点一致性核查 (`[OWN-TR-03]`)

1. **投影矩阵与场景原点（一致）**：`WorldCamera`（L42-68）在 Angelica 下直接读取 `GLSMMatrices.getProjectionMatrix()` 与 `getModelViewMatrix()`，`SceneCamera.update`（L40-70）以同一矩阵构建 `rasterProjection = P * V` 与 `CameraInfoParameterizedEXT`（`eye - origin`），区块实例平移 `section - origin`、`GeometryDepthMask` 平移 `section - renderPos`，数学同源无系统性漂移。
2. **偏差点 1 — `GeometryDepthMask` 对 Angelica 机器/树叶遮罩硬编码 Forge 扩张**：
   - **代码位置**：`GeometryDepthMask.java` L25, L63-65（`render` 传 `forgeExpansion = true`）、L108（`renderLeaves` 传 `forgeExpansion = true`）。
   - **影响**：Celeritas 不执行 Forge DisplayList 的 `(position + 8.0) * 1.000001 - 8.0` 扩张，导致 Angelica 下 `machineMask` 与 `leafMask` 与宿主/Celeritas 几何存在 `1e-6` 级缩放偏差（应与 `renderWater`/`renderPhysicalTranslucency` 一致改为传入 `!celeritas`）。
3. **偏差点 2 — RTX 抖动低分辨率深度 vs 宿主无抖动全分辨率深度**：
   - **代码位置**：`TerrainComposite.java` L269-273（`primaryTerrain` 直接把 `remixDepth` 写入主帧缓冲 `gl_FragDepth`）、L353 注释（`Remix jitters its rays for denoising`）。
   - **影响**：启用 DLSS / Ray Reconstruction 时，`remixDepth` 是内部低分辨率（`traceWidth × traceHeight`）且含子像素抖动的深度图；将其直接写入宿主全分辨率帧缓冲后，后续无抖动全分辨率宿主实体、粒子和透明层在做硬件深度测试时会在边缘出现 1 像素深度不一致（通过 §4.3 改为 Host Depth-Only Pre-Pass 可彻底消除）。

### 3.4 多层纹理清单：正常叠层 vs 缺分离/重复提交

| 纹理/模型 | 层构成 | 性质判定 | 当前 Angelica 状态 |
| --- | --- | --- | --- |
| **AE2 `PartCableSmart`** | 底色线缆 + 暗频道条 + 亮频道条（同面 3 层） | **正常有意保留叠层** | `captureAe2=true` 时入 `Layer.MACHINE` → `TerrainFaceLayers.separate`（`1/2048`）**正常分离**；`captureAe2=false` 留在 `CUTOUT` 缺分离 |
| **AE2 `PartInterface`** | 第 3 盒侧面底图 + `PartMonitorSidesStatusLights`（同面 2 层） | **正常有意保留叠层** | `captureAe2=true` 时入 `Layer.MACHINE` → **正常分离** |
| **清玻璃边框（`CLEAR_VOLUME`）** | 单网格 + `useDiffuseLayer=true` 图集 Alpha 边框 | **正常单层材质特征**（非多层几何） | 单提交内与 `CLEAR_CUTOUT` 互斥；但双提交中同帧在 `CLEAR_CUTOUT ↔ CLEAR_VOLUME` 间**翻转提交（`[OWN-DB-05]`）** |
| **水 ↔ 冰 / 玻璃交界** | 相邻不同介质的两个相对外表面 | **正常双介质边界** | `TerrainMediaSnapshot` 经 `TranslucentMediaBoundary.separateMedia` 向各自介质内收 `1/4096` **正常分离** |
| **GT 机器覆盖层（`gt.blockmachines` + `RenderOverlay`）** | 机械底壳 + 面板覆盖 + 发光覆盖（同面 2–3 层） | **正常有意保留叠层，但当前 Angelica 缺分离** | **缺陷（`[OWN-DB-04]`）**：Angelica 下留在 `Layer.CUTOUT`，**跳过 `TerrainFaceLayers.separate`** |
| **原版草方块侧面** | `grass_side` + `grass_side_overlay`（同面 2 层） | **正常有意保留叠层，但当前 Angelica 缺分离** | **缺陷（`[OWN-DB-04]`）**：Angelica 下留在 `Layer.CUTOUT`，**跳过 `TerrainFaceLayers.separate`** |
| **首轮/二轮已捕获实体与 TESR** | 宿主光栅颜色 + RTX 场景几何 | **跨管线重复绘制** | **缺陷（`[OWN-DB-03]`）**：宿主与 RTX 双写；二轮实体在主视角被宿主颜色覆盖 |

---

## 4. `primaryScene` 双提交核对与单提交收敛最小方案 (`[OWN-DS-01]`)

### 4.1 两次正式 RTX 提交的逐项代码追踪

| 维度 | 第 1 次提交（早期主地形） | 第 2 次提交（晚期完整场景） |
| --- | --- | --- |
| **入口链** | `CeleritasTerrainDrawMixin` → `RemixClient.claimPrimaryTerrain` → `RemixSession.claimPrimaryTerrain`（L302-312）→ `RendererFrameCoordinator.renderPrimaryTerrain`（L100-131） | `EntityRendererMixin` (`beforeRenderLast`/`afterForgeHand`/`renderFirstPersonItem`) → `RemixSession.submitCapturedScene(true)` → `RendererFrameCoordinator.submitLateCapturedOpaque`（L197-235） |
| **原生帧状态（`RemixFrameState`）** | `IDLE → SUBMITTED → ACQUIRED`（`api.submit(null)` + `dxvkGetInteropInfo` + `waitForVk`），`try(primaryScope)` 结束立即 `finish(false)` → `IDLE` | 再次 `IDLE → SUBMITTED → ACQUIRED`（`api.submit(null)` + `dxvkGetInteropInfo` + `waitForVk`） |
| **呈现入口（`presentNativeFrame`）** | **必定调用 `api.present(present)`**（`skipVulkanSwapchain=1, interopFlipY=0`）并推进 **`terrain.framePresented()`**（`RendererFrameCoordinator.java:63-64, 134`） | OpenGL 离屏：`finish(false)` 再调 `api.present`（`skipVulkanSwapchain=1`）；Vulkan 原生窗口：`presentWindow` 调 `api.present`（`skipVulkanSwapchain=0, interopFlipY=1`）；**均再次推进 `terrain.framePresented()`** |
| **相机对象（`CameraInfo`）** | `captureCamera(input)` 捕获 `camera` 并 `setupCamera.accept(camera)` | `stageOpaqueCapture` 复用**完全相同的 `camera` 引用**再次 `setupCamera.accept(camera)`（`partialTicks` 与位姿 0 变化；仅 `captureFirstPerson` 额外加 `viewModelInfo`） |
| **提交的场景几何（严重分歧）** | `publishPrimaryTerrain`（`RemixSession.java:384-390`）：<br>1. **调用 `chests.clearWorld(); worldEntities.clearWorld();` 清空全部持久实体/箱子实例**；<br>2. `drawWater=false, drawGlass=false, drawClearGlass=false` → 隐藏水/染色玻璃/冰，**清玻璃翻回 `CLEAR_CUTOUT`** | `publishTerrain(frame, true)` + `publishEntities(frame)`：<br>1. 重新启用 `water`、`glass`、**清玻璃翻为 `CLEAR_VOLUME`**；<br>2. **重新向 RTX 添加全部实体与箱子实例** |

### 4.2 源码可证实的时域影响 vs 需 RTX 5070 实机验证项

- **可从源码直接证实（100% 确定）**：
  1. **原生帧推进速率翻倍**：每个成功接管的 MC 帧执行 **2 次 `api.submit(null)`、2 次 `api.present(present)`、2 次 GL/VK 信号量同步与 2 次 `terrain.framePresented()`**（已由 `PrimarySceneDualSubmitOwnershipTest` 离线复现）。
  2. **持久实体实例连续性被每帧切断**：`RemixSession.java:386-387` 每帧销毁并重建实体与箱子在 RTX 中的实例绑定，破坏 DXVK-Remix 依赖稳定实例 ID 生成跨帧运动矢量（Motion Vectors）的前提。
  3. **零相机运动下的高频场景翻转**：在相同相机位姿下交替提交「无实体/无水/无玻璃/镂空清玻璃」与「有实体/有水/有玻璃/折射清玻璃」，必然在两次提交间扰动 DXVK-Remix 的时域去噪（NRD/RR）与 ReSTIR 光照历史。
  4. **早期无实体阴影底图耦合污染晚期机器像素**：Pass #1 写入主帧缓冲的无实体阴影色作为 `rasterColor`，被 `[OWN-DB-02]` 的 `matchesShape` 混回 Pass #2。
- **需 RTX 5070 实机验证（无法仅由源码量化）**：
  1. NRD / DLSS Ray Reconstruction 在双提交下的实际鬼影、噪点收敛速度与动态实体拖影程度；
  2. `nativePresent=true` + DLSS Frame Generation（2×–6×）在每宿主帧穿插 1 次 `skipVulkanSwapchain=1` present 时的帧步调（frame pacing）与是否诱发多余插帧；
  3. 收敛为单提交后的真实 GPU 帧时间（ms）与显存变化。

### 4.3 收敛到「每宿主帧 1 次正式 RTX 提交」的最小方案

#### 核心问题回答：早期宿主叠层（实体、TESR、粒子、未覆盖宿主透明层）的深度从哪里来？

**答案：来自关闭颜色写入的宿主 Depth-Only Pre-Pass（`glColorMask(false, false, false, false)` + `glDepthMask(true)`），零 RTX 提交！**

- **Angelica 路径**：在 `CeleritasTerrainDrawMixin.remixGtnh$drawTerrain` 确认 `CeleritasTerrainCoverage.covers(...) == true` 后，不再调用 `worldFrame.renderPrimaryTerrain`（彻底移除 Pass #1 `api.submit` / `api.present`），改为临时设置 `glColorMask(false, false, false, false)`（保持 `glDepthMask(true)`、深度测试与 `cutout_mipped` 的 alpha-test 丢弃），执行一次轻量级的 `original.call(manager, matrices, pass, occlusionCamera, camera)`，随后恢复 `glColorMask(true, true, true, true)`。
- **Forge 路径**：同理在 `RenderGlobalMixin.remixGtnh$submitOpaqueLayer` 对 `renderAllRenderLists(0)` 执行一次 `glColorMask(false, false, false, false)` Depth-Only 预通。
- **为什么此方案最小且最优**：
  1. **零新增显存与几何维护**：直接复用 Celeritas 已驻留 GPU 的 VBO/MDI（或 Forge DisplayList），无需为全地形构造 alpha-tested `DepthGeometry`。
  2. **像素级无抖动精确深度**：深度分辨率 100% 等于宿主主帧缓冲且无 DLSS/NRD 子像素抖动，彻底解决 `[OWN-TR-03]` 早期实体/粒子边缘深度撕裂。
  3. **天然兼容清玻璃预览深度**：`cutout_mipped` 预通按原版贴图 alpha-test 自动只写清玻璃边框深度、不写透明内区深度，结束时直接拷贝即为精确的 `terrainPreviewDepth`！
  4. **单次提交完整帧序**：
     - **阶段 1（Pass 0）**：全覆盖 → Depth-Only Pre-Pass 写精确深度 + 拷 `terrainPreviewDepth` + `stageOpaqueCapture`（**不调 `api.submit`，不调 `chests/worldEntities.clearWorld()`**）；未全覆盖 → 正常宿主颜色+深度绘制。
     - **阶段 2（天空 + 实体/TESR + 透明层 + 粒子）**：基于阶段 1 的精确深度正常绘制宿主叠层并捕获当帧实体/TESR；若透明层全覆盖且无 `TRANSLUCENT_FALLBACK`，直接跳过宿主 `TRANSLUCENT` 颜色写入。
     - **阶段 3（帧末唯一 1 次 RTX 提交）**：一次性提交完整地形 + 物理透明（水/染色玻璃/冰/`CLEAR_VOLUME`）+ **连续持久的实体/箱子实例** + 天空光源 → **唯一 1 次 `api.submit(null)`** → 按像素独占所有权合成最终帧 → **唯一 1 次 `api.present(present)`**。

---

## 5. 可复现离线/离屏回归用例

本分支新增 3 个零冲突 JUnit 5 测试类（未改动生产代码与 `build.gradle.kts`）：

1. [AngelicaRenderOwnershipTest.java](src/test/java/com/nvidia/rtxremix/gtnh/client/AngelicaRenderOwnershipTest.java)：
   - 反射校验 `TerrainComposite.FRAGMENT` 中审计出的真实 GLSL 子句；
   - 离屏 2D 像素级复现 **水 → 玻璃**（含岸边 20% `rasterColor` 双重混合检出与内区纯净 RTX 独占对照）、**玻璃 → 水**（折射深度失配 `discard` 暴露宿主双混色）、**清玻璃 → 水**（失败且连带跳过水面分支）、**前景物理透明 + 后台 `TRANSLUCENT_FALLBACK`**（`fallbackDepth < before` 误杀）、**未覆盖宿主透明对照**（完整保留宿主画面）、**暗部 `MACHINE`（AE2/GT）`matchesShape` 72% 阴影洗白** 与 **第二轮 Alpha 实体被 `preserveLaterRaster` 丢弃**。
2. [AngelicaLayerOwnershipTest.java](src/test/java/com/nvidia/rtxremix/gtnh/terrain/AngelicaLayerOwnershipTest.java)：
   - 复用 `f644bfe` `AE2_RUNTIME_QA.md` 的 `S0` 区块坐标，跨 `COMPACT` 与 `VANILLA_LIKE` 核验 `PartCableSmart` 3 层频道条 + `PartInterface` 2 层状态灯分离、同区块水/冰 `1/4096` 介质分离、染色玻璃伪装板与未接入工业玻璃落入 `HOST_CUTOUT` + `TRANSLUCENT_FALLBACK`，并复现 Angelica 下 GT 机器覆盖层留在 `Layer.CUTOUT` 跳过 `TerrainFaceLayers.separate` 的缺口。
3. [PrimarySceneDualSubmitOwnershipTest.java](renderer-core/test/com/nvidia/rtxremix/core/PrimarySceneDualSubmitOwnershipTest.java)：
   - 驱动真实 `RendererFrameCoordinator`、`RemixFrameState`、`ChunkManager`、`RendererScene`、`RemixEntitySubmitter`，复现单个宿主帧触发 **2× `submit`、2× `present`、2× `framePresented()`、同一 `CameraInfo`、每帧清空重建实体及同帧 `CLEAR_CUTOUT ↔ CLEAR_VOLUME` 翻转**；同时验证区块发布、透明索引重排保持版本、AE2 `opaqueComplete=false` 回退与 `isDisposed()` 卸载退役。

复现命令：
```powershell
$env:JAVA_HOME = "C:\Users\PC\AppData\Roaming\PrismLauncher\java\java-runtime-epsilon"
.\gradlew.bat test :renderer-core:test `
  -PgtnhGameDir="F:\prism\290\.minecraft" `
  -PprismLibraries="C:\Users\PC\AppData\Roaming\PrismLauncher\libraries" --no-daemon
```
