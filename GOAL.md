# GTNH RTX Remix 渲染架构升级

将 NVIDIA RTX Remix 公共渲染策略接入 Minecraft 1.7.10 和 GTNH 2.9.0，逐步迁移场景、帧调度、区块构建及运行时资源管理。以 `codex/gtnh-rtx-remix` 为基准，在 `codex/renderer-next` 分批实现和验证。

核心模块、场景生命周期、帧调度、区块驻留、资源管理和相机已完成初步迁移。自 2026-11-26 起，优先将通用实体、TESR 和透明几何接入同一个 RTX 场景，再逐步建立由 RTX Remix 主导三维场景颜色及深度的路径。已覆盖对象先验证光照、遮挡与兼容回退，再减少其原版颜色绘制。保留 GUI、HUD 和特殊绘制所需的宿主路径，并继续支持 Vulkan Native Present、DLSS、Ray Reconstruction 和 Frame Generation。仅在场景采集或主渲染路径需要时改动现有核心。画质对照和专项性能分析排在主要覆盖及主渲染路径稳定之后。

各阶段编译并运行适用的 CPU 测试。GPU 渲染、旧版基准及实机对照统一在 RTX 5070 测试机完成。

验收需要新分支可编译，Forge 和 Angelica/Celeritas 可进入 GTNH 测试场景，资源包重载、区块卸载、维度切换与窗口切换均通过验证。新旧版本使用同一复制存档、相机路线、渲染配置和硬件，保留相同场景覆盖，关闭帧生成。发布前记录相同场景的截图和帧时间数据。
