# GTNH RTX Remix (`codex/renderer-next`) 交叉代码审查报告

---

## Round 2 专项审查：`5a39ff9` 清玻璃与水/玻璃遮挡路径（可复现风险清单）

审查基准提交：`5a39ff9478aa19140c8d8f12b618fc2170570ded` (`codex/renderer-next`, `Integrate native clear glass into the RTX primary scene`)  
审查范围：`TerrainComposite.java`、`GeometryDepthMask.java`、`TerrainScene.java`、`TerrainAtlas.java`、`RemixSession.java`、`CeleritasTranslucentCapture.java`、`WorldRendererMixin.java`（仅聚焦清玻璃与水/玻璃遮挡路径，工业 Pass 0 覆盖条件已拆分至 `TRANSLUCENT_MATERIALS.md` §5 独立交付）。

### Round 1 发现项在 `5a39ff9` 中的闭环核对

| Round 1 ID | 状态 | `5a39ff9` 代码证据 |
| --- | --- | --- |
| `[R-01]` `disableWater=true` 跳过玻璃延迟采样 | **已修复** | `RemixSession.java:638-639` 已补齐 `|| glassAllowed(game)` |
| `[R-02]` 水与玻璃共享单点失败闸门 | **已修复** | `TerrainScene.java:129-130, 238` 已解耦 `waterUploadFailed` 与 `glassUploadFailed`，失败层分别降级至 `fallback::add` 与 `uploadTranslucentFallback(..., water == null, glass == null)` |
| `[R-03]` 玻璃缺少大气透视 / 折射深度门控 | **部分修复** | `TerrainComposite.java:289, 303` 已补齐 `applyAerialPerspective(...)`；深度门控按协商暂保留严格前景保护，待 RTX 5070 实机观测 `remixDepth` 后调整 |
| `[R-04]` 上传阶段读取实时 `World` + 跨介质分离不足 | **部分遗留** | 升级为下述 `[5a39ff9-CG-05]`（新增的 `CLEAR_GLASS` / `CLEAR_GLASS_PANE` 未做跨介质分离；你已规划在接冰时改为捕获期稳定快照） |
| `[R-05]` `CeleritasTranslucentCapture` 仅查 `getIcon(1, meta)` | **已修复** | `CeleritasTranslucentCapture.java:33-35, 62-63` 已改为 `GlassSprite.sides(...)` 核对 6 面贴图 |
| `[R-06]` 玻璃材质未绑定自发光贴图 | **已修复** | `TerrainAtlas.java:137` 已切换至 `profile.toMaterialInfo(..., pbr.normal(), pbr.emission(), 100f)` |

---

