# RTX 5070 实机验收报告 — `ef5870d`（`codex/angelica-translucent-terrain`）

- **被测提交**：`ef5870da03f3aca6e28971aa859d5ddd7274880c`（`origin/codex/angelica-translucent-terrain`）
- **测试产物**：`rtxremixgtnh-ef5870d.jar`（721,049 bytes，SHA256 `E758015F4014AFCB019D06754E2A7ABC39FF603D88879C504CC0F611F35EDBE5`，未修改任何生产源码）
- **交付分支**：`gemini/angelica-5070-ef5870d-qa`（基于 `ef5870d` 独立 worktree 新建，仅提交验收资料）
- **测试日期**：2026-12-02

---

## 1. 测试环境（固定基线）

| 项目 | 固定配置 |
|---|---|
| GPU / 系统 | NVIDIA GeForce RTX 5070（Windows） |
| 独立 QA 实例与存档 | Prism 实例 `F:\prism\codex-rtx-biome-qa`；独立固定存档副本 `RTX_QA_ef5870d`（每次运行前从本地快照干净还原） |
| GTNH / Angelica | GTNH 2.9.0、Angelica `2.2.43`、**Compact** 顶点格式（`use_compact_vertex_format: true`）、**OpenGL**（`S:renderBackend=OPENGL`） |
| 分辨率与缩放 | `1280×720`、**DLSS Auto**（`rtx.upscalerType=1`, `rtx.qualityDLSS=4`） |
| 关闭项 | Iris 光影包关闭（`enableShaders=false`, `shaderPack=`）、帧生成关闭（`frameGenerationMultiplier=0`, `rtx.dlfg.enable=False`）、VSync 关闭 |
| 必开 JVM 参数 | `-Drtxremix.gtnh.primaryScene=true -Drtxremix.gtnh.physicalGlass=true` |
| 固定画质与时间 | `renderDistance:12`、`fancyGraphics:true`、`ao:2`、`gamma:1.0`、`clouds:true`、`Peaceful`、无天气；除日出项目（`22900 -> 23500`）外均固定 `time=2000` |

---

## 2. 逐项验收总表（以画面为准）

| 测试项目 | 子项 / 条件 | 结论 | 核心结果摘要 |
|---|---|---|---|
| **1. 水和玻璃** | 1A. `celeritasTranslucentProvenance=false`（关闭） | **失败** | 水面反射、原版清玻璃折射/边框、紧邻 `tectech:tile.quantumGlass` 与地狱传送门显示正常，换色/收水放水/`F3+T` 无持续蓝水、重影或缺面；但**紧邻 `quantumGlass` 正下方的跨区块冰块（`X=15,16`）持续回退为原版浅蓝光栅纹理**，且**后排实心染色玻璃正面偏暗近黑**。 |
| **1. 水和玻璃** | 1B. `celeritasTranslucentProvenance=true`（开启，完全重启同存档同机位） | **失败**（Provenance 冰块/水/邻块项通过；实心染色玻璃偏暗仍复现） | `CeleritasTranslucentBuild/MeshingMixin` 成功注入，**彻底修复了 OFF 时 `quantumGlass` 下方冰块回退原版光栅的问题**；水面反射、原版清玻璃折射/边框、`tectech:tile.quantumGlass` 与紧邻地狱传送门在连续换色/收水放水/`F3+T` 后全部恢复正常，无持续蓝水、重影或缺面。但**后排实心染色玻璃（`minecraft:stained_glass`）正面依然偏暗近黑**，未能呈现清晰彩色透射。 |
| **2. 草边、墙面和日出** | 2A. 斜看草台阶与墙（静态 + 6s 平移录像） | **通过** | 1:1 ROI 与 75 帧斜掠视角录像全程**无草边闪白**（`ef5870d` native decal 与草顶/泥土贴合自然），石砖/白石英/圆石斜掠墙面**无黑条**。 |
| **2. 草边、墙面和日出** | 2B. 日出 `22900 -> 23500`（关闭云影、保留体积云） | **通过** | `/rtxremix status` 确认 `0 cloud shadow tiles`，画面天空保留体积云；365 帧平坦地面亮度由 `38.07` 单调平滑升至 `70.68`，相邻帧最大 `|ΔL|=0.99`，`|ΔL|>=1.5` 跳变 **0 次**，**无周期性跳亮**。 |
| **2. 草边、墙面和日出** | 2C. 抬头确认 RTX 开关前后云层 | **失败**（常规斜抬头与激活后抬头通过；纯抬头无地形像素直接开 RTX 失败） | 斜抬头 `-22°`（含地平线）执行 RTX OFF→ON→OFF 及 RTX 已激活后再纯抬头 `-58°`，体积云与原版云切换均正常；但**在纯抬头 `-58°`（画面无地形像素）状态下直接从 RTX OFF 开启 RTX ON 时，状态卡在 `waiting for matching terrain pixels`，原版云已被隐藏而 RTX 体积云未接管，天空变为光秃秃无云原版蓝天+方块太阳**。 |
| **3. Chisel 回归** | `chisel:factoryblock:4` 网格、连接边框、水中倒影、拆邻块 + `F3+T` | **通过** | 单块 `[S]`、同区块 3×3 `[A]`、跨区块 `X=15|16` 4×3 `[C]` 网格与白色 CTM 边框清晰还原（较 `169bce4` 彻底修复），水中倒影一致；拆掉 `D1`/`D2` 并执行 `F3+T` 后新内边框重新计算准确。 |

