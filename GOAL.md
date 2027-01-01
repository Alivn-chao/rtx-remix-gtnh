# GTNH RTX Remix 渲染架构升级

将 NVIDIA RTX Remix 公共渲染策略接入 Minecraft 1.7.10 和 GTNH 2.9.0，逐步迁移场景、帧调度、区块构建及运行时资源管理。以 `codex/gtnh-rtx-remix` 为基准，在 `codex/renderer-next` 分批实现和验证。

开发和审查遵循 [Upstream First 规范](AGENTS.md)。[上游源码映射和差异审计](UPSTREAM_MAPPING.md) 提供复用依据、适配边界和回归参考。

长期目标是让 RTX Remix 主导完整三维场景，Forge 与 Angelica/Celeritas 共享场景提交。保留 Angelica 选定的材质和连接纹理，保留 GUI、HUD、特殊效果及未覆盖对象的宿主绘制，继续支持 Vulkan Native Present、DLSS、Ray Reconstruction 和 Frame Generation。透明材质、工业玻璃、模组流体和复杂实体的覆盖工作继续保留。

## 当前第一优先级（P0）｜画质与帧时间

**当前集成基线为 `codex/gtnh-rtx-remix`。** 原始对照基线为 `0211d10`，本轮开发起点为 `f284b9a`。按 1 → 2 → 3 逐项实施、独立提交和对照。保留各项实机验收，只有离线结果时不更改默认质量或接管条件。

**目标**　在桌面 RTX 5070、2560×1440、DLSS 质量、RR 开启、关闭帧生成时，争取大型基地 50–60 FPS，向稳定 16.67 ms 靠近。优先降低 P95/P99 卡顿，同时保留彩色照明、透明折射、反射、阴影和动态机器细节。目标尚未验收。

### 1. 光源可达性与能量筛选

- [x] 已接入灯源总数、合并后数量、预算淘汰和切换次数统计。复用 NVIDIA [ChunkManager.draw](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/9ead8c2/renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/ChunkManager.java)、同目录 `TerrainState.ensureReachabilityOnce` 与 `TerrainLight.shouldDraw/thresholdFor`。区段连通性、有效距离和迟滞通过 `-Drtxremix.gtnh.reachableLights=true` 启用。新增跨单个区段接缝的密室判定，超过两个区段且无法证明封闭时保留灯光。
- [x] 在可达性实验中，普通预算面灯按发光矩形最近点校准远近筛选，共面合并保持总功率。仅连通一个区段面的候选才检查相应邻区。
- [x] 保留共面灯合并和区域配额。实测区段更新、开门、拆墙和跨区块时刷新可达性。遇到玻璃、水、未加载邻区或不确定的连接时保守保留。仅筛选灯光，不按相机视锥删除反射或阴影几何。 已在隔离机房测试木门两种状态、拆墙、重新封墙、跨区块往返、玻璃天窗和水隔断。缺失或实心起点的镜头返回已做 JVM 回归。 见 [实测记录](BENCHMARKS.md)。
- [x] 已实现普通灯区段功率预筛。用 skippedBySection 观察跳过逐灯检查的数量，保留近灯与合并面灯边缘。
- [ ] **验收**　同为 128 灯预算，对照多层封闭机房、连通走廊、玻璃隔墙、彩灯和工作线圈。往返移动检查近灯丢失、开关跳变、漏光与墙面色彩，比较候选数及帧时间。若筛选未生效或画质退化，保留旧选择策略。

### 2. Runtime 光追采样与执行模式

- [x] 核对 [官方配置](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/106a11a/packaging/rtx.conf)、配对 Runtime `2555bbc3`、C API `0.19.0`、JNI 和 Java facade。状态命令区分运行时解析值、实际主深度尺寸、显式覆盖项与公开上游的稀疏采样率推算。补充延迟配置与同分辨率的超分切换处理。
- [ ] 用实机证据确认 GPU 常驻场景、稀疏采样和 RTXDI 复用是否生效。旧配置的未激活像素复用项在公开 Runtime 已删除，配对 DLL 的缺失读值保留为未知。
- [x] 以当前桌面 5070 G-buffer RGS 选择为起点，逐项比较稀疏采样质量、直接光复用、间接光缓存和反弹策略。只测配对版本支持的选项，需要重启的选项分进程对照。保留用户手动配置及其他显卡默认策略。 在 RGS/CS/Trace Ray 下完成稀疏质量、RTXDI 空间样本、SHaRC 薄物体查询和最少反弹的单项 A/B/B/A，32 段共 5,888 个间隔，维持原默认值。 见 [实测记录](BENCHMARKS.md)。
- [ ] **验收**　机器房、森林转头、夜间树叶、玻璃与水面分别检查噪点、拖影、边缘闪烁、彩色透射和暗部细节。先比较同画质方案，降低分辨率、反弹数或灯数的结果另列。仅在重复测量有收益且画质通过时调整默认值。