### [5a39ff9-CG-01] 严重：前景不透明方块或实体挡在清玻璃前时，`visibleClearGlass` 失败直接 `discard` 截断整条合成管线
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/client/TerrainComposite.java` L178-L181, L285-L293；`GeometryDepthMask.java` L72-L83
- **代码**：
  ```glsl
  // TerrainComposite.java L285-L293
  if (deferredWater || hasGlass) {
      vec3 physical = texelFetch(waterMask, ivec2(gl_FragCoord.xy), 0).rgb;
      if (hasGlass && physical.g > 1.5) {
          if (!visibleClearGlass(ivec2(gl_FragCoord.xy), physical.r, physical.b, traced)) discard;
          color = vec4(applyAerialPerspective(texture(remixColor, tracedUv).rgb, viewDepth(physical.r)), 1.0);
          gl_FragDepth = texture(terrainDepth, uv).r;
          return;
      }
  }
  ```
- **触发条件**：
  1. 任意前景**实体 / 箱子 / 机器 TESR** 站在清玻璃（`minecraft:glass` 或 `minecraft:glass_pane`）前方；或
  2. 任意前景**不透明墙体 / 柱子 / 地面**遮挡了后方远处某块清玻璃（在视锥内且已绘制到 `waterMask`）。
- **根因与风险**：
  - `GeometryDepthMask.renderPhysicalTranslucency`（L72-L83）在独立清空的深度缓冲中只绘制水（`g=0`）、染色玻璃（`g=1`）和清玻璃（`g=2`），**不包含不透明地形和实体深度**。
  - 因此只要视线穿透前景不透明物/实体后能命中后方清玻璃，`waterMask` 就会记录 `physical.g == 2.0`、`physical.r == distantClearGlassDepth`。
  - 进入 `TerrainComposite.java` L287 后，`visibleClearGlass` 在 L181 判定 `depth > background && viewDepth(depth) - viewDepth(background) > 0.006` 返回 `false`，随后 **L288 直接执行 `discard;` 退出整个片元着色器**，而不是继续落入 L311 之后的常规不透明/实体 RTX 合成流程！
  - **可观察视觉故障**：
    1. **清玻璃前方的实体 / 箱子 / 机器**在后方清玻璃投影轮廓内**完全丢失终帧 RTX 光照**（退回无光追的宿主扁平颜色）。
    2. **清玻璃前方的不透明墙体 / 地面**在后方被遮挡清玻璃的“透视剪影”内跳过终帧合成，停留在无实体阴影、无动态光源、无实体反射的 `primaryTerrain` 预览图上。
- **修复建议**：
  - 将**“被前景遮挡（该像素根本不是清玻璃）”**与**“清玻璃位于最前但未通过安全校验（需回退宿主）”**拆开处理：
    ```glsl
    vec3 physical = texelFetch(waterMask, ivec2(gl_FragCoord.xy), 0).rgb;
    bool clearGlassCandidate = hasGlass && physical.g > 1.5;
    if (clearGlassCandidate) {
        ivec2 pixel = ivec2(gl_FragCoord.xy);
        float bg = texelFetch(beforeLateDepth, pixel, 0).r;
        bool occludedByForeground = !surface(physical.r)
                || (physical.r > bg && viewDepth(physical.r) - viewDepth(bg) > 0.006);
        if (!occludedByForeground) {
            if (!visibleClearGlass(pixel, physical.r, physical.b, traced)) discard;
            color = vec4(applyAerialPerspective(texture(remixColor, tracedUv).rgb, viewDepth(physical.r)), 1.0);
            gl_FragDepth = texture(terrainDepth, uv).r;
            return;
        }
    }
    ```
  - 同时将 L294 的 `deferredWater` 分支加前置保护（`if (deferredWater && physical.g < 1.5)`，并复用上方 `texelFetch` 的 `physical.rg`），防止被前景遮挡后落下的 `physical.g == 2.0` 误入 L298 的染色玻璃分支（`physical.g > 0.5`）。
- **复现方法**：在 `rtx-translucent-validation-suite.schematic` 中站到清玻璃前，让箱子/玩家/木桩位于相机与清玻璃之间，或站在遮挡清玻璃的石墙前让实体在石墙上投射阴影；观察遮挡清玻璃轮廓处是否出现实体变回原版无光追色 / 墙面实体阴影被裁切。

### [5a39ff9-CG-02] 高：清玻璃后方存在实体/机器，或清玻璃后方存在水/染色玻璃且 `remixDepth` 命中折射面时，`visibleClearGlass` 触发回退
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/client/TerrainComposite.java` L194-L197
- **代码**：
  ```glsl
  // An entity may have replaced the preview depth before the first raster checkpoint.
  if (surface(background) && depthMatches(traced, background, 0.0)) return true;
  return background == previewDepth && (depthMatches(traced, depth, 0.0)
          || (background >= 1.0 && traced >= 1.0));
  ```
- **触发条件**：
  1. 任意已采集实体 / 箱子 / 机器位于清玻璃**后方**（`clearGlassDepth < entityDepth < terrainPreviewDepth`）；或
  2. 水或染色玻璃位于清玻璃**后方**（`clearGlassDepth < waterDepth < seabedDepth`）。
- **风险**：
  1. 实体位于清玻璃后方时：`background` (`beforeLateDepth`) 为实体深度，`previewDepth` (`primaryTerrain`) 为更远的背景地形深度，二者必然不等（`background != previewDepth`）。若 RTX `remixDepth` (`traced`) 输出的是前表面清玻璃深度 `depth`（而非穿透后的实体深度 `background`），则 L195 与 L196 **同时返回 `false`**，清玻璃在后方实体剪影内退回宿主 cutout（失去折射/菲涅尔反射）。
  2. 水或染色玻璃位于清玻璃后方时：`background` 与 `previewDepth` 均为海底/后墙深度；若 RTX `remixDepth` 输出的是折射后水面深度 `waterDepth` 或因 IOR=1.50 偏移后的非同像素背景深度，L195 与 L196 同样可能同时返回 `false`。