> **未测项**：无（全部指定测试项均已在 RTX 5070 实机完成）。

---

## 3. 项目 1：水和玻璃（`celeritasTranslucentProvenance` 关闭 vs 开启）

固定机位 `POSE_Z1_WATER = (15.5, 13.8, 9.6), yaw=180°, pitch=20°`，场景跨 `X=15|16` 布置：静水池（`X=13..18, Z=3..5, Y=10`）、冰块（`X=14..17, Z=2, Y=11`）、紧邻其上的 `tectech:tile.quantumGlass`（`X=15..16, Z=2, Y=12`）、右侧紧邻地狱传送门 `minecraft:portal`（`X=19..20, Z=2, Y=11..13`）、左侧原版清玻璃 `minecraft:glass`（`X=11..12, Z=1, Y=11..12`）、染色玻璃板（`X=13..18, Z=0`）与后排实心染色玻璃（`X=14..17, Z=-2`）。两轮均完全重启游戏并从同一存档快照恢复。

![项目 1 全流程 OFF vs ON 对照](images/p1-water-glass-compare.jpg)
![项目 1 1:1 ROI 放大对照](images/p1-water-glass-roi.jpg)

### 3.1 画面核验结果

- **水面反射与动态更新（OFF & ON 均正常）**：连续 6 轮跨 `X=15|16` 更换染色玻璃颜色、多次收水/放水及 `F3+T` 重载期间与恢复后，水池波纹反射正常，**无持续蓝水、无重影、无缺面**。
- **原版清玻璃（OFF & ON 均正常）**：左侧 2×2 `minecraft:glass` 呈现清晰的物理折射与白色边框，更新与 `F3+T` 后完好恢复。
- **紧邻原版绘制透明块（OFF & ON 均正常）**：跨 `X=15|16` 的 `tectech:tile.quantumGlass` 与右侧紧邻的紫色地狱传送门 `minecraft:portal` 在两轮全程均清晰正常显示，未被吞掉或重影。
- **OFF vs ON 核心差异（`provenance=true` 验证生效）**：
  - `celeritasTranslucentProvenance=false`（`01`）：位于 `tectech:tile.quantumGlass` 正下方的两格跨区块冰块（`X=15,16, Y=11, Z=2`）在初始、更新后与 `F3+T` 后**持续回退为原版浅蓝斜纹光栅纹理**，与左右相邻进入 RTX 物理冰材质的 `X=14,17` 明显割裂（见 ROI 左列）。
  - `celeritasTranslucentProvenance=true`（`02`）：`X=14..17` 四格冰块**全部统一为 RTX 物理冰材质**，且正上方 `tectech:tile.quantumGlass` 与右侧地狱传送门完好保留（见 ROI 右列）。