### 3. 扩大 RTX 整帧直出

- [x] 对照 [WorldRendererMixin](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/106a11a/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java) 与 `RemixRenderer` 的实体分派及提交顺序。`RemixSession.tryAngelicaPass0`、后期合成及 FramePathStats 已区分提前、后期、深度和全彩回退，GPU 结果延迟抽样。另计只有宿主透明层时的区域直出，实际基地占比待实机核对。
- [x] 沿用默认关闭的 `-Drtxremix.gtnh.mixedOpticsRegions=true`，在透明层全部为已验证的宿主材质时允许未受影响的不透明区域直出。保留完整宿主透明绘制。缺少物理遮罩、版本不一致、未知或额外绘制继续回退。
- [x] 静止视角中机器区段不变，仅模型局部运动时，按新旧覆盖区域更新深度并重画潜在遮挡物。已离屏核对逐像素深度与实际图元数，实机占比待测。
- [x] 纯水深度复用和第一人称手部检查点复用已在独立分支完成。前者保留玻璃和未知材质回退，后者只复用通过检查的区域，10 张同帧对照 RGB 一致。两项默认关闭，尚不能据此判定全帧目标已达成。
- [x] 5070 隔离机房验证 pass0HiddenHand 的安全拦截。F1 切换前后，手部与玩家投影各阻止 396 帧提前提交，792 帧均完成同帧合成。见 [实测记录](BENCHMARKS.md)。
- [x] 补齐隐藏手部时的玩家投影提前采集与提交核对。实验需同时开启 `-Drtxremix.gtnh.pass0HiddenHand=true` 和 `-Drtxremix.gtnh.pass0PlayerShadow=true`，默认仍保留玩家投影和常规提交顺序。
- [x] 5070 隔离机房完成玩家投影提前采集、可见手部检查点与最终分块颜色复制的定向验证。最后一轮 600 帧可见手部没有整幅最终颜色复制，另 200 帧隐藏手部完成提前提交和投影采集。分块实验仍关闭，帧时间收益待复测。
- [x] 单次纯水透明层另有镂空玻璃时，使用单独玻璃遮罩和已有水深。需同时开启 `reuseWaterPassDepth` 与 `reuseWaterWithClearGlass`。5070 的静止、转头和告示牌三段共 300 帧命中，详见 [实测记录](BENCHMARKS.md)。
- [ ] 用 5070 补齐关闭玩家投影的同机位对照，检查装备、皮肤重载、视野外对象与 GPU 回退。另测透明层纯玻璃深度复用（默认关闭），与水加镂空玻璃分开记录。
- [ ] 从已覆盖的机器房开始，逐一加入箱子、实体、玻璃、水、未支持 TESR 和 DH。优先处理最常触发整层回退的组合。只有同帧几何、材质、颜色和深度都已确认覆盖时才跳过对应宿主绘制。保留 GPU 判断、异常回退及 HUD，不直接删除 `TerrainComposite` 或 `GeometryDepthMask`。
- [x] **RTX 5070 离屏复测**　同一 FBO 在 17×17 → 33×33 → 49×17 → 17×17 间切换，重建合成器后单轴变化至 52×38。检查整幅输出、独立读写绑定、附件、视口与裁剪恢复。含 mixedOpticsRegions=true、borrowHostDepth=false 及另六组配置，详见 [BENCHMARKS.md](BENCHMARKS.md)。
- [x] RTX 5070 独立验证游戏内窗口缩放、资源重载及后续重新接管。开启 DH 64 区块，三次调整窗口与一次重载后 5 段共 660 帧均完成同帧合成。见 [验收记录](BENCHMARKS.md)。
- [ ] AMD 25.8.1 已通过五组离屏配置，仍需核对是否同一故障驱动。冷启动和窗口缩放、重载后首次接管另验。
- [ ] **验收**　对照原始 RTX 输出与最终画面，检查遮挡、透明重复混合、轮廓、反射和未支持对象。模拟提交失败及资源重载，确认宿主恢复、随后可重新接管。记录减少的颜色批次、深度重放、全屏复制和实际帧时间。

