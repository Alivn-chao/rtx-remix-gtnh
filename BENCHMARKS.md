# RTX 5070 基准与对照

实例化遮罩对照使用 `-Drtxremix.gtnh.batchShapeDepthDraws=false`，保持静止遮罩复用和其余参数一致。记录移动机位的 `batched depth draws avoided`、P50/P95/P99 及 GPU 时间。离屏构造的 70 个部件缩减至 5 次 GL 绘制，深度逐像素一致。此数据只代表离屏绘制次数。

2026-12-10 的单项开关对照使用同一构建。固定视角和移动路线各比较默认值与 `-Drtxremix.gtnh.reuseShapeDepthMasks=false`，记录 `entity/chest depth mask reuses`、P50/P95/P99 帧时间及显存。验证 RTX 深度回填时单独开启 `-Drtxremix.gtnh.seedRemixDepth=true` 并确保内部深度与输出同分辨率，移动检查箱子、实体、玻璃、水及延迟叠层的遮挡。RTX 3060 离屏结果仅验证 GL 行为，游戏帧时间待记录。

| 对照 | 构建 | GPU 数据 |
| --- | --- | --- |
| A | `27d4b279ccf17868ea27ece0591436015b7ea02e`，现有旧架构 | RTX 5070 初测，记录见下文 |
| B | 初测 `4fbe30c`，Forge 水面修复后复测 `6f3c083`，启用 `-Drtxremix.gtnh.retainedTerrain=true` 与 `-Drtxremix.gtnh.asyncTerrain=true` | RTX 5070 初测和 Forge 复测，记录见下文 |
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

