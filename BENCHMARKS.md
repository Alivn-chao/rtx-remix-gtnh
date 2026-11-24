# RTX 5070 基准与对照

| 对照 | 构建 | GPU 数据 |
| --- | --- | --- |
| A | `27d4b279ccf17868ea27ece0591436015b7ea02e`，现有旧架构 | 待 RTX 5070 采集 |
| B | `codex/renderer-next`，启用 `-Drtxremix.gtnh.retainedTerrain=true` 与 `-Drtxremix.gtnh.asyncTerrain=true` | 待 RTX 5070 采集 |
| C | 新架构，主要功能迁移后 | 待实现 |
| D | 新架构，专项优化后 | 待实现 |
| E | NVIDIA 1.21.1 参考 | 待建立近似场景 |

先跑 A 再跑 B。每种构建分别测 Forge 和 Angelica/Celeritas，后端在同组 A/B 内固定。记录 GTNH 和模组版本、驱动、呈现后端、窗口模式、输出与内部渲染分辨率、渲染距离、DLSS/RR、材质包及光追设置。关闭帧生成，确认 `/rtxremix status` 显示光追地形匹配和预期提交方式。使用相同的存档副本、相机位置、运动路线、天气、时间及预热时长。

| 场景 | 固定条件 | 采集内容 |
| --- | --- | --- |
| 静止地形 | 相同视角和视野内区域，等待附近区块上传完成 | FPS、平均/P95/P99 帧时间、1% low、CPU/GPU 帧耗时、显存、截图 |
| 快速移动 | 同一路线、速度、方向与记录时长 | 同上，另标记区块加载及原点偏移时的卡顿 |
| 工业基地 | 同一 GT/AE2 基地副本、相机路径、机器运行状态 | 同上，另记录动态发光、透明层、TESR 和复杂模型覆盖 |

随结果保存自动化工具版本、原始帧时间文件和对应截图。画面覆盖存在差异时记录缺失对象及位置，等覆盖一致后再比较架构收益。NVIDIA 参考的 Minecraft 版本、场景和模组负载单独记录。

快速移动或传送后若 `/rtxremix status` 出现 `deferred captures`，记录移动结束后的队列回落以及这些区块恢复光追覆盖的情况。Forge 和 Angelica/Celeritas 分别记录。

表中的 B 保持 Celeritas 水面实验关闭，以便与 A 对照。单独验证 Celeritas 水面时，记录 `-Drtxremix.gtnh.celeritasWater=true` 及覆盖差异，并在同一视角包含前景玻璃或其他模组流体。