上轮计时期间另有游戏在后台运行。先在无竞争负载下复测玻璃水面手部分区，暂不据该组 P95/P99 调整默认值。

### RTX 5070 共用验收流程

1. 先复现 [BENCHMARKS.md](BENCHMARKS.md) 的 606 台打粉机压力场景。旧数据来自 `1badee0`、2560×1361、12 区块、3 跳、128 灯、DH 关闭，固定机位 P50/P95/P99 为 21.76/25.47/30.49 ms。新基线须重测。合成绘制中位 0.72 ms，Native Present 包含等待，两者不可相加。
2. 使用存档副本、相同机位、天气与转头路线。预热并等上传队列清空后，按 A/B/B/A 交替比较，计时和截图分轮。复用现有脚本，参考 NVIDIA `BenchmarkController`。记录平均 FPS、P50/P95/P99、显存、GPU 负载和实际渲染路径。再单独测 2560×1440 真实基地与 DH 关闭/64 区块对照。
3. 每项先编译并运行相关 JVM 和离屏回归，再做实机对照。更新 [PROGRESS.md](PROGRESS.md)、[BENCHMARKS.md](BENCHMARKS.md)、[COMPATIBILITY.md](COMPATIBILITY.md)、[ARCHITECTURE.md](ARCHITECTURE.md) 和 [UPSTREAM_MAPPING.md](UPSTREAM_MAPPING.md)。未测项明确留待验证，缺少可重复收益时不宣称提速。

本轮上游基准为 NVIDIA Minecraft `9ead8c2b959d5f12287f2120dc237d29a19b179f`。公开 dxvk-remix `a437ee8c763e95442150ef28d39077a7bd6b866a` 仅供源码对照，接口以实际发行配对为准。

## 后续优先级

- **P1**　动态 LabPBR 通道同步、实体及 TESR 持久化与视野外补充、植被镂空与远景稳定性。
- **P2**　玻璃、水、原油等多介质交互，DH 远景分级与通用 RTX 粒子。
- **P3**　评估动态分辨率与自适应画质，先确认 Runtime 支持及切换时的时域稳定性。

## 长期发布验收

验收需要新分支可编译，Forge 和 Angelica/Celeritas 可进入 GTNH 测试场景，资源包重载、区块卸载、维度切换与窗口切换均通过验证。新旧版本使用同一复制存档、相机路线、渲染配置和硬件，保留相同场景覆盖，关闭帧生成。发布前记录相同场景的截图和帧时间数据。

## NVIDIA 高版本剩余移植项

以下为自 NVIDIA `40584e2` 起跟踪的移植清单，执行顺序以上方优先级为准。[源码对照](UPSTREAM_MAPPING.md)

- [x] 核查远景紫纹是否与 NVIDIA #114 同因。GTNH 2.9.0 测试包实际颜色图集有 24,224 个精灵，未发现成对混入的 LabPBR 伴随贴图。图集离线降采样复现普通邻接贴图向石头串色。[图集审计](UPSTREAM_MAPPING.md#远景紫纹与颜色图集)
- [ ] 同一机位对照未经宿主合成的 RTX 颜色与最终画面，核对图集 mip 串色在远景紫纹中的实际贡献，再选图集采样修复。 已完成 RTX 5070 同机位测试和石头隔离验证。同场景的远处红线已定位为 GregTech 红色花岗岩。原 RTX 3060 Laptop 场景的紫纹仍待复现。
- [ ] 扩大整场景 RTX 直出。先验证 Angelica Pass 0 遇到水、玻璃和箱子时的回退与恢复，再测量同机位帧时间，按验证结果扩大接管范围。
- [ ] 接入通用 RTX 粒子渲染，优先覆盖烟雾、火焰和破坏粒子，再适配流水泡沫与水雾。
- [ ] 扩大实体和方块实体覆盖。补齐视锥外的阴影及反射贡献，验证第一人称手和手持物可独立输出颜色。
- [ ] 移植可随群系、洞穴及地图自定义区域混合的光照配置和重载流程，接入已有雨雪和水下状态。
- [ ] 适配 1.7.10 的末地传送门表面绘制。
- [ ] 评估镜头路线录制与回放、固定截图机位和可调方向的铜灯。优先用可复现的机位辅助渲染回归。
- [ ] 水面与水下移植完成实机验收。原生波纹法线生成随匹配的 JNI 版本评估；当前发行的 DDS 动画法线图已接入。
