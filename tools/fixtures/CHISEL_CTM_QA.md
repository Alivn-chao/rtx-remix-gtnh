# GTNH 2.9.0 + Angelica 2.2.43 Chisel 连接纹理验收清单 (`CHISEL_CTM_QA.md`)

- **适用基线**：`codex/renderer-next` `169bce4`（`Use Angelica terrain materials and require RTX color ownership`）
- **目标环境**：GTNH 2.9.0、Angelica `2.2.43`（内嵌 Celeritas `2.5.14-GTNH`）、Chisel `2.17.34-GTNH`、LWJGL3ify `3.0.42`
- **核对依据**：`GTNewHorizons/Chisel` `2.17.34-GTNH` 源码（`Chisel.java`、`Features.java`、`BlockCarvable.java`、`CarvableHelper.java`、`en_US.lang`、`zh_CN.lang`、`assets/chisel/textures/blocks/factory/`）、GTNH 2.9.0 模组包 `config/chisel.cfg` 与 `rtx-remix-gtnh` `169bce4`
- **当前实机状态**：**全部游戏内画面、反射选片与切换稳定性均尚未运行，待 RTX 5070 实机按本清单逐项验证**。

---

## 1. 测试方块、元数据与资源包要求

### 1.1 主测不透明 Chisel 方块

| 项目 | 核对结果 |
| --- | --- |
| **注册名** | `chisel:factoryblock`（`Chisel.MOD_ID = "chisel"`，`CarvableHelper#registerAll(factoryblock, "factoryblock")`） |
| **元数据（metadata）** | `4`（对应贴图 `factory/wireframewhite`） |
| **游戏内名称** | EN：`Factory Block`（变体描述：`Wireframe`）<br>zh_CN：`工厂方块`（变体描述：`格栅块`） |
| **获取方式** | 创造模式 `Chisel - Metal Blocks` 标签页，或执行：`/give @p chisel:factoryblock 64 4` |
| **不透明性与渲染层** | `BlockCarvable(Material.iron)`，`isAlpha = false`，`getRenderBlockPass() == 0`，走 Celeritas `solid` 不透明层 |
| **CTM 机制与视觉特征** | 内置 `factory/wireframewhite.png` + `factory/wireframewhite-ctm.png`（47 选片全向 CTMX）。**单块**四周有清晰的高对比度亮白边框；**相邻同种方块拼接**后，共享边完全消失并合并为连续外框，在直视与镜面反射中均极易识别。 |

- **可选同方块对照（防误拼 / 多变体对照）**：
  - `chisel:factoryblock` 元数据 `5`（`factory/wireframe`，EN：`Wireframe in a Shade of Purple` / zh_CN：`紫影格栅块`，同样内置 `wireframe-ctm.png`），或元数据 `3`（`factory/platex`，EN：`A Metal Plate with Little Rust` / zh_CN：`略微生锈的金属板`，内置 `platex-ctm.png`）。不同元数据之间**不应**相互拼接。

### 1.2 资源包与配置要求

- **需要启用的资源包**：**无需启用任何额外第三方资源包**。保持 Minecraft 默认内置资源（Default，包含 `chisel-2.17.34-GTNH.jar` 自带的 `-ctm.png` 贴图）即可生效。
- **不要依赖 `rtx-materials.zip`**：在 `169bce4` 中，Angelica 路径（`MinecraftMixin#remixGtnh$addMaterialPack` 与 `TerrainAtlas#load`）已跳过旧 `rtx-materials.zip` 档案，并停用地形 LabPBR 旁路与自动表面细节；RTX 直接消费宿主当前活动方块图集及 Celeritas 选片 UV。
- **前置配置核对**：
  1. `config/chisel.cfg`：`B:connectedTextures=true`（GTNH 2.9.0 默认值）。
  2. Iris 光影包保持关闭；红蓝立体显示关闭；帧生成（Frame Generation）关闭；使用默认 OpenGL 输出。
  3. 推荐启动参数：`-Drtxremix.gtnh.primaryScene=true -Drtxremix.gtnh.physicalGlass=true`（`primaryScene=true` 会启用主场景颜色归属与 Celeritas 水面反射；可选加 `-Drtxremix.gtnh.startOnJoin=true` 或进档后手动 `/rtxremix on`）。
  4. 按 `COMPATIBILITY.md` 要求，分别在以下两种 Angelica 顶点格式下各跑一轮（修改 `config/angelica-options.json` 的 `performance.use_compact_vertex_format` 后重启客户端）：
     - **Compact**：`use_compact_vertex_format: true`
     - **Vanilla-like**：`use_compact_vertex_format: false`