Angelica 所有权迁移的专项对照见 [职责与性能审计的测量方案](ANGELICA_FUNCTION_AUDIT.md#迁移验收与测量)。在覆盖相同的前提下分开测量移除光栅 draw 和进一步移除上传/排序的收益，分别记录 Celeritas arenas 的占用及分配量。

通用实体采集是单独的覆盖实验。记录 `-Drtxremix.gtnh.captureEntities=true`、场景内实体及 TESR、`world entity parts submitted` 和开关前后的阴影与反射，关注移动、卸载、重载和跨原点时的变化。该实验的 RTX 5070 数据待采集。

主场景实验在同一构建上对比原有混合路径与 `primaryScene`。同时记录 `RTX primary terrain frames`、`late raster composites`、`deferred water composites`、呈现后端和场景覆盖。成功接管的宿主帧包含一次地形底图和一次完整场景的 RTX 提交，均计入同一宿主帧的开销。水面与透明场景单独记录差异，待绘制范围一致后再比较帧时间。

### 透明材质测试室

将 [rtx-transparency-room.schematic](tools/fixtures/rtx-transparency-room.schematic) 放进测试实例的 `schematics` 目录，在创造模式的测试存档中用 Schematica 加载并放置方块。将结构的 X 起点对齐到区块边界，便于观察局部 X=15 和 X=16 的异色玻璃接缝。如果摆放工具跳过液体，用水源填满水池，并给 AE2 扩展的石英储罐加入一种能看见的流体。把一台正在工作的 GT 机器放在工业玻璃背后，再放置或引导一个生物分别站到玻璃前后。

从入口面向结构的局部 `+Z`。以下位置用结构左下角作为原点。

| 局部位置 | 场景 | 对照内容 |
| --- | --- | --- |
| Z=5、11 | 普通玻璃、冰、16 色完整方块及 16 色玻璃板 | 颜色、厚度、折射、掠射角反射、资源重载 |
| X=3–16，Z=17–22 | 同色和异色多层、跨区块的相邻玻璃、金属背板 | 吸收叠加、接缝、倒影及玻璃前后的生物 |
| X=15–25，Z=21–28 | 石英地面、染色天窗、萤石灯与玻璃 | 固定昼夜时刻比较自然光和人工光源的透射与阴影 |
| X=29–41，Z=16–27 | 水池、池沿玻璃、水中的染色玻璃 | 低视角观察水前和水后材质，以及靠近水下时的回退 |
| X=43–48，Z=19–25 | 强化玻璃、硼硅玻璃和模组储罐位置 | 机器发光面、流体和尚未接入 RTX 的模型是否正确保留 |

在同一构建及视角下各录一遍 `primaryScene` 和 `primaryScene + physicalGlass`，分别使用 Forge、Celeritas Compact 和 Vanilla-like。先在 RTX 5070 上记录渲染覆盖、阴影与折射，再采集性能。生成器见 [New-TransparencyTestRoom.py](tools/New-TransparencyTestRoom.py)。

使用 Gemini 的 [扩展透明材质验证场景](tools/fixtures/rtx-translucent-validation-suite.schematic) 对照工业玻璃、镂空样品及介质边界。原版和工业区域的预期覆盖见 [交接记录](GEMINI_HANDOFF.md#7-尚未解决与待-rtx-5070-实机验收项)。

Forge 颜色接管实验单独采集 `Tessellator color handoffs` 和 `raster replays` 的增量，并检查接管和回退画面。分别记录单批、不相交的多批以及多个批次相互遮挡的场景。快照、GPU 像素记录、同步覆盖检查和实体重绘均计入实验开销，RTX 5070 数据待采集。

## 2026-11-24 实机初测

使用 RTX 5070（12227 MiB）、NVIDIA 驱动 621.24、GTNH 2.9.0 和 LWJGL3ify 3.0.42。Angelica 组使用 2.2.43 的 Compact 布局，关闭后台限帧。两组都用窗口化 OpenGL 输出、1280×720 输出、853×480 光追、12 区块视距、DLSS Quality、Ray Reconstruction、最大 6 反弹，关闭垂直同步、帧生成和箱子与水面实验。静止测试各采集约 12 秒，移动测 240 个服务端刻，同一存档副本沿北向移动 420 格。机器场景使用同一小型测试室，完整 GT/AE2 工业基地需要另测。

帧时间取客户端渲染结束事件之间的间隔，包含主线程等待。1% low 使用最慢 1% 帧的平均耗时换算。显卡占用和显存为 `nvidia-smi` 约每 3 秒的整卡采样。PresentMon 2.6.0 的 ETW 会话因系统权限未启动，独立 CPU/GPU 每帧耗时仍待采集。

首次 B 使用 `532058c`。Forge 初次上传区块时触发 `NoClassDefFoundError: org/lwjglx/system/MemoryUtil` 并回退到原版渲染。修复后使用 `4fbe30c` 重新采集。原始客户端日志、每帧 CSV、GPU 采样和 PNG 保留在测试机工作区 `.local/renderer-next-qa/matrix-20261124-192925` 与 `.local/renderer-next-qa/matrix-20261124-193910`。

| 运行 | 场景 | FPS | 均值 ms | P95 ms | P99 ms | 1% low FPS | GPU 平均占用 | 峰值显存 MiB |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| A Forge | 河岸 | 90.51 | 11.05 | 20.37 | 25.92 | 35.01 | 80.5% | 5224 |
| A Forge | 快速移动 | 53.05 | 18.85 | 37.31 | 46.43 | 16.44 | 53.8% | 5943 |
| A Forge | 机器测试室 | 109.55 | 9.13 | 18.41 | 21.75 | 41.54 | 76.5% | 5498 |
| B Forge | 河岸 | 102.43 | 9.76 | 19.65 | 24.17 | 39.18 | 88.2% | 6913 |
| B Forge | 快速移动 | 70.20 | 14.24 | 30.02 | 36.43 | 24.28 | 63.0% | 7523 |
| B Forge | 机器测试室 | 148.88 | 6.72 | 15.28 | 18.86 | 47.65 | 97.0% | 7010 |
| A Angelica | 河岸 | 158.69 | 6.30 | 9.45 | 10.73 | 69.44 | 98.0% | 6816 |
| A Angelica | 快速移动 | 99.51 | 10.05 | 17.96 | 24.12 | 27.53 | 76.8% | 7619 |
| A Angelica | 机器测试室 | 194.45 | 5.14 | 7.52 | 9.09 | 87.96 | 96.2% | 7197 |
| B Angelica | 河岸 | 155.21 | 6.44 | 9.44 | 10.52 | 68.57 | 97.3% | 6815 |
| B Angelica | 快速移动 | 115.14 | 8.69 | 16.49 | 24.48 | 29.56 | 86.0% | 7704 |
| B Angelica | 机器测试室 | 207.04 | 4.83 | 7.33 | 8.75 | 89.33 | 97.0% | 7254 |

四轮均完成三场景，并且每场景都报告 `ray-traced terrain visible`。B 均报告 `retained terrain`。Forge 水面覆盖有差异，A 河岸截图与日志确认折射水面，B 河岸保留了原版蓝色水面。Forge 帧时间仅保留为初测记录，修复并复核覆盖后再比较。Angelica 的 A/B 河岸均使用宿主水面，移动终点视角一致。B 移动结束时有 704 个常规待上传区块段（37 MiB）、4 个异步区块段、0 个过载延迟捕获。转到机器场景并预热后队列归零，该采样没有记录移动终点原位置的收敛时间。每行 GPU 指标只有 3–4 个采样，适合判断大致占用范围。

### Forge 水面修复后复测

`6f3c083` 为 Forge 水面深度重放类声明 LWJGL3ify 兼容标记。此前该类调用被重映射至不存在的 `org.lwjglx.opengl.GL45C`，水面回退。修复后相同河岸截图恢复折射，日志确认 `refractive water visible`。机器室保持 4 个面板灯，移动结束画面的近处区块覆盖仍有差异。数据只代表这一轮约 12 秒的采样。

| B Forge 场景 | FPS | 均值 ms | P95 ms | P99 ms | 1% low FPS | GPU 平均占用 | 峰值显存 MiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 河岸 | 110.90 | 9.02 | 19.15 | 22.63 | 39.42 | 97.0% | 5246 |
| 快速移动 | 75.30 | 13.28 | 27.31 | 33.19 | 26.07 | 68.2% | 5932 |
| 机器测试室 | 162.63 | 6.15 | 14.86 | 18.35 | 50.21 | 97.0% | 5487 |

同机位证据为 `renderer-ab-A-forge-terrain.png` 与 `renderer-ab-B-forge-terrain.png`。修复后的原始数据、截图和日志保存在 `.local/renderer-next-qa/matrix-20261124-195257/B-forge`。
