# GT 加热线圈连接纹理和运行发光验收

使用 GTNH 2.9.0、Angelica 2.2.43 和 GregTech 5.09.54.265。分别检查 Celeritas Compact 与 Vanilla-like。以下画面全部待 RTX 5070 验证。

## 测试准备

- 选一台已经能正常跑配方的白铜线圈电力高炉，使用现代线圈外观。从能看见线圈的位置取景，附近布置一面浅色墙，确保可见线圈和墙面之间没有遮挡。
- 启用连接纹理，使用 OpenGL 并停用 Iris 光影包。JVM 添加 `-Drtxremix.gtnh.primaryScene=true`。用 `/rtxremix off` 记录宿主画面，再用 `/rtxremix on` 记录 RTX 画面。两组用同一机位、环境照明和亮度设置。

## 流程和预期

1. 分别在 RTX 关和开的状态下记录停机、运行、同一供电条件下配方完成后停机。每次等客户端线圈外观和区块网格更新后截图。
2. 核对同材质线圈的接缝和外框。运行时，活动前景应贴合底图，边框保持稳定。关闭连接纹理后再做一次停机与运行对照，检查基础贴图及活动前景仍能切换。
3. 分别观察**线圈表面**和**邻墙**。活动前景应随启动点亮、随停机熄灭。邻墙可见的彩光受距离、遮挡和面光源预算影响。分别记录表面亮度和邻墙颜色，计数只用于辅助定位。
4. 恢复连接纹理后，在运行和停机时分别执行 `F3+T`，并离开后重新进入区块。区块留驻恢复后，线圈选片、发光及墙面照明应与当前机器状态一致。重新进入时以客户端显示的实际状态为准。

## 已核实的实现依据

- GregTech 通过 `GTCoilStatus#process` 同步活动元数据，`BlockCasings5#getTextures` 为使用现代外观的活动线圈附加发光前景。白铜的 `litcoil.properties` 用 compact CTM 选片 `10` 和 `11`。[活动状态源码](https://github.com/GTNewHorizons/GT5-Unofficial/blob/bb00f3f1023e20d3cce84cf09abb442d22a3a5a5/src/main/java/gregtech/api/net/GTCoilStatus.java) · [线圈贴图源码](https://github.com/GTNewHorizons/GT5-Unofficial/blob/bb00f3f1023e20d3cce84cf09abb442d22a3a5a5/src/main/java/gregtech/common/blocks/BlockCasings5.java) · [白铜 CTM 规则](https://github.com/GTNewHorizons/GT5-Unofficial/blob/bb00f3f1023e20d3cce84cf09abb442d22a3a5a5/src/main/resources/assets/gregtech/mcpatcher/ctm/coils/cupronickel/litcoil.properties)
- `AtlasMaterials#isLitHeatingCoil` 识别需要发光的活动前景及 CTM 选片。`MachineEmissionTest` 验证基础底图和背景沿用常规材质。动画更新线圈表面自发光，独立面光使用图集加载时取样的颜色。当前 Angelica 基础材质模式保留这条发光路径。[灯光实现记录](../../LIGHT_SOURCES.md)

## 实机记录

| Celeritas 布局 | 检查 | 接缝与叠层 | 线圈表面 | 邻墙彩光 | 结果 |
| --- | --- | --- | --- | --- | --- |
| Compact | CTM 开启，停机 → 运行 → 停机 | 待记录 | 待记录 | 待记录 | 待 RTX 5070 |
| Compact | CTM 关闭，选片和活动前景对照 | 待记录 | 待记录 | 待记录 | 待 RTX 5070 |
| Compact | `F3+T` 和区块重进 | 待记录 | 待记录 | 待记录 | 待 RTX 5070 |
| Vanilla-like | CTM 开启，停机 → 运行 → 停机 | 待记录 | 待记录 | 待记录 | 待 RTX 5070 |
| Vanilla-like | CTM 关闭，选片和活动前景对照 | 待记录 | 待记录 | 待记录 | 待 RTX 5070 |
| Vanilla-like | `F3+T` 和区块重进 | 待记录 | 待记录 | 待记录 | 待 RTX 5070 |