### 3.2 关键 `/rtxremix status` 对照

- **Run `01`（`celeritasTranslucentProvenance=false`）**：
  - `p1-on-initial`：`RTX Remix on: immediate terrain, 176 uploaded sections, 0 queued (0 MiB), 202 blocks to farthest submitted section, 0 skipped buffers, 12 block lights, 0 machine lamps, 41 submitted frames, 35 RTX primary terrain frames, ray-traced terrain visible, 15 cloud shadow tiles, 40 deferred water composites, 0/4 translucent sections pending or host-only, 40 stained glass/ice composites, 35 clear glass composites, RTX color 1280x720, primary depth 853x480. Graphics preset custom, DLSS auto.`
  - `p1-after-updates`：`176 uploaded sections, 0 queued (0 MiB), ray-traced terrain visible, 2881 deferred water composites, 0/4 translucent sections pending or host-only, 2881 stained glass/ice composites, 2876 clear glass composites`
  - `p1-after-reload`：`179 uploaded sections, 0 queued (0 MiB), ray-traced terrain visible, 33 deferred water composites, 0/4 translucent sections pending or host-only, 33 stained glass/ice composites, 28 clear glass composites`
- **Run `02`（`celeritasTranslucentProvenance=true`）**：
  - `p1-on-initial`：`RTX Remix on: immediate terrain, 176 uploaded sections, 0 queued (0 MiB), 202 blocks to farthest submitted section, 0 skipped buffers, 12 block lights, 246 submitted frames, 240 RTX primary terrain frames, ray-traced terrain visible, 15 cloud shadow tiles, 245 deferred water composites, 0/4 translucent sections pending or host-only, 245 stained glass/ice composites, 240 clear glass composites, RTX color 1280x720, primary depth 853x480. Graphics preset custom, DLSS auto.`
  - `p1-after-updates`：`191 uploaded sections, 0 queued (0 MiB), ray-traced terrain visible, 3232 deferred water composites, 0/4 translucent sections pending or host-only, 3232 stained glass/ice composites, 3227 clear glass composites`
  - `p1-after-reload`：`164 uploaded sections, 0 queued (0 MiB), ray-traced terrain visible, 33 deferred water composites, 0/4 translucent sections pending or host-only, 33 stained glass/ice composites, 28 clear glass composites`

### 3.3 项目 1 失败项详情与复现

#### 失败项 F1（仅 `provenance=false`）：与 `quantumGlass` 紧邻的冰块持续回退原版光栅纹理
- **复现步骤**：
  1. 以 `-Drtxremix.gtnh.primaryScene=true -Drtxremix.gtnh.physicalGlass=true -Drtxremix.gtnh.celeritasTranslucentProvenance=false` 启动 GTNH 2.9.0（Angelica 2.2.43 Compact）。
  2. 在 `X=14..17, Y=11, Z=2` 放置 4 格原版 `minecraft:ice`，在其上方 `X=15..16, Y=12, Z=2` 紧邻放置 2 格 `tectech:tile.quantumGlass`。
  3. 开启 RTX，执行跨 `X=15|16` 换染色玻璃、收水放水与 `F3+T` 后观察。
  4. **现象**：`X=15,16` 两格冰块持续以原版浅蓝光栅纹理显示，开启 `celeritasTranslucentProvenance=true` 并重启后该问题消失（对照见 `images/p1-water-glass-roi.jpg` 左列 vs 右列）。
