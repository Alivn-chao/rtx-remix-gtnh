# GTNH 2.9.0 AE2 游戏内回归验收手册 (`AE2_RUNTIME_QA.md`)

- **适用基线**：`codex/renderer-next` `fa74919`（`Preserve AE2 coverage across culled draws and stale tiles`）
- **核对环境基准**：本机 `F:\prism\290\.minecraft`
  - AE2：`appliedenergistics2-rv3-beta-1095-GTNH.jar`
  - Angelica：`angelica-2.2.43.jar`（Forge 组通过禁用该 JAR 运行）
  - LWJGL3ify：`3.0.42`（`RemixClient.compatiblePack()` 强制校验）
- **当前实机状态**：**全部游戏内光追画面、计数跳变与实机稳定性均尚未运行，待 RTX 5070 实机按本手册采集并归档**（本文档不含任何伪造实机结果或自动生成存档）。

---

## 1. 模组配置与启动参数核对

### 1.1 AE2 配置（已核对 `F:\prism\290\.minecraft\config\AppliedEnergistics2\AppliedEnergistics2.cfg`）

执行回归前，确认目标测试实例的 `AppliedEnergistics2.cfg` 保持以下关键项：

| 配置项 | 行号（`290` 实例） | 要求值 | 回归意义 |
| --- | ---: | --- | --- |
| `rendering.B:AlphaPass` | 297 | `true` | 使 `BlockCableBus.canRenderInPass(1) == true`，是验证 Forge Pass-1 空绘制不毒化同区块水/冰的前置条件 |
| `networkfeatures.B:Channels` | 202 | `true` | 使 `PartCableSmart` 真实统计并绘制 3 层共面频道条（底色 + 暗条 + 亮条） |
| `facades.B:Facades` / `crafting.B:EnableFacadeCrafting` | — | `true` | 允许放置与测试伪装板回退 |
| `misc.B:Creative` | — | `true` | 允许在创造模式使用自供电控制器 / 创造能源元件 |
| `networkbuses.B:StorageMonitor` / `B:PartConversionMonitor` | — | `true` | 允许放置触发 `TileCableBus -> TileCableBusTESR` 的动态 TESR 部件 |
| `B:highlightWhenSomethingStuckInInterface` | 90 | `true` | （可选加测）`BlockInterface` 堵料时触发 `renderStandardBlockWithColorMultiplier` 红染 |

### 1.2 Angelica 与宿主图形配置（已核对 `F:\prism\290\.minecraft\config\angelica-options.json`）

- **Angelica 顶点格式切换**（字节码实证：`CeleritasWorldRenderer` 读取 `SodiumGameOptions.performance.useCompactVertexFormat`）：
  - **Celeritas Compact**：`config/angelica-options.json` 中 `"performance": { "use_compact_vertex_format": true }`（游戏内：视频设置 → 性能 → `Compact Vertex Format` / `使用压缩顶点格式` / `使用紧凑型顶点格式` 开启）。
  - **Celeritas Vanilla-like**：将 `"use_compact_vertex_format"` 设为 `false`，重启客户端（确保所有区块网格按 `ChunkMeshFormats.VANILLA_LIKE` 重建）。
  - 其余保持 `290` 实例当前值：`always_defer_chunk_updates: true`、`enable_deferred_batching: true`、`translucency_sorting: true`、`use_block_face_culling: true`。
- **通用前置**：
  - 关闭 Iris 光影包（若已开启，`/rtxremix on` 会自动暂停，但 A/B 回归建议直接设为关闭以排除干扰）。
  - **Forge 组**必须关闭游戏内 **Advanced OpenGL**（`gameSettings.advancedOpengl == false`，否则 `RenderGlobalMixin.java:30` 会阻止 `claimPrimaryTerrain`）。
  - 确认 `config/rtxremixgtnh-translucent.properties` **未**将 `minecraft:water` 或 `minecraft:ice` 覆写为 `host_raster`。
  - 关闭红蓝立体显示（`anaglyph = false`）、关闭帧生成（`Frame Generation = Off`）、使用默认 OpenGL 输出、固定渲染距离 `12` 区块。

### 1.3 JVM 启动参数（A/B 对照矩阵）

> **重要**：`RemixAngelicaLoader.java:21-23` 仅在晚期 Mixin 加载期根据 `Boolean.getBoolean("rtxremix.gtnh.captureAe2") && loadedMods.contains("appliedenergistics2")` 决定是否注册 `CeleritasAe2BuildMixin`、`CeleritasAe2MeshingMixin`、`CeleritasAe2ThreadingMixin`。因此 **A 组与 B 组之间必须完整重启客户端**，不可单次运行内切换。

