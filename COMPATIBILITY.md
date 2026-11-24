# 兼容性记录

旧版项目 README 记录了 GTNH 2.9.0、LWJGL3ify 3.0.42、Angelica 2.2.43 及 Windows x64 的验证范围。新分支的以下项目等待 RTX 5070 验证。

| 路径 | 旧版已知范围 | 新架构需要验证 |
| --- | --- | --- |
| Forge | 不透明和镂空区块、树叶、RTX 水面、GT/AE2 机器与部分箱子 | 区块重建、跨区原点偏移、叶片远近切换、水面进入和退出、机器深度 |
| Forge 持久箱子 | 现有 Forge 箱子的盖、锁扣和箱体 | 可单独启用 `-Drtxremix.gtnh.retainedChests=true` 检查开关盖、替换、卸载、坐标原点偏移和资源包重载 |
| Angelica/Celeritas | Compact 与 Vanilla-like 网格。不透明与镂空地形进入 RTX，透明层由游戏渲染。 | 两种顶点布局、区块段卸载与复用、Iris 暂停与恢复 |
| 原版和模组特殊输入 | 一般实体、手持物、玻璃、模组流体及粒子由游戏渲染 | 遮挡与合成正确，现有覆盖与 A 一致 |
| 世界和窗口 | GL 合成和可选 Vulkan Native Present | 区块卸载、维度切换、退回标题、窗口/全屏切换、退出和再次启用 |
| 方块图集重拼 | 图集材质和区块数据重新生成 | 两个后端分别在 `F3+T` 或更换资源包后检查旧纹理坐标消失、原版画面回退及光追重新覆盖已加载区块 |
| 光源生命周期 | 方块灯、机器面板灯和各项天空光照 | 火把位置与亮度、机器面板灯、跨坐标原点、同一天气内的时间推进、日夜交接及无天空维度 |

使用测试存档副本。发现回归时保留 `/rtxremix status`、日志、配置、相机位置及 A/B 截图。实验开关可单独切换。移除 `-Drtxremix.gtnh.retainedTerrain=true` 并重启可恢复逐帧地形提交。移除 `-Drtxremix.gtnh.asyncTerrain=true` 并重启可恢复在游戏渲染线程解码区块顶点。移除 `-Drtxremix.gtnh.retainedChests=true` 并重启可恢复逐帧提交箱子部件。