- **日志片段**（`01` 未加载 provenance Mixin，`02` 成功注入）：
```text
# 02-water-glass-prov-on/fml-client-latest.log
[19:30:46] [Client thread/DEBUG] [GTNHMixins/]: Loading [mixins.rtxremixgtnh.angelica.json] CeleritasTranslucentBuildMixin
[19:30:46] [Client thread/DEBUG] [GTNHMixins/]: Loading [mixins.rtxremixgtnh.angelica.json] CeleritasTranslucentMeshingMixin
[19:31:35] [Client thread/DEBUG] [mixin/]: Mixing CeleritasTranslucentMeshingMixin from mixins.rtxremixgtnh.angelica.json into com.gtnewhorizons.angelica.rendering.celeritas.tasks.ChunkBuilderMeshingTask
```

#### 失败项 F2（`provenance=false` 与 `provenance=true` 均复现）：后排实心染色玻璃正面偏暗近黑
- **复现步骤**：
  1. 无论 `celeritasTranslucentProvenance` 设为 `false` 还是 `true`，在 `X=14..17, Y=11..12, Z=-2` 放置红/蓝 `minecraft:stained_glass`（背后 `Z=-5` 为高对比彩色羊毛棋盘格）。
  2. 开启 RTX 并在初始、换色后、以及 `F3+T` 后观察实心染色玻璃正面。
  3. **现象**：染色玻璃顶面可见轻微红/蓝着色，但面向镜头的正面整体呈深暗近黑色块，未能清晰透射后方棋盘格色彩（对照见 `images/p1-water-glass-roi.jpg` 中央后排）。同场景中染色玻璃板与原版清玻璃透射均正常。
- **日志片段**（计数器显示已进入 `stained glass/ice composites` 合成，无异常报错）：
```text
# 02-water-glass-prov-on/fml-client-latest.log
QA_STATUS tag=p1-after-reload worldTime=2000 rtx="RTX Remix on: immediate terrain, 164 uploaded sections, 0 queued (0 MiB), ... 33 deferred water composites, 0/4 translucent sections pending or host-only, 33 stained glass/ice composites, 28 clear glass composites, RTX color 1280x720, primary depth 853x480. Graphics preset custom, DLSS auto."
```

---

## 4. 项目 2：草边、墙面、日出与云层

均使用同一 `ef5870d` JAR（Compact、OpenGL、1280×720、DLSS Auto、Iris 关、DLFG 关、`primaryScene=true`、`physicalGlass=true`），配置 `volumeClouds=True`、`cloudShadows=False`（关闭云影、保留体积云）。

### 4.1 2A. 斜看草台阶和墙 —— **通过**

![项目 2A 斜看草台阶与墙面静帧及平移录像抽帧](images/p2a-grass-wall-clean.jpg)

- 固定机位 `(314.2, 8.8, 5.8), yaw=-140°, pitch=14°` 掠射角观察 4 级草方块阶梯与紧邻的石砖/白石英/圆石高墙，并录制 6 秒 75 帧平滑扫视录像（`p2a-grass-wall-pan.mp4`）。
- **结论**：静态 1:1 ROI 与录像扫视抽帧全程**无草边闪白**、**无墙面黑条**，草边 native decal 与草顶/泥土贴合稳定自然。
- **`/rtxremix status`**：`RTX Remix on: immediate terrain, 155 uploaded sections, 0 queued (0 MiB), ray-traced terrain visible, 0 deferred water composites, RTX color 1280x720, primary depth 853x480. Graphics preset custom, DLSS auto.`（无 `cloud shadow tiles`）。

### 4.2 2B. 日出 `22900 -> 23500`（关闭云影、保留体积云） —— **通过**

![项目 2B 日出 22900 到 23500 平坦地面与体积云](images/p2b-sunrise-22900-23500.jpg)