| 组别 | JVM 参数（固定 OpenGL，关闭帧生成） | 说明 |
| --- | --- | --- |
| **A（基线，关闭 AE2 采集）** | `-Drtxremix.gtnh.retainedTerrain=true -Drtxremix.gtnh.asyncTerrain=true -Drtxremix.gtnh.primaryScene=true -Drtxremix.gtnh.physicalGlass=true` | `primaryScene=true` 会自动启用同帧实体/TESR、延迟透明合成及 `wantsCeleritasWater()`；不开启 `captureAe2`，AE2 保持原有路径。可选加 `-Drtxremix.gtnh.startOnJoin=true` 或进档后手动 `/rtxremix on`。 |
| **B（实验，开启 AE2 采集）** | 在 A 基础上**仅追加** `-Drtxremix.gtnh.captureAe2=true` | 启用 Forge Pass-0/Pass-1 AE2 捕获验证与 Angelica 延迟主线程版本快照分流。 |

---

## 2. 创造模式物品清单（基于 `appliedenergistics2-rv3-beta-1095-GTNH.jar` 字节码核对）

以下注册名、metadata（`ItemMultiPart` 公式：`baseDamage + AEColor.ordinal()`，其中 `Fluix/Transparent = 16`）与双语显示名均已从本机 AE2 1095 JAR 核实：

| 回归用途 | 游戏内名称（EN / zh_CN） | 创造标签 / `/give` 命令 | `Ae2ModelCapture` 预期判定 |
| --- | --- | --- | --- |
| 供电与 32 频道源（放视锥外） | `ME Self-Powered Controller` / `ME Self Powered Controller`（或 `ME Controller` + `Creative Energy Cell`） | `Applied Energistics 2`<br>`/give @p appliedenergistics2:tile.BlockCreativeEnergyController 1 0`（备选：`tile.BlockController` + `tile.BlockCreativeEnergyCell`） | `NOT_AE2`（见 §3.1 视锥隔离说明） |
| 智能线缆（3 层频道条） | `ME Smart Cable` (Fluix) / `ME智能线缆`（福鲁伊克斯） | `Applied Energistics 2`<br>`/give @p appliedenergistics2:item.ItemMultiPart 64 56`（`baseDamage 40 + 16`；蓝色对照为 meta `51`） | `NATIVE_CABLE_BUS_PASS0`（Pass 0 进 `MACHINE`，Pass 1 空绘制不毒化透明） |
| 完整方块 ME 接口 | `ME Interface` / `ME接口`（方块） | `Applied Energistics 2`<br>`/give @p appliedenergistics2:tile.BlockInterface 16 0` | `NATIVE_OPAQUE_INTERFACE`（Pass 0 进 `SOLID`） |
| 面板 ME 接口（2 层状态灯） | `ME Interface` / `ME接口`（面板部件） | `Applied Energistics 2`<br>`/give @p appliedenergistics2:item.ItemMultiPart 16 440`（`baseDamage 440`） | `NATIVE_CABLE_BUS_PASS0`（Pass 0 进 `MACHINE`，Pass 1 空绘制） |
| Pass-0 伪装板回退 | `Cable Facade` / `线缆伪装板`（**石头 / 石砖**） | 直接从 `Applied Energistics 2 - Facades` / `应用能源2-伪装板` 标签页取「石头伪装板」（无需手写 NBT） | `HOST_FALLBACK`（仅写 Pass 0 顶点，整块退回 `HOST_CUTOUT`，拉低 `opaqueComplete`） |
| Pass-1 伪装板回退（水/冰混排对照） | `Cable Facade` / `线缆伪装板`（**蓝色染色玻璃**） | 直接从 `Applied Energistics 2 - Facades` / `应用能源2-伪装板` 标签页取「蓝色染色玻璃伪装板」（字节码核实 `FacadePart.renderStatic` 对 `block.canRenderInPass(1)` 调 `renderForPass(1)` 实写 Pass-1 顶点） | `HOST_FALLBACK` + 实际写出 Pass-1 顶点（测试 Forge `translucentSupported = false` 及 Angelica `TRANSLUCENT_FALLBACK`） |
| 动态 TESR 部件回退（`[AN-01]`） | `ME Storage Monitor` / `ME存储监控器`（备选 `ME Conversion Monitor` meta `420`） | `Applied Energistics 2`<br>`/give @p appliedenergistics2:item.ItemMultiPart 4 400`（`AbstractPartMonitor.requireDynamicRender() == true`） | 挂载瞬间升级为 `TileCableBusTESR` → `HOST_FALLBACK`；拆除后降回 `TileCableBus` 恢复原生 |
| 静态不支持部件（可选复核） | `ME Glass Cable` (Fluix) / `ME玻璃线缆` | `Applied Energistics 2`<br>`/give @p appliedenergistics2:item.ItemMultiPart 8 16`（`baseDamage 0 + 16`） | `HOST_FALLBACK` |
| 拆部件 / 转向接口 | `Certus Quartz Wrench` / `赛特斯石英扳手` | `Applied Energistics 2`<br>`/give @p appliedenergistics2:item.ToolCertusQuartzWrench 1 0` | 工具：右键转向 `BlockInterface`；潜行右键无损单拆伪装板/部件 |
| 原版测试方块 | 石英块、石头、水桶、冰 | `/give @p minecraft:quartz_block 64`、`/give @p minecraft:stone 16`、`/give @p minecraft:water_bucket 1`、`/give @p minecraft:ice 16` | 原版标准地形 + 物理水/冰 |

