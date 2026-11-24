# 兼容性记录

旧版项目 README 记录了 GTNH 2.9.0、LWJGL3ify 3.0.42、Angelica 2.2.43 及 Windows x64 的验证范围。新分支的初测记录见下文。

| 路径 | 旧版已知范围 | 新架构需要验证 |
| --- | --- | --- |
| Forge | 不透明和镂空区块、树叶、RTX 水面、GT/AE2 机器与部分箱子 | 区块重建、跨区原点偏移、叶片远近切换、水面进入和退出、机器深度 |
| Forge 持久箱子 | 现有 Forge 箱子的盖、锁扣和箱体 | 可单独启用 `-Drtxremix.gtnh.retainedChests=true` 检查开关盖、替换、卸载、坐标原点偏移和资源包重载 |
| Angelica 箱子实验 | 箱子由 Angelica 绘制 | `-Drtxremix.gtnh.angelicaChests=true`。分别设定 `config/angelica-modules.cfg` 中的 `enableTESRChestCache` 为 `true` 和 `false`，重启后检查普通箱、双箱、末影箱的开盖、受光、前景遮挡、资源包重载和维度切换。再用 `-Drtxremix.gtnh.retainedChests=true` 验证持久实例，并确认水晶箱及陈列物品仍由宿主正确渲染。 |
| Angelica/Celeritas | Compact 与 Vanilla-like 网格。不透明与镂空地形进入 RTX，透明层由游戏渲染。 | 两种顶点布局、区块段卸载与复用、Iris 暂停与恢复 |
| Celeritas 原版水面实验 | Angelica 的透明层由游戏渲染 | `-Drtxremix.gtnh.celeritasWater=true`，检查静水、流水、群系、区块边界、贴图重载、玻璃和模组流体遮挡，两种顶点布局分别测试 |
| 原版和模组特殊输入 | 一般实体、手持物、玻璃、模组流体及粒子由游戏渲染 | 遮挡与合成正确，现有覆盖与 A 一致 |
| 世界和窗口 | GL 合成和可选 Vulkan Native Present | 区块卸载、维度切换、退回标题、最小化与恢复、窗口/全屏切换、退出和再次启用。检查共享图像重建期间的呈现 |
| 方块图集重拼 | 图集材质和区块数据重新生成 | 两个后端分别在 `F3+T` 或更换资源包后检查旧纹理坐标消失、原版画面回退及光追重新覆盖已加载区块 |
| 光源生命周期 | 方块灯、机器面板灯和各项天空光照 | 火把位置与亮度、机器面板灯、跨坐标原点、同一天气内的时间推进、日夜交接及无天空维度 |
| 深度合成 | 地形遮挡、箱子和水面匹配 | 尺寸或深度附件变化后恢复；玻璃及实体遮挡水面；多重采样或其他帧缓冲走原版路径 |

使用测试存档副本。发现回归时保留 `/rtxremix status`、日志、配置、相机位置及 A/B 截图。实验开关可单独切换。移除 `-Drtxremix.gtnh.retainedTerrain=true` 并重启可恢复逐帧地形提交。移除 `-Drtxremix.gtnh.asyncTerrain=true` 并重启可恢复在游戏渲染线程解码区块顶点。移除 `-Drtxremix.gtnh.retainedChests=true` 并重启可恢复逐帧提交箱子部件。

## RTX 5070 初测结果

| 路径 | 实机结果 | 证据 |
| --- | --- | --- |
| Forge OpenGL | `6f3c083` 通过地形、河面折射和机器灯检查 | 三场景报告 `retained terrain` 和 `ray-traced terrain visible`，机器测试室报告 4 个面板灯。固定河岸截图恢复折射，日志确认 RTX 水面写入了游戏画面 |
| Angelica Compact OpenGL | `4fbe30c` 通过地形和机器灯启动检查 | 同一三个场景均报告光追地形，机器测试室报告 4 个面板灯。水面实验关时 A/B 均保留宿主水面。移动后仍需记录原位置队列回落 |

环境、场景及原始数据位置见 [实机初测](BENCHMARKS.md#2026-11-24-实机初测)。