- 固定机位 `(315.0, 13.5, 120.0), yaw=-90° (+X 东方日出), pitch=18°`，开启 `doDaylightCycle=true` 从 `22900` 连续运行至 `23500`，录制 365 帧录像（`p2b-sunrise-22900-23500.mp4`）并同步逐帧采样画面下方平坦地面 ROI（`x∈[25%,75%], y∈[58%,82%]`）平均 RGB 与亮度 `L` 写入 `sunrise_luma.csv`。
- **量化结果**：
  - 采样总帧数：`365` 帧（`worldTime 22900 -> 23498`）
  - 亮度区间：`L = 38.07 (t=22900)` → `L = 70.68 (t=23498)`，全程单调递增
  - 相邻帧最大 `|ΔL|`：**`0.99`**（发生在 `frame 179->180, worldTime 23193->23195`，太阳跃出地平线光照爬升最陡处）
  - 跳亮次数（`|ΔL| >= 1.5`）：**`0` 次** — 确认**平坦地面无周期性跳亮**，且天空体积云正常保留、`/rtxremix status` 确认无云影贴片。

| 帧序号 | `worldTime` | `totalWorldTime` | 平坦地面均值 (R, G, B) | 亮度 `L` |
|---:|---:|---:|---|---:|
| `0` | `22900` | `590` | `(36.4, 38.7, 39.3)` | `38.07` |
| `50` | `22981` | `673` | `(42.0, 43.2, 42.5)` | `42.75` |
| `124` | `23103` | `795` | `(47.7, 49.1, 47.6)` | `48.49` |
| `173` | `23184` | `876` | `(60.1, 51.8, 48.6)` | `53.92` |
| `247` | `23306` | `998` | `(67.1, 60.1, 54.7)` | `61.56` |
| `297` | `23388` | `1080` | `(69.2, 65.2, 60.5)` | `65.89` |
| `346` | `23469` | `1161` | `(71.3, 69.2, 65.8)` | `69.42` |
| `364` | `23498` | `1190` | `(72.3, 70.5, 67.3)` | `70.68` |

### 4.3 2C. 抬头确认 RTX 开关前后云层 —— **失败（存在纯抬头开启 RTX 丢云缺陷）**

![项目 2C 云层全场景对照（含失败复现）](images/p2c-clouds-followup.jpg)

- **通过场景（顶行 & 底行左）**：
  - 斜抬头 `-22°`（视野下缘含地平线）：RTX OFF（原版方块云正常）→ RTX ON（体积云正常、无原版云重影，`ray-traced terrain visible`）→ RTX OFF（原版方块云干净恢复）。
  - 在 RTX 已进入 `ray-traced terrain visible` 后再纯抬头 `-58°`：天空体积云持续正常显示（底行左）。
- **失败项 F3（底行中）：纯抬头无地形像素视角下开启 RTX，原版云被隐藏但 RTX 体积云未接管**
  - **复现步骤**：
    1. 在白天（`time=2000`）关闭 RTX，保持 `volumeClouds=True`、`clouds:true`。
    2. 抬头仰视天空至 `pitch=-58°`（画面中无任何地面/方块地形像素）。
    3. 按切换键开启 RTX，等待 7 秒以上。
    4. **现象**：画面变为**无云的原版纯蓝天空 + 原版白色方块太阳**（既无原版云也无 RTX 体积云）；关闭 RTX 后原版云立刻恢复；若先低头看到地形使 RTX 进入 `ray-traced terrain visible` 再抬头 `-58°`，则 RTX 体积云正常显示。
  - **原因线索与对应日志片段**：纯抬头无地形像素开启 RTX 时，`primaryScene` 始终停在 `waiting for matching terrain pixels`（不合成 RTX 天空），而 `5924041` 的原版云抑制逻辑已经生效隐藏了原版方块云。