> **操作禁忌**：测试期间**不要在快捷栏放置 AE2 Network Tool（网络工具）且开启 Transparent Facades**——`FacadePart.renderStatic` 在检测到透明伪装模式时会强制所有伪装板进入 Pass 1 以 `0.3` 透明度绘制，会混淆 Step 2（纯 Pass-0 伪装板）与 Step 3（Pass-1 伪装板）的对照。

---

## 3. 最小创造模式测试场搭建（精确区块对齐坐标）

在**干净的平坦超平坦创造存档**中搭建（主世界、附近 12 区块内**无额外水体、冰面或其他模组自定义 ISBRH 机器**，确保 `/rtxremix status` 中的延迟透明计数与 `RTX primary terrain frames` 仅受本测试场控制）。

先固定环境：
```text
/gamerule doDaylightCycle false
/gamerule doWeatherCycle false
/time set 6000
/weather clear
```

### 3.1 区块划分与视锥隔离设计（关键）

字节码核实：AE2 所有 `AEBaseBlock` 子类（含 `BlockController`、`BlockCreativeEnergyController`、`BlockCreativeEnergyCell`）都继承 `getRenderType() -> WorldRender.INSTANCE.getRenderId()`（`> 41`）。在 **Forge** 下，任何可见区块段中出现非 `BlockInterface` / `BlockCableBus` 的自定义 ISBRH 方块都会将整段 `opaqueSupported` 置为 `false`，进而阻止全帧 `claimPrimaryTerrain`。

因此将测试场精确划分为三个相邻区块段（Y 段统一 `Y = 64..79`）：
- **`S_PWR`（供电段，Chunk `(0, -1)`，`X=0..15, Z=-16..-1`）**：放置控制器/电源，位于主相机 `CAM-1` **视锥后方**，持续给 `S0`/`S1` 供电与供频道，同时不污染 Forge 视野内主地形判定。
- **`S0`（主测试段，Chunk `(0, 0)`，`X=0..15, Z=0..15`）**：承载智能线缆、整块/面板接口、同区块水与冰、全遮挡 0 顶点盒、动态回退位。
- **`S1`（跨区块段，Chunk `(1, 0)`，`X=16..31, Z=0..15`）**：承载跨 `X=15|16` 边界的智能线缆与 1 个接口，用于增删重建和卸载验证。

### 3.2 按坐标搭建清单

1. **地台与背景墙（`minecraft:quartz_block`）**
   - 地面：`Y = 64`，铺满 `X = 0..20, Z = 0..14`（可用 `/fill` 或手动快速铺平；若 1.7.10 无原版 `/fill`，创造手动铺 `21×15` 仅需约 1 分钟，或仅铺 `X = 0..20, Z = 5..14` 覆盖所有器件和池体）。
   - 区块边界标记：把 `(15, 64, 13)` 和 `(16, 64, 13)` 换为 `minecraft:stone`（肉眼直接定位 `X=15 | X=16` 区块接缝）。
   - 背墙（可选，便于对比透射与闪烁）：`Z = 14, Y = 65..68, X = 1..19` 竖起一排 `minecraft:quartz_block`。

2. **供电段 `S_PWR`（Chunk `(0, -1)`，相机背后）**
   - `(8, 65, -3)`：放置 **`BlockCreativeEnergyController`**（若用普通组合，则 `(8, 65, -3)` 放 `BlockController` + `(8, 65, -4)` 放 `BlockCreativeEnergyCell`）。
   - `(8, 65, -2)`、`(8, 65, -1)`：放置 **`ME Smart Cable - Fluix`**（meta `56`），将电源与频道引入 `S0`。

