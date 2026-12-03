# GTNH 2.9.0 + Angelica 2.2.43 连接玻璃边框验收清单

使用 GTNH 2.9.0、Angelica `2.2.43`（内嵌 Celeritas `2.5.14-GTNH`）、Chisel `2.17.34-GTNH` 和无活动 Iris 光影包的 OpenGL。
布局切换和基础区块重载流程沿用 [不透明 Chisel CTM 验收文档](https://github.com/Alivn-chao/rtx-remix-gtnh/blob/9c541ef4a19ee94181665efc807ebba0977ca7d1/tools/fixtures/CHISEL_CTM_QA.md)。游戏画面和状态均待 RTX 5070 验证。

## 1. 核实样本与代码边界

- **A 组用 `chisel:glass` 元数据 `10` 检查钢框连接。** `chisel-2.17.34-GTNH.jar` 中的 `team.chisel.Features$34` 将 `tile.glass.10.desc` 绑定到 `glass/terrain-glass-steelframe`，随后以 `glass` 注册首个 `BlockCarvableGlass`。该实例默认 `isAlpha=false`，走 Pass 0。
  - JAR 内 `assets/chisel/textures/blocks/glass/` 的 `terrain-glass-steelframe.png` 和 `terrain-glass-steelframe-ctm.png` 的 Alpha 均只有 0 和 255。使用内置贴图，在 `config/chisel.cfg` 启用 `B:connectedTextures=true` 和 `B:glass=true`。用 `/give @p chisel:glass 32 10` 获取。
  - `TranslucentMaterialRegistry` 为此块指定 `ALPHA_BLEND`、`CUSTOM_CTM_HOST_FALLBACK` 和 `HOST_RASTER`，物理透射资格为 false。`CeleritasTranslucentCapture.captureOpaque` 的清玻璃入口处理原版玻璃、玻璃板和 IC2 强化玻璃。Chisel 的 Pass 0 仍可能作为普通图集镂空几何进入 RTX 主地形。本组验收 CTM 选片、钢框和前后遮挡。
- **B 组用 `minecraft:glass` 元数据 `0` 检查物理透射。** 默认规则允许 `PHYSICAL_TRANSLUCENT` 和 `FULL_CUBE`。Pass 0 捕获通过网格、贴图和覆盖检查后可进入 `CLEAR_GLASS`，详见 `CeleritasTranslucentCapture.captureOpaque` 和 `TerrainOptics.glassLayer`。`vanilla:clear_glass` 启用漫反射表层。选片以当前资源包为准，本组验收透射、边框及状态计数。

## 2. 启动开关与分区测试场景

在 JVM 启用 `-Drtxremix.gtnh.primaryScene=true` 和 `-Drtxremix.gtnh.physicalGlass=true`。用 `/rtxremix status` 查看 `clear glass composites`。该项按帧计数，视野外留驻的玻璃也可能影响它。使用两个测试存档，各只放一组玻璃。

1. 放一块独立玻璃，记录完整边框。
2. 搭同材质的 2×2 竖墙，记录内部接缝和外框。A 组可再将墙横跨一个区块边界。
3. 拆掉 2×2 墙的一角，观察区块重建后剩余方块的边框。
4. 在玻璃后方两格放高对比度的不透明方块和一个实体。把另一个不透明方块放在玻璃前方一至两格，遮住部分边框，再让实体经过前缘。
5. 固定机位依次对照 `/rtxremix off`、`/rtxremix on`、`F3+T` 重载，重建结束后再复核。

## 3. 分维度预期（RTX 关 vs RTX 开）

| 维度 | RTX 关（`/rtxremix off` 宿主基线） | RTX 开 · A 组（`chisel:glass@10` 观察组） | RTX 开 · B 组（`minecraft:glass` 物理对照） |
| --- | --- | --- | --- |
| **选片** | A 组单块四边封框、2×2 拼接去内缝、拆邻块即补边；B 组按默认贴图绘制（不假定 CTM）。 | 与宿主一致显示 CTM 拼接选片，拆邻块或 `F3+T` 后无旧拼接格残留（若进 Pass 0 镂空捕获亦应同步刷新）。 | 保持原版贴图选片；不假定默认出现 CTM 拼接。 |
| **透明区域** | 窗格镂空透视后方方块与实体，无灰雾或错位。 | 窗格透明区正常透视后方场景，无纯黑/实心误填充或闪烁；不要求折射变形。 | 呈现物理清玻璃透射与微弱菲涅尔反射，透明区不被图集透明像素染灰/染黑。 |
| **边框** | `steelframe` / 原版边框清晰，无重影与错位。 | `steelframe` 边框随连接状态增减，无双层错位或缺失。 | 漫反射边框叠层清晰贴合表面，无重影、错位或被透明区吞噬。 |
| **RTX 物理透射覆盖** | 宿主光栅基线。 | 仅 A 组留驻时，`clear glass composites` 应保持不变。 | 稳定后记录 `clear glass composites` 的增量和实际画面。计数增长仅表明执行了清玻璃合成，透射与边框效果另看截图。 |
| **前后遮挡 / 重载** | 前方方块与实体遮挡玻璃，后方物体透过窗格可见。 | 前方方块与实体遮挡 A 组边框，后方物体可见；开关与 `F3+T` 后无卡死或旧图集残留。 | 前方方块与实体正确遮挡清玻璃（不被透射覆盖），后方物体可见；开关与 `F3+T` 后恢复物理合成。 |

## 4. 验收记录格（全项待 RTX 5070）

### 4.1 Celeritas Compact

| 检查项 | 选片 | 透明区域 | 边框 | RTX 物理透射覆盖 / 状态 | 结论 |
| --- | --- | --- | --- | --- | --- |
| A 组单块 + 2×2 相邻（RTX 关/开） | 待 RTX 5070 | 待 RTX 5070 | 待 RTX 5070 | 待 RTX 5070（仅观察，不计物理透射） | 待 RTX 5070 |
| A 组拆邻块 + 前后遮挡 + `F3+T` 重载 | 待 RTX 5070 | 待 RTX 5070 | 待 RTX 5070 | 待 RTX 5070 | 待 RTX 5070 |
| B 组单块 + 2×2 + 拆邻块（RTX 关/开） | 待 RTX 5070 | 待 RTX 5070 | 待 RTX 5070 | 待 RTX 5070（核对 `clear glass composites`） | 待 RTX 5070 |
| B 组前后遮挡 + 开关切换 + `F3+T` 重载 | 待 RTX 5070 | 待 RTX 5070 | 待 RTX 5070 | 待 RTX 5070（重载后恢复计数与画面） | 待 RTX 5070 |

### 4.2 Celeritas Vanilla-like

| 检查项 | 选片 | 透明区域 | 边框 | RTX 物理透射覆盖 / 状态 | 结论 |
| --- | --- | --- | --- | --- | --- |
| A 组单块 + 2×2 相邻（RTX 关/开） | 待 RTX 5070 | 待 RTX 5070 | 待 RTX 5070 | 待 RTX 5070（仅观察，不计物理透射） | 待 RTX 5070 |
| A 组拆邻块 + 前后遮挡 + `F3+T` 重载 | 待 RTX 5070 | 待 RTX 5070 | 待 RTX 5070 | 待 RTX 5070 | 待 RTX 5070 |
| B 组单块 + 2×2 + 拆邻块（RTX 关/开） | 待 RTX 5070 | 待 RTX 5070 | 待 RTX 5070 | 待 RTX 5070（核对 `clear glass composites`） | 待 RTX 5070 |
| B 组前后遮挡 + 开关切换 + `F3+T` 重载 | 待 RTX 5070 | 待 RTX 5070 | 待 RTX 5070 | 待 RTX 5070（重载后恢复计数与画面） | 待 RTX 5070 |
