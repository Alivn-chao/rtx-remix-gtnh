# 开发进度

## 2026-11-24

- 校对旧版基准提交、NVIDIA `main`、发行 Java/JNI 与 Runtime 版本。保留 `codex/gtnh-rtx-remix`，新增 `codex/renderer-next`。
- 加入可选的持久地形实例路径，接入 Forge 与 Angelica/Celeritas 共用的实际地形提交。默认使用旧版逐帧路径。
- RTX 5070 的 A/B 运行、截图及性能数据等待在测试机采集。本机检测到 RTX 3060 Laptop GPU，未用它生成对照数据。
- 将实际帧提交、互操作取图和呈现接入移植的 `RemixFrameState`。隔离取图失败时的丢弃路径，覆盖重复提交与失败呈现的 JVM 回归用例。
- 接入有界的 CPU 区块顶点转换队列，覆盖 Forge、Celeritas Compact 和 Vanilla-like。保留同步路径用于隔离实验影响。
- 后续扩展资产发布与场景覆盖，并继续检查材质、光源、实体的资源所有权。