3. **主测试段 `S0`：智能线缆 + 整块/面板 ME 接口（全部严格位于 `X=0..15, Z=0..15`）**
   - **引线与主横梁**（全部使用 `ME Smart Cable - Fluix` meta `56`）：
     - 地面引线：`(8, 65, 0)` → `(8, 65, 1)` → … → `(8, 65, 8)`（也可只铺至 `(8, 65, 8)` 后向上接 `(8, 66, 8)`）。
     - 展示横梁（`Y = 66, Z = 8`）：连续放置 **`(6, 66, 8)` 到 `(15, 66, 8)`**（共 10 格，直抵 `S0` 东边界 `X=15`）。
   - **孤立无连接智能线缆对照**：
     - `(4, 66, 8)`：放置 1 根独立悬空（不与任何线缆/方块接触，可先放临时垫块后打掉）的 `ME Smart Cable - Fluix`，验证孤立中心盒 6 面采集。
   - **完整方块 ME 接口（`BlockInterface`，2 个）**：
     - `(6, 65, 8)`：放置全向 `BlockInterface`（接在 `(6, 66, 8)` 下方，消耗第 1 频道）。
     - `(7, 65, 8)`：放置 `BlockInterface`，用**赛特斯石英扳手右键其 `-Z` 面**转为有向接口（箭头朝向相机，消耗第 2 频道）。
   - **面板 ME 接口（`PartInterface`，meta `440`，2 个）**：
     - 分别点击 `(9, 66, 8)` 和 `(10, 66, 8)` 的 **`-Z` 面**（朝向相机一侧）安装 `PartInterface`（消耗第 3、第 4 频道）。
   - **预留动态操作位**（Step 1 保持干净，仅含上述 `ME Smart Cable - Fluix`）：
     - `(11, 66, 8)` `-Z` 面：Step 2/3 用于挂载/拆除伪装板。
     - `(12, 66, 8)` `-Z` 面：Step 4 用于挂载/拆除 `ME Storage Monitor`（动态 TESR）。

4. **主测试段 `S0`：同区块水与冰透明槽（`X = 1..5, Y = 65..66, Z = 10..12`）**
   - 用 `minecraft:quartz_block` 在 `Y = 65` 围出 1 格深水槽外框，使内腔恰好为 **`(2, 65, 11)`、`(3, 65, 11)`、`(4, 65, 11)`**（外框占据 `X=1..5, Z=10`、`X=1..5, Z=12`、`(1, 65, 11)`、`(5, 65, 11)`，槽底为 `Y=64` 石英）。
   - `(2, 65, 11)`、`(3, 65, 11)`：倒入原版**静水**（`minecraft:water`）。
   - `(4, 65, 11)`：放置原版**冰**（`minecraft:ice`，紧贴 `(3, 65, 11)` 水面形成跨介质界面）。
   - `(3, 66, 11)`：在静水正上方额外放 1 块原版**冰**（`minecraft:ice`，保证平视相机下水面与冰块均清晰可见）。

5. **主测试段 `S0`：全遮挡 0 顶点智能线缆盒（验证 Forge `[42f389b-FG-01]`）**
   - `(12, 66, 11)`：放置 1 根 `ME Smart Cable - Fluix`。
   - 用 6 块 `minecraft:stone` 将其 6 个方向完全封死：`(11, 66, 11)`、`(13, 66, 11)`、`(12, 65, 11)`、`(12, 67, 11)`、`(12, 66, 10)`、`(12, 66, 12)`。
   - 该线缆在 Pass 0 输出 0 顶点但 AE2 返回 `drew == true`，用于实证 Forge 不会因此误杀 `S0` 的 `opaqueSupported`。

6. **跨区块段 `S1`（Chunk `(1, 0)`，`X=16..31, Z=0..15`）**
   - `(16, 66, 8)`、`(17, 66, 8)`：放置 `ME Smart Cable - Fluix`，跨越 `X=15 | X=16` 与 `S0` 的 `(15, 66, 8)` 相连。
   - `(17, 65, 8)`：放置 1 个完整方块 `BlockInterface`（消耗第 5 频道）。
   - **此时核对频道灯**：`S0` 干线 `(8, 65, 8) -> (8, 66, 8)` 应亮起 **5 条频道灯**（4 条主白条 + 1 条彩色条），`(15, 66, 8) <-> (16, 66, 8)` 跨区块分支亮起 **1 条频道灯**，且 2 个 `PartInterface` 状态灯均亮起。

搭建完成后立即**保存并备份一份干净存档副本**，后续全部 6 轮（3 后端 × A/B）统一从同一份副本启动。

---

## 4. 固定相机机位（`tp` 坐标）

1.7.10 原版 `/tp` 仅支持坐标，可用飞行模式落位后按 `F3` 将朝向（`Facing / f`）对准正南 `+Z`（`Yaw ≈ 0°`）：