- **处理建议**：与你在本轮协商的一致——先保留严格前景保护，在 RTX 5070 实机抓取“实体在清玻璃后”与“水在清玻璃后”两场景下的 `remixDepth` 实际值分布后再决定放宽条件（例如确认 `depthMatches(traced, depth, 0.0)` 在 `background < previewDepth` 且实体已采集时是否安全）。
- **复现方法**：在验证大厅中隔着清玻璃观察后方的箱子/生物/水槽。

### [5a39ff9-CG-03] 中：`waterMask` 在同一 `main()` 内混用 `texelFetch` 与 `texture`，且缺 `physical.g < 1.5` 保护
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/client/TerrainComposite.java` L286 vs L295
- **代码**：
  - L286：`vec3 physical = texelFetch(waterMask, ivec2(gl_FragCoord.xy), 0).rgb;`
  - L295：`vec2 physical = texture(waterMask, uv).rg;`
- **触发条件**：修复 `[5a39ff9-CG-01]` 允许被前景遮挡的清玻璃向下落入后，或当 `waterMask` 与目标帧缓冲存在边界 UV 舍入差异时。
- **风险**：
  1. 若清玻璃因被前景遮挡而跳过 L287-L292 落到 L294，L295 读到的仍是 `physical.g == 2.0 > 0.5`，虽多数情况下会被 `visiblePhysicalSurface` 的 `surfaceDepth >= before`（L165）拦下，但当距离差在 `0..0.006` 容差带内时会误把清玻璃当成 Pass 1 染色玻璃执行。
  2. 同一张整像素编码类别 ID（`0.0 / 1.0 / 2.0`）的纹理应统一使用 `texelFetch`，避免 `texture(waterMask, uv)` 在边缘像素产生采样偏移。
- **修复建议**：将 `vec3 physical = texelFetch(waterMask, ivec2(gl_FragCoord.xy), 0).rgb;` 提升到 L285 一次读取，L294 改为 `if (deferredWater && physical.g < 1.5)` 并复用 `physical.rg`。

### [5a39ff9-CG-04] 中：`TerrainAtlas.createGlassMaterial` 在用户启用薄壁配置时抛异常导致整类玻璃永久熔断，且尚未尊重单方块 `host_raster` 配置
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/terrain/TerrainAtlas.java` L133-L136；`WorldRendererMixin.java` L88-L105；`CeleritasTranslucentCapture.java` L33-L40, L58-L71
- **代码**：
  ```java
  var profile = opticalMaterials.profile(id);
  if (profile.materialClass() != MaterialClass.PHYSICAL_TRANSLUCENT) {
      throw new IllegalArgumentException("Captured glass requires a volumetric profile: " + id);
  }
  ```
- **触发条件**：用户在 `config/rtxremixgtnh-translucent.properties` 中设置 `thinWallGlassPanes=true` 或 `profile.vanilla:clear_glass_pane.thinWallThickness=0.0625`，或设置 `rule.minecraft:glass=host_raster`。
- **风险**：
  1. 开启薄壁玻璃板配置后，`profile.materialClass()` 变为 `MaterialClass.THIN_TRANSLUCENT`，`createGlassMaterial` 直接抛出 `IllegalArgumentException`，被 `TerrainScene.upload`（L219 / L231）捕获并永久置位 `glassUploadFailed = true` 或 `clearGlassUploadFailed = true`，整局游戏所有染色玻璃或清玻璃全部熔断。
  2. `createGlassMaterial` 直接按固定 ID 调用 `opticalMaterials.profile(id)`，且捕获层尚未查询 `resolve(block, meta)`，因此用户配置 `rule.minecraft:glass=host_raster` 或 `rule.minecraft:stained_glass@0=host_raster` 当前不生效。
- **修复建议**：
  - 若当前网格（闭合体积玻璃板）不希望使用薄壁模式，建议在 `TerrainAtlas` 记录一次 warning 并安全降级为体积版本（`profile.asThinWall(0f)`，或仅在 `profile.materialClass().isPhysicalTranslucent()` 为 `false` 时抛错），避免用户配置触发整类熔断。
  - 接冰及后续工业玻璃时（与你已确认的方案一致），捕获层通过 `TranslucentMaterialRegistry.resolve(block, meta)` 检查 `BlockMatch.isEligibleForNativeCapture()`，自动尊重按方块的 `host_raster` 回退。