---

## 2. 五分钟测试场景搭建（创造模式，超平坦 / 开阔白天）

### 2.1 所需方块（总量 < 60 格）

| 用途 | 命令 / 方块 | 数量 |
| --- | --- | ---: |
| 主测连接纹理方块 | `/give @p chisel:factoryblock 64 4` | 约 25 |
| 静水面反射槽 | 水桶 `minecraft:water_bucket`（`minecraft:water`） | 1 |
| 反射槽深色池底（提高倒影对比度） | `/give @p minecraft:obsidian 64 0`（或黑色羊毛 `minecraft:wool 64 15`） | 约 40 |
| 可选无波纹斜角镜面 | `/give @p minecraft:stained_glass 16 15`（黑色染色玻璃） | 9 |
| 辅助固定光源（可选，增强对比） | `/give @p minecraft:torch 16 0` 或白天露天直射阳光 | 若干 |

### 2.2 区块边界定位与平面布置

1. 在开阔露天平地（固定白天 `/time set 6000`、晴天 `/weather clear`）按 `F9`（GTNH / NEI 区块边界网格）或查看 `F3` 坐标，找到一条东西向或南北向的**区块边界线**。下文以 `X = 15`（区块 A）与 `X = 16`（区块 B）的交界为例，设地面高度为 `Y`，墙体放在 `Z = 0` 一线，玩家站在 `Z = +5` 面向北（`-Z`）观察。
2. 搭建顺序（约 3–5 分钟）：

```text
俯视图（面朝 -Z，从上往下看）：

        区块 A (X <= 15)              │  区块 B (X >= 16)
                                      │
  Z = 0:  [S]  .  [A][A][A]  .  [C][C]│[C][C]     <- 竖直墙体（高 3 格：Y+1 ~ Y+3）
                                      │
  Z = 1:  [~][~][~][~][~][~][~][~][~][~][~][~]    <- 1 格深静水池（Y 处铺黑曜石底，
  Z = 2:  [~][~][~][~][~][~][~][~][~][~][~][~]       Y 处换水或 Y+1 围 1 格高浅槽）
  Z = 3:  [~][~][~][~][~][~][~][~][~][~][~][~]
  Z = 4:  [~][~][~][~][~][~][~][~][~][~][~][~]
                                      │
  Z = 5:             (玩家观察机位)    │    [G]   <- 可选：右侧放 3x3 黑色染色玻璃
                                      │              以掠射角同时对照无波纹镜面反射
```

各分组具体位置（均使用 `chisel:factoryblock:4`）：

1. **单块（`[S]`，位于区块 A 内，如 `X = 8, Y+2, Z = 0`）**：
   - 悬空 1 格放置（或下方垫 1 格 `minecraft:obsidian`），四周六个方向均不接触同种方块。
   - **检验点**：单块正面四周 4 条亮白边框完整闭合。
2. **相邻拼接墙（`[A]`，同区块 A 内，如 `X = 10..12, Y+1..Y+3, Z = 0`）**：
   - 搭一面 `3×3` 垂直墙，全部处于区块 A 内部，左右各留 1 格空气与 `[S]`、`[C]` 隔开。
   - **检验点**：`3×3` 内部所有共享白边消失，只保留最外圈大边框；正中心方块（`X = 11, Y+2`）四周无白边，四角仅保留外侧直角边。