| 机位 | 传送坐标 | 朝向（`F3`） | 视野核验内容 |
| --- | --- | --- | --- |
| **`CAM-1`（总览）** | `/tp @p 9.5 68.0 2.5` | 正南 `+Z`（`Yaw ≈ 0°`, `Pitch ≈ +15°`） | 同时拍到 `S0` 孤立/联网智能线缆、整块/面板 ME 接口、水/冰槽、全遮挡石盒与 `S1` 跨区块段；且 `S_PWR`（`Z < 0`）完全处于视锥后方 |
| **`CAM-2`（近景特写）** | `/tp @p 9.5 66.8 6.2` | 正南 `+Z`（`Yaw ≈ 0°`, `Pitch ≈ +5°`） | 近距离正对 `(8..12, 66, 8)`，专门核验智能线缆 3 层频道条、面板接口 2 层状态灯的共面分离与 `COMPACT` 量化细部（左右微移 0.5 格观察是否闪烁） |
| **`CAM-3`（跨区块接缝）** | `/tp @p 15.5 67.2 4.5` | 正南 `+Z`（`Yaw ≈ 0°`, `Pitch ≈ +10°`） | 居中对准 `X=15 | X=16` 接缝处的 `(15, 66, 8) <-> (16, 66, 8)`，观察增删连接与频道数联动更新 |
| **`CAM-UNLOAD`（卸载复位）** | `/tp @p 300 80 300` | 任意 | 距离测试场 > 18 区块（高于 12 区块视距），停留 5 秒确保 `S0`/`S1` 卸载后再传回 `CAM-1` |

---

## 5. A/B 分步实测流程（每后端跑 A、B 两轮，共 6 轮）

每轮按固定顺序执行：**Forge A → Forge B → Angelica Compact A → Angelica Compact B → Angelica Vanilla-like A → Angelica Vanilla-like B**。每轮进档后执行 `/rtxremix on`，切到 `CAM-1` 等待 `/rtxremix status` 队列归零（`0 queued`, `0 async sections`）后再开始采样。

| 步骤 | 场景操作 | 采样点（截图 + `/rtxremix status` 间隔 2 秒连采两次看增量） | 关键检查目标 |
| --- | --- | --- | --- |
| **Step 1：干净基线** | 保持 §3.2 初始搭建（5 频道亮起，无伪装板/无动态部件） | ① `CAM-1` 截图 + 2 次 status<br>② `CAM-2` 截图 + 微移视角目视 | 频道条 3 层分离无 Z-fighting、面板接口 2 层状态灯无闪烁、整块接口（全向/有向）正常受光、全遮挡盒不拉低 Forge 覆盖、同区块水/冰保持物理折射与透射 |
| **Step 2：Pass-0 石头伪装板回退与恢复** | ① 将**石头伪装板**贴到 `(11, 66, 8)` `-Z` 面<br>② 采样后，用扳手**潜行右键**拆掉该伪装板，等 2 秒复采 | ① 挂载态：`CAM-1` + `CAM-2` + 2 次 status<br>② 拆除恢复态：`CAM-1` + 2 次 status | 挂载时伪装板完整可见（安全落入宿主绘制，不被主地形吞掉）；拆除后新快照恢复 `MACHINE` 接管，无旧伪装板残留或漏入 `MACHINE` |
| **Step 3：Pass-1 染色玻璃伪装板（水/冰混排对照）** | ① 将**蓝色染色玻璃伪装板**贴到 `(11, 66, 8)` `-Z` 面<br>② 采样后，用扳手**潜行右键**拆掉，等 2 秒复采 | ① 挂载态：`CAM-1` + 2 次 status<br>② 拆除恢复态：`CAM-1` + 2 次 status | 核对实际写入 Pass-1 顶点时同区块水/冰的回退行为（重点目视 `[42f389b-FG-02]`：Forge 混排下水/冰池不可出现重绘叠影/重影）；拆除后水/冰立刻恢复物理透明合成 |
| **Step 4：动态 TESR 部件升级与降级（`[AN-01]`）** | ① 在 `(12, 66, 8)` `-Z` 面安装 **`ME Storage Monitor`**（meta `400`）<br>② 采样后，用扳手**潜行右键**拆掉监控器，等 2 秒复采 | ① 挂载态：`CAM-1` + `CAM-2` + 2 次 status<br>② 拆除恢复态：`CAM-1` + `CAM-2` + 2 次 status | `TileCableBus -> TileCableBusTESR` 升级期间无崩溃、无空白缺失（触发 `HOST_FALLBACK` 保宿主渲染）；拆除降级后恢复原生接管，原监控器位置无幽灵残留 |
| **Step 5：跨区块增删连接、清空总线与卸载** | ① 到 `CAM-3`，拆掉 `(16, 66, 8)` → 截图<br>② 重新放回 `(16, 66, 8)` → 截图<br>③ 拆掉 `(10, 66, 8)` 的 `PartInterface` 再拆掉其线缆变为 `EMPTY_BUS`/空气 → 确认无残留后还原<br>④ 传送 `CAM-UNLOAD` 停留 5 秒 → 传回 `CAM-1` 采样 | ① 拆/装跨区块：`CAM-3` 截图 ×2<br>② 拆空复位：`CAM-1` 截图 + status<br>③ 卸载返回：`CAM-1` 截图 + 2 次 status | 跨区块连接臂与频道灯两侧同步更新；移除部件/清空总线后 `retiring meshes` 归零且零残留几何；区块卸载返回后重传并恢复全部覆盖 |
| **Step 6：资源重载（`F3+T`）** | 在 `CAM-1` 按 `F3+T` 等待图集重拼与区块重建结束 | `CAM-1` 截图 + 2 次 status + 检查 `logs/latest.log` | AE2 频道条/接口贴图 UV、同区块水/冰折射及主地形覆盖均完整恢复，日志无 `RTXRemixGTNH` `WARN`/`ERROR` |