### [5a39ff9-CG-05] 中：`CLEAR_GLASS` / `CLEAR_GLASS_PANE` 缺失跨介质边界分离（清玻璃↔水 / 冰 / 染色玻璃共面）
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/terrain/TerrainScene.java` L358-L361
- **代码**：
  ```java
  if (layer == Layer.STAINED_GLASS) StainedGlassFaces.separateMedia(vertices, count, section, game.theWorld);
  if (layer == Layer.STAINED_GLASS_PANE || (layer == Layer.CLEAR_GLASS_PANE && group == DrawGroup.CLEAR_VOLUME)) {
      count = StainedGlassPaneFaces.removeOverlappingCaps(vertices);
  }
  ```
- **触发条件**：清玻璃直接与水（水族箱玻璃壁）、冰（冰柜/冰窗）或染色玻璃相邻；或清玻璃板直接与染色玻璃板相邻。
- **风险**：
  1. `StainedGlassFaces.separateMedia` 仅在 `layer == Layer.STAINED_GLASS` 运行，且仅判断相邻方块 `== Blocks.stained_glass`。
  2. 因此 `CLEAR_GLASS` ↔ `WATER`、`CLEAR_GLASS` ↔ `ICE`、`CLEAR_GLASS` ↔ `STAINED_GLASS` 的贴合面完全共面，路径追踪器会产生界面 Z-fighting 与介质进出顺序翻转（IOR `1.50` / `1.33` / `1.31` 错乱）。
  3. **注意区分双网格**：`CLEAR_GLASS` 对应的 `DrawGroup.CLEAR_CUTOUT`（用于 `primaryTerrain` 预览与深度对齐）**不应**做 `1/4096` 内收，仅应对 `DrawGroup.CLEAR_VOLUME`（以及 `STAINED_GLASS` / `ICE` / 面板去盖面之后的体积网格）执行跨介质分离。
- **修复建议**：在你接冰建立“区块采集期邻接介质快照”后，将 `STAINED_GLASS`、`ICE` 与 `CLEAR_GLASS`（仅 `group == DrawGroup.CLEAR_VOLUME`）统一接入 `TranslucentMediaBoundary.separateMedia(...)`。

---

## Round 1 历史审查记录（基准提交 `3ecc395`，供溯源）

审查基准提交：`3ecc39590e8fed3ccb0d26d5b463d4c918b209a7` (`codex/renderer-next`)  
审查范围：`RendererScene`、`RendererFrameCoordinator`、`ChunkManager`、`TerrainSectionMeshes`、`RemixMeshStore`、`RemixMaterialStore`、`RemixTextureStore`、`RemixEntitySubmitter`、`RemixSession`、`TerrainScene`、`TerrainAtlas`、`TerrainComposite`、`GeometryDepthMask`、`CeleritasTranslucentCapture`、`StainedGlassFaces`、`StainedGlassPaneFaces`、`WorldRendererMixin`、`TessellatorColorHandoff`、`WorldEntityCapture`。

---

## 高优先级问题（功能缺陷 / 错误回退 / 视觉错误）

### [R-01] `disableWater=true` 时物理玻璃在特定条件下被静默跳过
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/client/RemixSession.java` L615-L618
- **代码**：
  ```java
  if (tessellatorColor == null && !game.gameSettings.anaglyph
          && !lateRasterCheckpointFailed && (chestCaptureReady || entityCaptureReady || waterAllowed(game))) {
      if (worldFrame.deferOpaqueCapture(() -> checkpointLateRaster(game))) return;
  }
  ```
- **触发条件**：开启 `-Drtxremix.gtnh.primaryScene=true -Drtxremix.gtnh.physicalGlass=true -Drtxremix.gtnh.disableWater=true`，且箱子/实体捕获不可用（例如 `entityCaptureFailed` 或关闭实体捕获路径且无箱子捕获）。
- **风险**：条件表达式遗漏了 `glassAllowed(game)`，导致 `deferOpaqueCapture` 不会执行，`worldFrame.hasLateOpaqueCapture()` 为 `false`，进而 `captureDeferredTranslucency` 直接跳过，物理玻璃完全失效且无任何日志警告。
- **修复建议**：将条件改为 `(chestCaptureReady || entityCaptureReady || waterAllowed(game) || glassAllowed(game))`。
- **复现方法**：构造 `RemixSession` / JVM 场景使 `waterAllowed=false, chestCaptureReady=false, entityCaptureReady=false, glassAllowed=true`，观察 `afterEntities` 未进入 `deferOpaqueCapture`。

