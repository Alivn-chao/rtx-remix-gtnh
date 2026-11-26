# GTNH RTX Remix 渲染架构升级

将 NVIDIA RTX Remix 公共渲染策略接入 Minecraft 1.7.10 和 GTNH 2.9.0，逐步迁移场景、帧调度、区块构建及运行时资源管理。以 `codex/gtnh-rtx-remix` 为基准，在 `codex/renderer-next` 分批实现和验证。

核心模块、场景生命周期、帧调度、区块驻留、资源管理和相机已完成初步迁移。当前优先建立 RTX Remix 主渲染路径，由公共核心根据已发布场景和宿主渲染状态接管整层或整类对象，并负责三维颜色与深度。Forge 和 Angelica 共享提交逻辑，兼容路径保留混合合成。继续恢复同帧 RTX 水面并覆盖透明层、通用 TESR、第一人称手持物、掉落物、动态模型以及 GregTech 与 AE2 复杂场景。保留 GUI、HUD、特殊效果及未支持场景的宿主绘制，并继续支持 Vulkan Native Present、DLSS、Ray Reconstruction 和 Frame Generation。画质对照和专项性能分析排在主要覆盖及主渲染路径稳定之后。

当前先完成主要架构迁移，各阶段编译并运行适用的 CPU 测试。GPU 渲染、旧版基准及实机对照排到后续，在 RTX 5070 测试机完成。扩大 RTX 对宿主颜色的替代范围以及调整默认路径，以实机场景覆盖和兼容结果为依据。

验收需要新分支可编译，Forge 和 Angelica/Celeritas 可进入 GTNH 测试场景，资源包重载、区块卸载、维度切换与窗口切换均通过验证。新旧版本使用同一复制存档、相机路线、渲染配置和硬件，保留相同场景覆盖，关闭帧生成。发布前记录相同场景的截图和帧时间数据。