---

## 6. 分后端可观察通过条件

### 6.1 Forge（禁用 `angelica-2.2.43.jar`，`Advanced OpenGL = OFF`）

| 核验点 | A 组（无 `captureAe2`）预期基线 | B 组（`captureAe2=true`）通过条件 |
| --- | --- | --- |
| **启动日志** | `RTX Remix detected the Forge terrain hook.` | 同左；且客户端日志无 `RTXRemixGTNH` 的 `WARN`/`ERROR` |
| **Step 1：主地形接管与全遮挡盒（`FG-01`）** | `S0`/`S1` 含 `WorldRender.renderID`，`opaqueSupported = false` → 在 `CAM-1` 下 **`RTX primary terrain frames` 不增长**（退回混合路径） | 在 `CAM-1`（`S_PWR` 在视锥后方）下，即使含 `(12,66,11)` 全遮挡 0 顶点线缆盒，**`RTX primary terrain frames` 逐帧递增**；线缆 3 层频道条与面板接口 2 层状态灯在 `CAM-2` 微移视角无 Z-fighting；有向 `BlockInterface` 贴图朝向与光照正确 |
| **Step 1：同区块水与冰（`AlphaPass=true`）** | Pass-1 `BlockCableBus` 命中 `!standardDraw` 使 `S0` 的 `translucentSupported = false`，水/冰池退回宿主蓝色水面/原版冰 | **`deferred water composites` 与 `stained glass/ice composites` 均逐帧递增**；`CAM-1` 肉眼可见 `S0` 水槽有真实波纹折射、冰块有物理透射，且水/冰接缝无黑边或闪烁 |
| **Step 2：石头伪装板** | 常规宿主显示 | 挂载后 **`RTX primary terrain frames` 停止递增**（`S0` 安全回退宿主），伪装板完整可见无吞块；拆除后 **`RTX primary terrain frames` 恢复递增** |
| **Step 3：染色玻璃伪装板（`FG-02` 重点）** | 常规宿主显示 | 挂载后 `RTX primary terrain frames` 停止递增且 `S0` 透明覆盖安全回退宿主；**目视确认 `S0` 水/冰池无重绘叠影/重影**；拆除后水/冰与主地形均恢复 |
| **Step 4：动态 `StorageMonitor`** | 常规宿主显示 | 挂载后 `RTX primary terrain frames` 停止递增，监控器完整显示；拆除后 `RTX primary terrain frames` 恢复递增，监控器无残影 |
| **Step 5 & 6：跨区块与 `F3+T`** | 常规宿主更新 | 拆/装 `(16, 66, 8)` 两侧连接臂与频道条实时同步；拆空 `(10, 66, 8)` 与卸载返回后零残留；`F3+T` 后主地形与水/冰全部恢复 |

### 6.2 Angelica 2.2.43 — Celeritas `COMPACT`（`use_compact_vertex_format: true`）