### [R-02] 玻璃与水共享单点失败闸门：任一上传失败会连带关闭另一方
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/terrain/TerrainScene.java` L125-L129, L202-L218
- **代码**：
  ```java
  public boolean collectTranslucentGeometry(List<TerrainSection.Build> builds, List<DepthGeometry> water,
          List<DepthGeometry> glass, List<DepthGeometry> fallback) {
      return !waterUploadFailed && !glassUploadFailed
              && chunks.collectTranslucentGeometry(builds, water::add, glass::add, fallback::add);
  }
  ```
- **触发条件**：运行期间任一区块的水面网格上传失败 (`waterUploadFailed = true`) 或玻璃网格上传失败 (`glassUploadFailed = true`)。
- **风险**：
  1. 即使 `physicalGlass=false` 时水失败、或玻璃上传失败时水完全正常，`!waterUploadFailed && !glassUploadFailed` 会让 `collectTranslucentGeometry` 永久返回 `false`，把水面和玻璃**一起**踢回宿主渲染。
  2. 更隐蔽的是：若 `glassUploadFailed` 在运行中途变为 `true`，`TerrainScene.upload()` (L211) 会跳过 `uploadLayer(..., GLASS)`，既不上传玻璃网格，也没把那些玻璃四边形放进 `translucentFallback`，导致后续区块的深度遮罩缺失该玻璃区域。
- **修复建议**：将 `waterUploadFailed` 与 `glassUploadFailed` 解耦：当仅 `glassUploadFailed` 时，把 `GLASS` 组四边形降级放入 `translucentFallback` 并在 `RemixSession.glassAllowed` 中返回 `false`，保持水面正常运行；反之亦然。
- **复现方法**：单元测试中模拟一次 `DrawGroup.GLASS` 上传抛异常，随后调用 `collectTranslucentGeometry` 验证水面依然应可正常收集。

### [R-03] 玻璃合成片段着色器缺少大气透视且对折射/斜角像素过于严格
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/client/TerrainComposite.java` L267-L276
- **代码**：
  ```glsl
  if (hasGlass && physical.g > 0.5) {
      float background = texture(opaqueDepth, uv).r;
      if (!depthMatches(traced, nearest, 0.0)
              && !(surface(background) && depthMatches(traced, background, 0.0))
              && !(background >= 1.0 && traced >= 1.0)) discard;
      color = vec4(texture(remixColor, tracedUv).rgb, 1.0);
  }
  ```
- **触发条件**：
  1. 室外远景查看玻璃窗/玻璃建筑（有大气雾密度 `aerialDensity > 0`）。
  2. 以斜视角观察完整染色玻璃块或多层玻璃，主光线经 IOR=1.50 折射偏移后击中深度不同于屏幕直线上 `opaqueDepth(uv)` 的背景物体（例如近处柱子或远处墙面）。
- **风险**：
  1. L273 未调用 `applyAerialPerspective(...)`，而同块内水 (L275) 与不透明地形 (L252/L353) 均应用了大气透视，导致远处玻璃在雾中发亮突兀。
  2. L270-L271 使用 `slope = 0.0` 且仅允许 `traced` 匹配 `nearest` 或屏幕同像素 `background` 深度。当 RTX Remix 在 `remixDepth` 输出折射后的首命中深度、或斜面上存在 DLSS/NRD 亚像素抖动时，像素会直接 `discard`，在玻璃中心出现斑驳的“原版半透明贴片漏出”。
- **修复建议**：
  1. 对玻璃输出应用 `applyAerialPerspective(..., viewDepth(nearest))`。
  2. 玻璃像素的深度验证改用类似水面的下界检查：`surface(traced) && viewDepth(traced) >= viewDepth(nearest) - depthTolerance(viewDepth(nearest))`（或放宽折射背景容差并考虑 `depthSlope`），避免真实折射反而触发回退。
- **复现方法**：在 `rtx-transparency-room.schematic` 中斜看厚染色玻璃块背后错落的柱子/金属板，对比 `traced` 深度与 `opaqueDepth(uv)` 差异。