```text
# 03-grass-sunrise-chisel/fml-client-latest.log (纯抬头 -58° 直接开 RTX — 失败)
QA_STATUS tag=p2c-clouds-off1 worldTime=2000 rtx="RTX Remix off. Terrain hooks: Minecraft ready, terrain ready."
QA_STATUS tag=p2c-clouds-on worldTime=2000 rtx="RTX Remix on: immediate terrain, 4 uploaded sections, 0 queued (0 MiB), 20 blocks to farthest submitted section, 0 skipped buffers, 0 block lights, 0 machine lamps, 0 animated atlas updates, 0 solid leaf sections, 6835 submitted frames, 6834 RTX primary terrain frames, waiting for matching terrain pixels, 0 world entity parts submitted, 6835 same-frame scene composites, 6835 late raster composites, 0 deferred water composites, translucent pass no transparent sections, 0 stained glass/ice composites, 0 clear glass composites, RTX color 1280x720, primary depth 853x480. Graphics preset custom, DLSS auto."
QA_STATUS tag=p2c-clouds-off2 worldTime=2000 rtx="RTX Remix off. Terrain hooks: Minecraft ready, terrain ready."

# 04-clouds-followup/fml-client-latest.log (斜抬头 -22° 激活 RTX 后再纯抬头 -58° — 正常)
QA_STATUS tag=p2c-horizon-on worldTime=2000 rtx="RTX Remix on: immediate terrain, 163 uploaded sections, 0 queued (0 MiB), ... 886 RTX primary terrain frames, ray-traced terrain visible, ..."
QA_STATUS tag=p2c-zenith-after-active-on worldTime=2000 rtx="RTX Remix on: immediate terrain, 163 uploaded sections, 0 queued (0 MiB), ... 2104 RTX primary terrain frames, ray-traced terrain visible, ..."
```

---

## 5. 项目 3：Chisel 回归（`chisel:factoryblock:4`） —— **通过**

![项目 3 Chisel factoryblock:4 网格、连接边框与水中倒影对照](images/p3-chisel-regression.jpg)

- 固定机位 `(12.5, 12.2, 326.2), yaw=180°, pitch=14°`，跨 `X=15|16` 布置单块 `[S]`（`(8,12,320)`）、同区块 3×3 `[A]`（`X=10..12`）、跨区块 4×3 `[C]`（`X=14..17`）、对比块 meta=5（`(6,12,320)`）及前方静水池。
- **画面核验**：
  - RTX ON 下，单块 `[S]`、3×3 `[A]` 与跨区块 4×3 `[C]` 的**深金属网格、白色 CTM 连接边框和水中倒影全部清晰准确还原**（彻底修复了此前 `169bce4` 丢失线框与纹理的缺陷）。
  - 拆掉邻块 `D1=(11,12,320)` 与 `D2=(16,12,320)` 后，两处缺口四周的内边框即时重算；执行 `F3+T` 后网格、重新计算的连接边框与水中倒影完全一致。
- **关键 `/rtxremix status`**：
  - `p3-chisel-on`：`167 uploaded sections, 0 queued (0 MiB), ray-traced terrain visible, 1194 deferred water composites, 0/2 translucent sections pending or host-only, 1191 stained glass/ice composites, 0 clear glass composites`
  - `p3-chisel-after-break`：`167 uploaded sections, 0 queued (0 MiB), ray-traced terrain visible, 1964 deferred water composites`
  - `p3-chisel-after-reload`：`164 uploaded sections, 0 queued (0 MiB), ray-traced terrain visible, 35 deferred water composites, 0/2 translucent sections pending or host-only`

---

## 6. 启动期既有日志告警（非本次新增）

全部 4 轮实机运行均复现既有启动日志告警（`RenderGlobalMixin::remixGtnh$tintClouds` 在 `ef5870d` 中已不再出现）：
```text
[Client thread/ERROR] [mixin/]: Critical problem: mixins.rtxremixgtnh.angelica.json:AngelicaModelPartMixin from mod rtxremixgtnh target com.gtnewhorizons.angelica.rendering.ModelPartBatcher was loaded too early.
[Client thread/WARN] [GLSMRedirector/]: Unmapped GL call org/lwjgl/opengl/GL45C.glGetTextureSubImage(...) / EXTSemaphoreWin32 ...
```
未观察到任何崩溃、超时或新增 Mixin 注入错误。

