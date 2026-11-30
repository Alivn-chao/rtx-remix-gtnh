# GTNH RTX Remix 开发规范

本规范适用于 Codex、Gemini 和其他开发 Agent。开始新任务、恢复旧任务或切换分支后，重新读取本文件、[GOAL.md](GOAL.md) 和 [UPSTREAM_MAPPING.md](UPSTREAM_MAPPING.md)，并遵循有关目录的补充约定。

## Upstream First

项目将 NVIDIA RTX Remix for Minecraft 的渲染架构移植到 Minecraft 1.7.10 和 GTNH 2.9.0。方案按固定顺序选择。

1. **直接复用。** 优先复用与 Minecraft 版本无关的官方实现、算法和测试。保留行为、结构、命名、许可证和版权声明。
2. **最小差异移植。** 保留上游算法、数据流和顺序。由 Forge、Tessellator、ModelRenderer、TESR、Angelica/Celeritas 等宿主适配器提供等价输入。
3. **兼容性桥接。** 仅处理已证实的旧版 API、OpenGL、Display List、模组绘制和渲染所有权差异。记录桥接的触发条件、回退范围与移除条件，复用公共渲染逻辑。
4. **独立实现。** 仅在已调查的成熟方案缺少所需能力或有已证实的移植障碍时采用。记录仓库、完整提交号、所读文件和方法、最小移植无法满足的具体证据、独立实现的必要性、架构差异、维护风险和验证方式。

## 开始修改前

- 定位模块，使用独立的 Git 源码目录调查 [NVIDIA RTX Remix for Minecraft](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft) 最新 `main`、当前发行配对、[RTX Remix Runtime](https://github.com/NVIDIAGameWorks/dxvk-remix)、[Angelica](https://github.com/GTNewHorizons/Angelica) 及相关 GTNH 模组的实际版本。
- 阅读实现与调用者，核对输入、输出、结构、资源生命周期、渲染状态及调用顺序。检查相关测试和历史修复，逐项比较 GTNH 现状，明确直接复用部分和版本适配部分。公开 Runtime 源码与实际发行配对分别取证。接口以配对的 Java facade、JNI、C API 头文件和 Runtime 为准。
- 优先调查场景、帧协调、区块及网格、材质、纹理、灯光、实体和方块实体、第一人称、透明与水面、PBR、相机、动态实例、Native Present 及 DLSS/RR/FG 的官方流程。完成调查和记录之后再扩大实现范围。
- 出现重复几何、重复颜色、双重透射、深度错配、玻璃边框、水面残色、帧缓冲复制、同步 GPU 查询、逐帧重建或时域异常时，先核对上游的场景覆盖与所有权。兼容掩码、容差、回放和特殊判断需要相应的旧版证据及移除条件。

## 提交与交叉审查

- 核心渲染提交在 [UPSTREAM_MAPPING.md](UPSTREAM_MAPPING.md) 或链接的开发记录中列出 `Upstream Reference`（仓库和完整提交号）、`Reference Files`（路径、类和方法）、`Porting Strategy`、`Required Differences` 和 `Tests`。区分 CPU、离屏、真实 Runtime 和 RTX 5070 游戏验证。保留已验证的功能，按行为等价、兼容性和结果决定替换及默认路径。
- Codex 和 Gemini 在各自分支及工作区开发。核心渲染改动交另一方核对上游源码、复用机会、适配范围、兼容代码必要性及测试覆盖。发现重复实现时，给出具体上游文件、方法和最小替代方案。审查结论及尚待验证项记入交接记录，独立实现的依据齐全后方可合入。
- 记录模块差异分类（A 直接复用、B 逻辑适配、C 部分借鉴且可收敛、D 明显偏离、E GTNH 特有），并维护 [ARCHITECTURE.md](ARCHITECTURE.md)、[PROGRESS.md](PROGRESS.md)、[COMPATIBILITY.md](COMPATIBILITY.md) 与适用的 [BENCHMARKS.md](BENCHMARKS.md)。