| 核验点 | A 组（无 `captureAe2`）预期基线 | B 组（`captureAe2=true`）通过条件 |
| --- | --- | --- |
| **启动与 Mixin 日志** | `RTX Remix detected the Angelica terrain hook.`；**不加载** `CeleritasAe2*Mixin` | 确认 `CeleritasAe2BuildMixin`、`CeleritasAe2MeshingMixin`、`CeleritasAe2ThreadingMixin` 无应用报错（无 Mixin apply error / `ClassNotFoundException` / `RTXRemixGTNH` `WARN`/`ERROR`） |
| **Step 1：共面频道条与状态灯（核心 A/B 差）** | `BlockCableBus` 落入 `Layer.CUTOUT`，未走 `TerrainFaceLayers.separate`，`CAM-2` 近景 **可见 3 层频道条或状态灯共面 Z-fighting 闪烁** | `BlockCableBus` 经主线程延迟绘制附带 `SectionSnapshot(buildTime)` 并切入 `Layer.MACHINE`，**`CAM-2` 近景微移视角彻底消除频道条与状态灯 Z-fighting**；`RTX primary terrain frames` 持续递增；特别核对 `COMPACT` 17-bit UV 与量化坐标下细杆/面板接缝无偏移或撕裂 |
| **Step 1：同区块水与冰** | 水/冰经 `CeleritasTranslucentCapture` 提交 | `deferred water composites` 与 `stained glass/ice composites` 持续递增，`CAM-1` 水槽折射与冰块透射正常，无缺面或黑缝 |
| **Step 2 & 4：石头伪装板 / `StorageMonitor`（`AN-01` & 版本快照）** | A 组无 `ae2Snapshot` 保护，带伪装板/动态部件的线缆可能被无差别当作 `CUTOUT` 接管而出现异常或与宿主冲突 | 挂载石头伪装板或 `StorageMonitor` 后，`ae2Snapshot.coversOpaque(buildTime) == false` 使 **`RTX primary terrain frames` 停止递增**且对应总线进 `HOST_CUTOUT` 保留完整宿主画面；**拆除后 1–2 秒内重建到达，`RTX primary terrain frames` 恢复递增**，且无旧伪装板或旧监控器残影 |
| **Step 3：染色玻璃伪装板** | 染色玻璃伪装板落入 `TRANSLUCENT_FALLBACK` | 挂载后 `RTX primary terrain frames` 停止递增，染色玻璃伪装板由宿主正常显示，同区块水/冰无叠影错乱；拆除后恢复主地形与完整物理透明 |
| **Step 5 & 6：跨区块、卸载与 `F3+T`** | — | 跨 `X=15|16` 增删线缆与频道数变化及时反映；清空总线与 `CAM-UNLOAD` 返回后 `retiring meshes` 归零、无幽灵线缆；`F3+T` 后无死循环重建并恢复覆盖 |

### 6.3 Angelica 2.2.43 — Celeritas `VANILLA_LIKE`（`use_compact_vertex_format: false`）

- 全部 Step 1–6 通过条件与 §6.2 `COMPACT` **完全一致**，并追加两项横向对照：
  1. **同机位画质一致**：与 `COMPACT` B 组 `CAM-1` / `CAM-2` 截图并排对比，确认频道条宽度、面板接口薄盒位置、水/冰边缘折射与光追阴影一致。
  2. **故障隔离用途**：若仅在 `COMPACT` 出现局部细面偏移/贴图裁切而在 `VANILLA_LIKE` 正常，则直接定位为 `TerrainVertexFormat.COMPACT` 坐标/UV 量化边界问题。

---

## 7. `/rtxremix status` 字段核对与局限性（源码实证：`fa74919`）

`/rtxremix status` 实际拼接自 `RemixClient.status()` + `TerrainScene.status()` + `RemixSession.status()` + `RemixSession.graphicsStatus()`（见 `RemixCommand.java:31`、`RemixClient.java:137-144`、`TerrainScene.java:456-470`、`RemixSession.java:1528-1553`）。**当前 `fa74919` 没有单独的 AE2 计数项**，以下是本回归需读取的全部字段及各自局限：

