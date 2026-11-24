# 开发进度

## 2026-11-24

- 校对旧版基准提交、NVIDIA `main`、发行 Java/JNI 与 Runtime 版本。保留 `codex/gtnh-rtx-remix`，新增 `codex/renderer-next`。
- 加入可选的持久地形实例路径，接入 Forge 与 Angelica/Celeritas 共用的实际地形提交。默认使用旧版逐帧路径。
- RTX 5070 的 A/B 运行、截图及性能数据等待在测试机采集。本机检测到 RTX 3060 Laptop GPU，未用它生成对照数据。
- 后续迁移帧状态、CPU 区块构建与发布管线，并继续检查材质、光源、实体的资源所有权。