---

## 7. 本地完整日志、录像与原始数据路径

完整日志、未压缩原始 PNG 截图、MP4 录像与日出逐帧亮度 CSV 保留在本地（未提交进仓库）：

- **根目录**：`D:\workmainGemini\rtx-remix-gtnh\.local\qa-ef5870d\`
- **纯净被测包**：`D:\workmainGemini\rtx-remix-gtnh\.local\qa-ef5870d\jars\rtxremixgtnh-ef5870d.jar`
- **固定存档快照**：`D:\workmainGemini\rtx-remix-gtnh\.local\qa-ef5870d\master-save\RTX_QA_ef5870d\`
- **Run 01（项目 1 `celeritasTranslucentProvenance=false`）**：
  - 日志：`D:\workmainGemini\rtx-remix-gtnh\.local\qa-ef5870d\runs\01-water-glass-prov-off\fml-client-latest.log`
  - 录像：`D:\workmainGemini\rtx-remix-gtnh\.local\qa-ef5870d\runs\01-water-glass-prov-off\videos\p1-water-glass-updates.mp4`（178 帧）
  - 原始截图：`D:\workmainGemini\rtx-remix-gtnh\.local\qa-ef5870d\runs\01-water-glass-prov-off\screenshots\`
- **Run 02（项目 1 `celeritasTranslucentProvenance=true`）**：
  - 日志：`D:\workmainGemini\rtx-remix-gtnh\.local\qa-ef5870d\runs\02-water-glass-prov-on\fml-client-latest.log`
  - 录像：`D:\workmainGemini\rtx-remix-gtnh\.local\qa-ef5870d\runs\02-water-glass-prov-on\videos\p1-water-glass-updates.mp4`（178 帧）
  - 原始截图：`D:\workmainGemini\rtx-remix-gtnh\.local\qa-ef5870d\runs\02-water-glass-prov-on\screenshots\`
- **Run 03（项目 2 草边/墙面/日出/纯抬头云层 + 项目 3 Chisel 回归）**：
  - 日志：`D:\workmainGemini\rtx-remix-gtnh\.local\qa-ef5870d\runs\03-grass-sunrise-chisel\fml-client-latest.log`
  - 录像（草台阶与墙面）：`D:\workmainGemini\rtx-remix-gtnh\.local\qa-ef5870d\runs\03-grass-sunrise-chisel\videos\p2a-grass-wall-pan.mp4`（75 帧）
  - 录像（日出 `22900 -> 23500`）：`D:\workmainGemini\rtx-remix-gtnh\.local\qa-ef5870d\runs\03-grass-sunrise-chisel\videos\p2b-sunrise-22900-23500.mp4`（365 帧）
  - 录像（Chisel 拆块与 `F3+T`）：`D:\workmainGemini\rtx-remix-gtnh\.local\qa-ef5870d\runs\03-grass-sunrise-chisel\videos\p3-chisel-break-reload.mp4`（49 帧）
  - 日出逐帧地面亮度 CSV：`D:\workmainGemini\rtx-remix-gtnh\.local\qa-ef5870d\runs\03-grass-sunrise-chisel\sunrise_luma.csv`
  - 原始截图：`D:\workmainGemini\rtx-remix-gtnh\.local\qa-ef5870d\runs\03-grass-sunrise-chisel\screenshots\`
- **Run 04（项目 2C 云层边界专项复核 + `2A` OFF 完整对照）**：
  - 日志：`D:\workmainGemini\rtx-remix-gtnh\.local\qa-ef5870d\runs\04-clouds-followup\fml-client-latest.log`
  - 原始截图：`D:\workmainGemini\rtx-remix-gtnh\.local\qa-ef5870d\runs\04-clouds-followup\screenshots\`