| `/rtxremix status` 精确字段 | 源码含义 | AE2 回归中的判读方式 | 字段局限（**不能**单独证明的内容） |
| --- | --- | --- | --- |
| `retained terrain` / `immediate terrain` | `terrainMeshes.retained()` | 确认持久地形开关生效 | 与 AE2 是否启用无关 |
| `<N> uploaded sections`, `<M> queued (<B> MiB)`, `<K> async sections`, `<D> deferred captures` | `ChunkManager.captureStatus()` | 采样前确认 `queued == 0`、`async sections == 0`、`deferred captures == 0`，避免在重建未落盘时误判覆盖 | 整世界区块段汇总；**无法区分** `S0` 内是 `MACHINE` 还是 `HOST_CUTOUT` |
| `<R> retiring meshes` | `terrainMeshes.retirementCount()` | Step 5 拆除线缆/卸载返回后停留数秒确认归零 | 仅代表网格退役队列清空，**不能保证**某根具体线缆未在错误层残留，仍须 `CAM-1`/`CAM-3` 目视核对 |
| `<S> skipped buffers` | `TerrainScene.rejectedSections` | 应始终保持 `0`（若增长说明出现超 4 MiB 或非 4 顶点对齐的异常缓冲） | **不统计** AE2 正常的 `HOST_FALLBACK` / `HOST_CUTOUT` 回退 |
| `<L> block lights, <I> machine lamps` | `BlockLights.activeCount()` / `indicatorCount()` | 仅作辅助观察 | 首批 AE2 频道条/状态灯**尚未**加入专用 `AtlasMaterials` 自发光规则，且 `BlockController` 在视锥外，因此 **`machine lamps == 0` 属正常，不代表 AE2 未捕获** |
| `<F> submitted frames`, `ray-traced terrain visible` | `compositedFrames` / `composite.matchedTerrain()` | 确认光追合成通路正常工作 | 在混合回退路径下也会增长并显示 `ray-traced terrain visible`，**不能证明**主地形接管或 AE2 走的是 `MACHINE` 层 |
| **`<P> RTX primary terrain frames`** | `RemixSession.primaryTerrainFrames`（仅 `primaryScene=true` 输出） | **核心门控信号**：Step 1 干净态（B 组）须持续递增；Step 2/3/4 挂上伪装板或 `StorageMonitor` 后须**停止递增**；拆除恢复后须**恢复递增** | ① **整帧所有可见区块段的逻辑与（AND）**：只要视锥内夹入任意未支持方块（如把 `BlockController` 误放进视锥，或其他模组机器）就会整帧停涨；<br>② **Angelica A 组**因未加载 `ae2Snapshot`，即使未做 AE2 叠层分离也可能增长；<br>③ 无法替代 `CAM-2` Z-fighting 目视核对 |
| `<W> world entity parts submitted` / `<C> cached TESR parts` / `<T> instanced template parts` / `<B> blended entity parts` | `RemixSession.entityParts` 与 `WorldEntityCapture` 统计（`cached/instanced` 仅在 Angelica 且 `entityParts > 0` 时输出） | Step 4 挂载 `StorageMonitor` 时可顺带记录数值变化 | `AbstractPartMonitor.renderDynamic` 使用显示列表（`dspList`）和直接 GL/物品绘制，可能跳过标准实体/缓存模板采集；**不可将 `cached TESR parts == 0` 判为动态监控器失败** |
| `<S> same-frame scene composites`, `<L> late raster composites` | `sameFrameComposites` / `lateRasterComposites` | 确认 `primaryScene` 延迟合成链路处于活跃状态 | 不区分 AE2 是否参与或是否发生局部宿主回退 |
| **`<W> deferred water composites`**, **`<G> stained glass/ice composites`**, `<CG> clear glass composites` | `deferredWaterFrames` / `deferredGlassFrames` / `clearGlassFrames`（后两项仅 `physicalGlass=true` 输出） | Step 1（B 组）下 `deferred water composites` 与 `stained glass/ice composites` 均须随帧递增 | ① **全视野跨帧累计值**：若 12 区块视距内存在无关水池/冰块，即使 `S0` 透明覆盖失效计数仍会递增（故测试场周围须无多余水/冰）；<br>② 仅表示执行了延迟透明合成，**不能证明**折射观感正确、跨介质无黑缝或 `[42f389b-FG-02]` 无重绘叠影 |

---

## 8. 证据留档与剩余未验证项

### 8.1 建议 Codex 每轮留档结构

每轮（6 轮：`forge-A/B`、`compact-A/B`、`vanilla-A/B`）建议归档以下最小证据包：
1. 固定机位截图：`step1-cam1.png`、`step1-cam2.png`、`step2-facade-on.png`、`step2-facade-off.png`、`step3-stained-facade-on.png`、`step3-stained-facade-off.png`、`step4-monitor-on.png`、`step4-monitor-off.png`、`step5-cross-cut.png`、`step5-cross-restore.png`、`step5-after-unload.png`、`step6-after-reload.png`。
2. 文本记录：各步骤间隔 2 秒的两次 `/rtxremix status` 完整输出、客户端 `logs/latest.log`（确认 Mixin 加载结果及 `RTXRemixGTNH` 零 `WARN`/`ERROR`）、测试实例的 `angelica-options.json` 与 `AppliedEnergistics2.cfg` 摘要。

### 8.2 当前剩余未验证项（全部待 RTX 5070 实机验收）

1. **Mixin 实机加载**：`RemixAngelicaLoader` 在真实 GTNH 2.9.0 + UniMixins + Angelica 2.2.43 + AE2 1095 客户端上启用 `-Drtxremix.gtnh.captureAe2=true` 时，三个 `CeleritasAe2*Mixin` 的实际应用与零告警确认。
2. **叠层视觉观感**：`PartCableSmart` 3 层频道条、`PartInterface` 2 层状态灯及 `BlockInterface`（含可选堵料红染）在 Forge / Compact / Vanilla-like 下是否彻底无 Z-fighting，以及全亮频道灯/状态灯在 RTX 光照下是否需要后续补齐 `AtlasMaterials` 自发光映射。
3. **动态生命周期实机切换**：伪装板与 `ME Storage Monitor` 增删瞬间的帧间过渡、跨区块连接重建、`EMPTY_BUS` 退役、区块卸载返回与 `F3+T` 重载均无幽灵残留或闪烁。
4. **同区块水/冰混排（`[42f389b-FG-02]`）**：Forge 下 `S0` 同区块同时存在水/冰与实际写入 Pass-1 顶点的染色玻璃伪装板时，画面是否完全无重绘叠影。