### [R-04] `StainedGlassFaces.separateMedia` 在上传阶段读取实时 `World`，存在跨帧竞态且遗漏跨介质界面
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/terrain/TerrainScene.java` L331、`StainedGlassFaces.java` L17-L20
- **触发条件**：
  1. 区块在帧 $N$ 捕获并进入待上传/异步队列（`asyncTerrain=true` 时可能延迟数帧上传），期间相邻玻璃被破坏或替换。
  2. 染色玻璃块与水、冰、无色玻璃或工业玻璃直接相邻。
- **风险**：
  1. `TerrainScene.prepareSurface` 在上传时回查 `game.theWorld.getBlock(...)`，读到的是新世界状态而非捕获快照时的邻接状态，可能漏移或误移共享面。
  2. `StainedGlassFaces` 仅检查 `world.getBlock(...) == Blocks.stained_glass`，对“染色玻璃↔水”“染色玻璃↔冰”等不同介质界面不做分离，导致共面 Z-fighting 与介质进出顺序错误。
- **修复建议**：迁移至 `com.nvidia.rtxremix.core.TranslucentMediaBoundary.separateMedia(...)`，覆盖所有物理透明介质，并在捕获时对边界介质编码做轻量快照（或至少在渲染线程捕获阶段采集区块 + 1 格边界的介质 ID）。

### [R-05] `CeleritasTranslucentCapture` 仅核对 `getIcon(1, meta)`，对多面不同贴图的资源包/工业玻璃会整块回退
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/terrain/CeleritasTranslucentCapture.java` L47-L50
- **代码**：
  ```java
  cubes[meta] = new GlassSprite(TerrainScene.Layer.STAINED_GLASS,
          SpriteBounds.of(Blocks.stained_glass.getIcon(1, meta)), null);
  ```
- **触发条件**：用户安装为玻璃顶面/侧面分配不同贴图的资源包，或后续将具有顶/底/侧独立贴图的工业玻璃接入该路径。
- **风险**：侧面 UV 落在该 `SpriteBounds` 之外，触发 `incompleteGlass.set(owner)`，整个方块的 6 个面全部被踢回 `TRANSLUCENT_FALLBACK`。
- **修复建议**：对完整方块采集 `side = 0..5` 去重后的 `SpriteBounds[]` 列表进行匹配；仅当某个面的 UV 不匹配任何已知面贴图（如 CTM 连接纹理或模组覆盖层）时才标记 `incompleteGlass`。

---

## 中优先级问题（架构瓶颈 / 同步开销 / 资源包与光照完整性）

### [R-06] `TerrainAtlas.stainedGlassMaterial()` 未绑定自发光贴图
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/terrain/TerrainAtlas.java` L122-L129
- **触发条件**：资源包通过 LabPBR `_s` 为玻璃提供自发光像素，或未来接入 GTNH 自发光玻璃（如 Infinity/Quark/Hawking/AE2 荧光石英玻璃）。
- **风险**：与 `createMaterial()` (L160) 及 NVIDIA 上游 `BlockTextureManager.java:613-616` 不同，`stainedGlassMaterial()` 未绑定 `pbr.emission()`，自发光信息丢失。
- **修复建议**：接入 `TranslucentMaterialProfile.toMaterialInfo(...)`，按 profile 的 `sampleAtlasEmission` 决定是否绑定 `pbr.emission()`。

### [R-07] `primaryScene` 模式下每帧两次完整 RTX 提交及多张全屏帧缓冲复制
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/client/RemixSession.java` L303, L706、`TerrainComposite.java` L518-L519, L541-L542, L572-L573, L714-L719
- **触发条件**：启用 `-Drtxremix.gtnh.primaryScene=true`（加 `physicalGlass` / `captureFirstPerson`）。
- **风险**：
  1. 单个游戏帧内先执行 `renderPrimaryTerrain` 提交一次 RTX 场景（不透明底图），再在 `beforeRenderLast` 提交第二次 RTX 场景（含实体+水面+玻璃）。两次 `api.submit()` 会让光追器、DLSS 运动矢量与 Ray Reconstruction 时域累积把同一游戏帧视作两帧处理，可能造成时域鬼影、闪烁或半帧率天花板（正如 `ARCHITECTURE.md` L77 提示，需 RTX 5070 重点验证）。
  2. 同一帧内最多触发 7~9 次全分辨率 `glCopyTextureSubImage2D`（`beforeLateColor/Depth`、`beforeWaterColor/Depth`、`afterWaterColor/Depth`、`beforeHandColor/Depth`、`rasterColor`）。在 2560×1440 分辨率下，每帧额外带宽拷贝约 130–170 MB。