3. **跨区块拼接墙（`[C]`，横跨 `X = 15 | 16` 边界，如 `X = 14..17, Y+1..Y+3, Z = 0`）**：
   - 搭一面 `4×3` 垂直墙，左半 `X = 14..15` 在区块 A，右半 `X = 16..17` 在区块 B。
   - **检验点**：`X = 15` 与 `X = 16` 交界处的竖直接缝完全消失，左右两区块连成一整面无缝外框墙。
4. **镜面反射介质（静水池 `[~]` + 可选黑玻璃 `[G]`）**：
   - 在 `X = 7..18, Z = 1..4` 挖 1 格深浅池，池底铺 `minecraft:obsidian`，灌满静水 `minecraft:water`（确保无流动斜坡，水面平整）。
   - **观察机位**：站在 `Z = 5`、略低视角朝 `-Z` 同时框住墙体正视图与前景水面中的倒影（确保区块 A、B 均在视野内完成 Celeritas 区块构建，避免离屏未构建干扰本次 CTM 选片对照）。
   - **可选无波纹对照**：在池侧 `Z = 2..4` 放一面 `3×3` `minecraft:stained_glass:15`（黑色染色玻璃），从斜角观察其菲涅耳镜面反射，排除水波法线扰动。
5. **拆掉邻块后的更新（动态操作步骤）**：
   - **动作 D1（同区块拆块）**：敲掉 `[A]` 墙正中心块（`X = 11, Y+2, Z = 0`），留出 `1×1` 空洞。
   - **动作 D2（跨区块拆块）**：敲掉 `[C]` 墙中紧贴边界的区块 B 一侧中间块（`X = 16, Y+2, Z = 0`），观察**区块 A** 一侧相邻块（`X = 15, Y+2, Z = 0`）及区块 B 上下右邻块的边界更新。

---

## 3. RTX 开关前后的预期效果

### 3.1 RTX 关闭（`/rtxremix off`，Angelica 纯光栅基线）

| 场景环节 | 预期表现 |
| --- | --- |
| **单块 `[S]`** | 正面四边亮白边框完整闭合。 |
| **同区块 `3×3` 墙 `[A]`** | 内部共享边消失，外圈边框连续；中心块四边无框。 |
| **跨区块 `4×3` 墙 `[C]`** | `X = 15 \| 16` 区块边界处无缝拼接，无竖直白线断缝。 |
| **拆块 D1 / D2** | 敲掉中心块后，周围 4 个邻块立即在朝向空洞的一侧长出亮白边框；敲掉 `X = 16, Y+2` 后，跨区块邻块 `X = 15, Y+2` 立即长出右边框。 |
| **前景静水 / 黑玻璃** | 仅显示原版半透明水面/玻璃贴图，无实时光追倒影。 |

### 3.2 RTX 开启（`/rtxremix on`，基于 `169bce4` + `primaryScene=true`）

执行 `/rtxremix status` 确认出现 `ray-traced terrain visible` 且待上传区块归零后，逐项核对：