- **修复建议**：后续在实机确认覆盖率后，推进单次主场景提交（用统一世界深度替代首轮底图提交），并将无变化阶段的颜色/深度复制合并为按需快照（例如仅在检测到实际有透明区块绘制时才拷贝 `beforeWaterColor`）。

### [R-08] `TessellatorColorHandoff` 每帧存在同步 GPU 回读停顿
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/client/TessellatorColorHandoff.java` L150-L163, L188-L193
- **触发条件**：启用 `-Drtxremix.gtnh.tessellatorRtxColor=true`（非 `primaryScene` 模式）且每帧存在候选 Tessellator 批次。
- **风险**：`glGetNamedBufferSubData(counts, 0, result)` 与 `glGetQueryObjectui(queries[i], GL_QUERY_RESULT)` 在主渲染线程强制等待 GPU 计算着色器与遮挡查询完成，造成完整 CPU-GPU 管线气泡；同时每个候选批次执行 3 次全屏纹理复制。
- **修复建议**：该路径仅作为实验开关保留（默认关闭，且与 `primaryScene` 互斥）。若未来需保留，建议以统一主场景接管替代同步回读验证。

### [R-09] `StainedGlassPaneFaces` 使用精确浮点相等判断边缘坐标
- **文件与位置**：`src/main/java/com/nvidia/rtxremix/gtnh/terrain/StainedGlassPaneFaces.java` L35-L40
- **代码**：
  ```java
  boolean narrowX = minX == x + LOWER_EDGE && maxX == x + UPPER_EDGE;
  boolean narrowZ = minZ == z + LOWER_EDGE && maxZ == z + UPPER_EDGE;
  ```
- **风险评估**：经本次在 `TranslucentGeometryPipelineTest` 对 `FORGE`、`VANILLA_LIKE`、`COMPACT` 三种格式全部 16 种水平连接拓扑自动化验证，`7/16 = 0.4375` 与 `9/16 = 0.5625` 均为 $2^{-4}$ 精确二进制小数，Celeritas COMPACT（1/65536 步进）也能精确还原，**原版玻璃板当前不触发故障**。但若未来扩展到模组玻璃板或任何引入 `1e-5` 浮点微移（例如媒体分离后）的场景，`==` 会静默跳过盖面去重。
- **修复建议**：改用容差比较 `Math.abs(minX - (x + LOWER_EDGE)) <= 1e-4f`，并确保 `removeOverlappingCaps` 始终在 `separateMedia` 之前执行。

### [R-10] `tools/New-TransparencyTestRoom.py` 中 GTNH 强化玻璃元数据有误
- **文件与位置**：`tools/New-TransparencyTestRoom.py` L23, L86
- **问题**：第 23 行映射 `"reinforced": (240, "gregtech:gt.blockglass1")`，第 86 行放置默认 `meta=0`。经 GTNH 2.9.0 `gregtech-5.09.54.265.jar` 的 `BlockGlass1.class` 字节码确认：
  - `meta=0` 为 `GlassPHResistant`（耐化学腐蚀玻璃）
  - `meta=6` 为 `Spinmatron_Chamber_Grate`（非玻璃格栅）
  - `meta=10` 才是 `ReinforcedGlass`（强化玻璃）
- **修复建议**：在测试室或验证大厅中将强化玻璃标注为 `meta=10`（同时保留 `meta=0` 作为耐化学玻璃、`meta=6` 作为负向对照）。已在 `tools/New-TranslucentValidationSuite.py` 中完整补齐。

---

## 经审查确认表现良好的设计（无缺陷）

- **纹理/材质/网格依赖释放顺序**：`RendererScene` + `RemixMeshStore` + `RemixMaterialStore` + `RemixTextureStore` 严格执行“实例 → 网格 → 材质 → 纹理”引用计数与延迟退役（16 mesh/帧上限、128 MiB 背压），有效防止了原生悬空句柄与显存泄漏。
- **`RemixFrameState` 单在途帧约束**：提交或呈现报错时立即进入 `FAILED` 态，避免重复提交或重复信号量等待。
- **`CeleritasTranslucentCapture` 整块完整性回退**：通过 `1 + (x | y << 4 | z << 8)` 索引 `BitSet`，避免索引 0 越界，并在单面无法识别时整块回退，防止产生开口折射体积。
- **`TerrainReloadBarrier` 与资源重载顺序**：图集重拼先结束在途帧、清理实体和地形资产，待 `loadRenderers()` 完成后再恢复捕获，消除了旧 UV 污染新图集的问题。