| 场景环节 | 预期表现 | 异常判定（不通过信号） |
| --- | --- | --- |
| **材质来源与选片（直视）** | `[S]`、`[A]`、`[C]` 使用 Chisel 当前活动图集的真实 CTM 选片，带有 RTX 路径追踪光照与阴影；单块闭框、`3×3` 连续外框、跨区块 `4×3` 无竖直断缝，选片布局与关闭 RTX 时完全一致。 | 退回未拼接的单块边框、跨区块边界出现竖直白缝、或被旧 `rtx-materials.zip` / 异常法线覆盖。 |
| **纯 RTX 颜色归属（`169bce4`）** | 已覆盖的 Chisel 墙面输出纯 RTX 路径追踪颜色，边缘及斜视角不混入宿主光栅颜色；仅在区块重建尚未覆盖或 RTX 深度缺失时整像素回退宿主画面。 | 墙面局部发灰/重影/出现光栅与光追半透明叠混，或覆盖完整时仍闪回宿主色。 |
| **镜面反射一致性（水面 / 黑玻璃）** | 前景静水面（及可选黑染色玻璃斜角镜面）清晰映出 `[S]`、`[A]`、`[C]` 墙面；**倒影中的 CTM 选片与直视完全一致**：`[S]` 倒影四边闭合、`[A]` 倒影内部无横竖分隔线、`[C]` 倒影跨区块无断缝。 | 直视已拼接但倒影退回未拼接单块贴图、倒影中跨区块断缝、或倒影贴图错位/黑块。 |
| **拆块 D1（同区块更新）** | 敲掉 `[A]` 中心块后，直视与水面/玻璃倒影中周围 4 个邻块**同步**在空洞边缘重新长出亮白边框，无旧选片残留或闪烁。 | 直视已更新而倒影仍显示旧无缝贴图，或反之；或空洞位置残留旧几何。 |
| **拆块 D2（跨区块更新）** | 敲掉区块 B 内的 `X = 16, Y+2` 后，区块 A 内的 `X = 15, Y+2` 在直视与倒影中**同步**长出右边框，说明跨区块邻区重建已正确触发并发布到 RTX。 | 区块 A 侧 `X = 15, Y+2` 长期缺少右边框，或仅直视更新而反射未更新。 |
| **资源包重载（`F3+T`）** | 触发一次资源重载并等待区块重建归零后，直视与倒影中的 CTM 选片、水面反射均完整恢复。 | 重载后贴图错乱、UV 漂移、选片失效或无法恢复 `ray-traced terrain visible`。 |
| **切回 `/rtxremix off`** | 立即恢复 Angelica 原版光栅画面，无黑屏、缺块、残留帧或报错日志。 | 画面卡死、缺区块或日志出现 RTX 模组 `WARN`/`ERROR`。 |

> **注**：若故意把测试墙完全转到相机视野外再试图仅凭反射观察，当前 Celeritas `VisibleChunkCollector` 仅调度视锥内区块构建（见 `ANGELICA_FUNCTION_AUDIT.md`），尚未构建的离屏区块不会自动进入 RTX；本清单聚焦已构建区块的 CTM 选片、跨区块拼接、拆块更新与直视/反射一致性。

---

## 4. RTX 5070 实机验收记录表（待填）

| 验收项 | Compact (`use_compact_vertex_format: true`) | Vanilla-like (`use_compact_vertex_format: false`) | 截图 / 日志归档路径 |
| --- | --- | --- | --- |
| `/rtxremix off` 基线（单块 / `3×3` / 跨区块 / 拆块） | 待 RTX 5070 实机验证 | 待 RTX 5070 实机验证 | — |
| `/rtxremix on` 直视 CTM 选片（单块 / `3×3` / 跨区块） | 待 RTX 5070 实机验证 | 待 RTX 5070 实机验证 | — |
| `/rtxremix on` 水面 / 黑玻璃镜面反射与直视选片一致 | 待 RTX 5070 实机验证 | 待 RTX 5070 实机验证 | — |
| 拆块 D1（同区块中心块）直视与反射同步更新 | 待 RTX 5070 实机验证 | 待 RTX 5070 实机验证 | — |
| 拆块 D2（跨区块边界块）直视与反射同步更新 | 待 RTX 5070 实机验证 | 待 RTX 5070 实机验证 | — |
| `F3+T` 资源重载恢复 & `/rtxremix off` 干净回退 | 待 RTX 5070 实机验证 | 待 RTX 5070 实机验证 | — |
| 日志无 RTX 模组 `WARN` / `ERROR` | 待 RTX 5070 实机验证 | 待 RTX 5070 实机验证 | — |
