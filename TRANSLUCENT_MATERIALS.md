# GTNH RTX Remix — 物理透明材质专项技术文档

基准提交：`3ecc39590e8fed3ccb0d26d5b463d4c918b209a7` (`codex/renderer-next`)  
独立开发分支：`gemini/translucent-materials`（独立 Worktree，未改动主工作区）  
核对上游：`NVIDIAGameWorks/rtx-remix-minecraft` (`a37b3b4` / `d5f4a4b`)、`v0.1.1` (`7d2ba9f`)、C API `0.16.1`、GTNH 2.9.0 本地 Mod JAR 字节码实测。

---

## 1. NVIDIA 官方透明材质能力核实（基于固定版本源码与 C API 0.16.1）

直接核对 `rtxremix-java/native/include/remix_c.h` (L303-L338)、`rtxremix-java/native/remixbridge.cpp` (L1057-L1105, L1866-L1886) 与本项目 `rtxremix-java/src/com/nvidia/rtxremix/MaterialInfoTranslucentEXT.java`、`RemixAPI.java` (L230-L322)，当前固定配对 (`v0.1.1` + `minecraft-rtx2-a00da12a-win64-release` + C API `0.16.1`) 实际支持的原生透明结构体如下：

```c
typedef struct remixapi_MaterialInfoTranslucentEXT {
  remixapi_StructType     sType;
  void*                   pNext;
  remixapi_TextureHandle  transmittanceTexture;
  float                   refractiveIndex;
  remixapi_Float3D        transmittanceColor;
  float                   transmittanceMeasurementDistance;
  remixapi_Bool           thinWallThickness_hasvalue;
  float                   thinWallThickness_value;
  remixapi_Bool           useDiffuseLayer;
} remixapi_MaterialInfoTranslucentEXT;
```

### 1.1 能力实测矩阵

| 能力 | C API 0.16.1 / JNI 实际支持 | 实现位置 / 说明 |
| --- | --- | --- |
| `MaterialInfoTranslucentEXT` | **支持** | `RemixBridge.allocTranslucentExt` 完整封送全部 7 个字段 |
| Refractive Index (IOR) | **支持** | `refractiveIndex`（空气 1.00、冰 1.31、水 1.33、硼硅玻璃 1.47、普通玻璃 1.50、熔融石英 1.544） |
| Transmittance Color | **支持** | `transmittanceColor`（线性 [0,1] RGB；与 `transmittanceTexture` 共同决定透射色） |
| Transmittance Measurement Distance | **支持** | `transmittanceMeasurementDistance`（单位：方块/米，控制 Beer-Lambert 衰减 $T(d)=c^{d/d_0}$） |
| Transmittance Texture | **支持** | `transmittanceTexture`（可绑定方块图集以按 UV 采样 16 色染色玻璃与资源包替换） |
| Thin-Walled Material | **支持** | `thinWallThickness_hasvalue=1` + `thinWallThickness_value > 0`；适用于单片玻璃或无法闭合的薄表面 |
| Diffuse Overlay Layer | **支持** | `useDiffuseLayer=1`；**NVIDIA 官方处理普通无色玻璃 (`L_GLASS`) 的关键机制**（见 1.2） |
| Surface Normal Map | **支持** | 通过宿主 `MaterialInfo.normalTexture` 绑定（水面波纹动画 / LabPBR `_n` 法线） |
| Emissive Overlay | **支持** | 通过宿主 `MaterialInfo.emissiveTexture` + `emissiveIntensity` 绑定（上游 `BlockTextureManager.java:614, 635` 已接入） |
| Fresnel Reflection & Refraction | **Runtime 原生路径追踪** | 由 `dxvk-remix` 介质求解器依据 `refractiveIndex` 计算菲涅尔反射率 $F(\theta_i)$ 与折射方向 |
| Transmission Absorption | **Runtime 原生路径追踪** | 闭合体积按实际入射/出射路径长度做 Beer-Lambert 衰减；薄壁按 `thinWallThickness_value` 计算 |
| **Rough Transmission（粗糙透射）** | **C API 0.16.1 不支持** | `remixapi_MaterialInfoTranslucentEXT` **没有** `roughness` 或 `roughnessTexture` 字段。代码中的 `requestedRoughness` 仅作为前瞻元数据保存，且 `TranslucentRuntimeCapabilities.PINNED_0_16_1.roughTransmission()` 明确返回 `false` |
| Colored Shadows / GI / 多层透明 | **Runtime 路径追踪器决定** | 依赖 `dxvk-remix` 次级射线透明遮挡与 `rtx.pathMaxBounces`（建议 ≥ 6 才能稳定穿透多层玻璃+折射+漫反射反弹），需在 RTX 5070 实机验收 |
| 水与玻璃介质边界 | **需几何分离配合** | 共面重合双面会产生射线 Z-fighting 与介质进出顺序错乱；不同介质相接处须内收 `1/4096` 方块（见 `TranslucentMediaBoundary`） |

### 1.2 NVIDIA 官方高版本对普通玻璃、染色玻璃、玻璃板、水与冰的处理

核对 `G:\work\rtx-remix-minecraft-upstream`:
- **普通无色玻璃与玻璃板 (`Blocks.GLASS`, `Blocks.GLASS_PANE`)**：
  - `BlockQuadEmitter.java:1077-1085` 明确说明：原版将无色玻璃放在 `cutout` 层，其贴图中心为 `alpha = 0` 但 RGB 为灰白/杂色。如果直接复用染色玻璃的 `transmittanceTexture = atlasAlbedo`，无色玻璃会被染成灰色。
  - 因此 NVIDIA 单独建立 `TerrainRenderLayer.GLASS` (`L_GLASS`)，在 `BlockTextureManager.java:630-642` 中使用：
    - `transmittanceTexture = 0`（不从图集采样透射）
    - `transmittanceColor = (0.97, 0.97, 0.97)`，`measurementDistance = 0.35`，`IOR = 1.50`
    - `albedoTexture = atlasAlbedo`，**`useDiffuseLayer = true`**（边框与反光条纹按 Alpha 作为漫反射层覆盖在折射介质上，透明像素完全物理折射）。
- **染色玻璃与染色玻璃板**：
  - 归入 `L_TRANS`，`transmittanceTexture = atlasAlbedo`、`transmittanceColor = (0.97, 0.97, 0.97)`、`measurementDistance = 0.35`、`IOR = 1.50`、`useDiffuseLayer = false`（`BlockTextureManager.java:608-621`）。
  - 玻璃板按 1/8 方块闭合体积提交（Codex 已在 `StainedGlassPaneFaces.java` 去除重复中心顶/底盖并修剪四向横梁，保证无重叠共面）。
- **水 (`water`)**：
  - 独立材质 `waterSurfaceMaterial`（1×1 白色 albedo + 程序化/翻页法线图 `filterMode = 1` + `IOR = 1.33` + 生物群系透射色与距离，`useDiffuseLayer = false`），配合 `InstanceCategoryBit.ANIMATED_WATER`。
  - 上游另有 `waterCameraMediumMaterial`（`transmittance = 0.98`, `distance = 1.0`）处理水下相机介质（GTNH 当前水下回退宿主渲染）。
- **冰 (`minecraft:ice`)**：
  - 1.7.10 中 `Blocks.ice` 的 `getRenderBlockPass() == 1`（半透明层），折射率实测物理值为 `1.31`，可采用 `transmittanceTexture = atlasAlbedo`、`transmittanceColor = (0.86, 0.94, 1.00)`、`measurementDistance = 0.85`、`useDiffuseLayer = false`。

### 1.3 如未来需要 Rough Transmission 的原生组件升级方案（不自行替换 Codex Runtime）

若后续需要磨砂玻璃/粗糙冰面透射，需升级三件套并严格保持配对，**不得单独替换任一组件**：
1. **dxvk-remix Runtime (`d3d9.dll`)**：升级到 C API 支持 `translucentRoughness` / `roughnessTexture` 的发行版，同步更新 `tools/Stage-RemixRuntime.ps1` 的 SHA-256 校验与 `ARCHITECTURE.md` 版本表。
2. **JNI Bridge (`remixbridge.dll` + `remix_c.h`)**：更新 `remix_c.h`、`remixbridge.cpp` 中 `allocTranslucentExt` 的参数与结构体字段，从同一版本编译或解包。
3. **Java Facade (`rtxremix-java`)**：在 `MaterialInfoTranslucentEXT` 增加对应字段与 `Builder` 方法，并在 `TranslucentRuntimeCapabilities` 新增对应版本常量，由 `TranslucentMaterialProfile.appliesRoughness(caps)` 自动启用已预留的 `requestedRoughness`。

---

## 2. 物理透明材质分类与光学模型（已实现模块）

### 2.1 `:renderer-core` 独立核心模块（零冲突新增）

| 类 | 职责 |
| --- | --- |
| `MaterialClass` | 明确区分 `OPAQUE`、`CUTOUT`、`ALPHA_BLEND`、`PHYSICAL_TRANSLUCENT`（闭合体积）与 `THIN_TRANSLUCENT`（薄壁模式） |
| `TranslucentFallbackPolicy` | 明确定义回退策略：`HOST_RASTER`、`ALPHA_BLEND`、`CUTOUT` |
| `TranslucentRuntimeCapabilities` | 如实记录固定 C API `0.16.1` 支持与不支持的属性（明确标示 `roughTransmission = false`） |
| `TranslucentMaterialProfile` | 封装 `TranslucentSurface` + 图集透射/法线/自发光绑定策略 + 过滤模式 + 回退策略；提供 `toMaterialInfo(...)`、`asThinWall(...)`、Beer-Lambert $T(d)=c^{d/d_0}$、精确菲涅尔反射率 $F(\theta_i)$、全内反射临界角 $\theta_c$ 与 sRGB↔Linear 转换 |
| `TranslucentMediaBoundary` | 将不同介质界面分离从单一染色玻璃泛化至所有物理透明介质（清玻璃/染色玻璃/冰/水/工业玻璃），跨区块边界内收 `1/4096` 方块，保持同介质与空气外表面不动 |

### 2.2 光学物理参数与颜色空间规范

- **颜色空间**：`MaterialInfoTranslucentEXT.transmittanceColor` 在路径追踪器中按**线性光学透射率**参与 Beer-Lambert 计算。用户配置支持直接输入线性 `r,g,b` 或 sRGB 十六进制 `#RRGGBB`（由 `TranslucentMaterialProfile.srgbToLinear` 自动转换，避免 gamma 2.2 误用导致染色过浅）。
- **关键折射率与菲涅尔参考值**（由 `TranslucentMaterialProfileTest` 自动化校验）：
  - 空气→玻璃 ($1.00 \to 1.50$)：正入射反射率 $F_0 = 4.00\%$，全内反射临界角 $\theta_c = 41.81^\circ$。
  - 空气→水 ($1.00 \to 1.33$)：$F_0 = 2.01\%$，$\theta_c = 48.75^\circ$。
  - 空气→冰 ($1.00 \to 1.31$)：$F_0 = 1.80\%$，$\theta_c = 49.76^\circ$。
  - 玻璃→水 ($1.50 \to 1.33$)：$F_0 = 0.36\%$，$\theta_c = 62.46^\circ$（水下/池沿玻璃反射显著弱于空气中）。
- **多层吸收**：两层相同厚度玻璃满足 $T(2d)=T(d)^2$；红+蓝异色叠层满足 $T_{\text{total}} = T_{\text{red}} \cdot T_{\text{blue}}$，全通道显著衰减。

---

## 3. GTNH 2.9.0 工业玻璃、储罐与模组流体专项调研（字节码实证）

以下全部注册名、元数据、渲染通道 (`getRenderBlockPass` / `func_149701_w`) 与渲染类型 (`getRenderType` / `func_149645_b`) 均从本机 GTNH 2.9.0 实例 (`C:\Users\1\AppData\Roaming\PrismLauncher\instances\290\.minecraft\mods`) 的实际 Mod JAR 反汇编核实：

| 模组 / JAR | 注册名 | 元数据 | Pass | RenderType | 归类与光学策略 |
| --- | --- | --- | ---: | --- | --- |
| Minecraft | `minecraft:glass` | `*` | 0 | 0 (Cube) | `vanilla:clear_glass` (IOR 1.50, `useDiffuseLayer=true`, `transmittanceTex=0`) |
| Minecraft | `minecraft:glass_pane` | `*` | 0 | 18 (Pane) | `vanilla:clear_glass_pane` (IOR 1.50, `useDiffuseLayer=true`, 去重盖面) |
| Minecraft | `minecraft:stained_glass` | `0..15` | 1 | 0 (Cube) | `vanilla:stained_glass` (IOR 1.50, 图集透射) |
| Minecraft | `minecraft:stained_glass_pane` | `0..15` | 1 | 41 (Pane) | `vanilla:stained_glass_pane` (IOR 1.50, 图集透射, 去重盖面) |
| Minecraft | `minecraft:ice` | `*` | 1 | 0 (Cube) | `vanilla:ice` (IOR 1.31, 图集透射, distance 0.85) |
| Minecraft | `minecraft:water`, `flowing_water` | `*` | 1 | 4 (Fluid) | `vanilla:water` / `_cold` / `_swamp` (IOR 1.33, 程序化波纹法线) |
| GregTech (`gregtech-5.09.54.265.jar`) | `gregtech:gt.blockglass1` | `0` (`GlassPHResistant`) | 1 | **`GTRendererCasing.mRenderID` (ISBRH)** | `gtnh:gt_chemical_glass` (IOR 1.52, 图集透射 `sampleAtlasTransmittance=true`) |
| GregTech | `gregtech:gt.blockglass1` | `1` (`GlassUVResistant`) | 1 | `GTRendererCasing.mRenderID` (ISBRH) | `gtnh:gt_uv_glass` (IOR 1.54, 抗紫外琥珀图集透射) |
| GregTech | `gregtech:gt.blockglass1` | `2..3` (Infinity / Quark) | 1 | `GTRendererCasing.mRenderID` (ISBRH) | `gtnh:gt_exotic_glass` (IOR 1.65, 动态贴图, 图集透射+自发光) |
| GregTech | `gregtech:gt.blockglass1` | `4` (`Hawking_Glass`) | 1 | `GTRendererCasing.mRenderID` (ISBRH) | `gtnh:gt_hawking_glass` (IOR 1.70, 图集透射+自发光) |
| GregTech | `gregtech:gt.blockglass1` | `5, 7..9` (Nanite/Exo/Nanochip/BEC) | 1 | `GTRendererCasing.mRenderID` (ISBRH) | `gtnh:gt_shielding_glass` (IOR 1.58, 图集透射+自发光；`meta 8` 有纯黑透射通道注意点，见 §3.1) |
| GregTech | `gregtech:gt.blockglass1` | **`6` (`Spinmatron_Chamber_Grate`)** | 1 | `GTRendererCasing.mRenderID` (ISBRH) | **显式排除 (`MaterialClass.CUTOUT`, 宿主回退)** — 实为腔室格栅，非玻璃！ |
| GregTech | `gregtech:gt.blockglass1` | **`10` (`ReinforcedGlass`)** | 1 | `GTRendererCasing.mRenderID` (ISBRH) | `gtnh:gt_reinforced_glass` (IOR 1.52, `useDiffuseLayer=true`, `transmittanceTex=0`, `ore:glassReinforced`) |
| GregTech | `gregtech:gt.blocktintedglass` | `0..15` (16色 EV 工业染色玻璃) | 1 | `GTRendererCasing.mRenderID` (ISBRH) | `gtnh:gt_tinted_industrial_glass` (IOR 1.52, 图集透射, distance 0.40；`meta 15` 黑色注意点见 §3.1) |
| BartWorks (内嵌于 GT JAR) | `bartworks:BW_TieredGlass` | `0..5` (HV..UV 硼硅玻璃) | 1 | `0` (标准 Cube) | `gtnh:bw_borosilicate_glass` (IOR 1.47, 统一硼硅玻璃折射率) |
| BartWorks | `bartworks:BW_TieredGlass` | `6..10` (UHV..UXV 强化硼硅) | 1 | `0` (标准 Cube) | `gtnh:bw_high_tier_borosilicate_glass` (IOR **1.47**, 统一 IOR 防跨档剔除开口, 图集透射+自发光) |
| BartWorks | `bartworks:BW_ExtraGlass` | `0` (`ThoriumYttriumGlass`) | 1 | `0` (标准 Cube) | `gtnh:bw_borosilicate_glass` (IOR 1.47, 图集透射) |
| BartWorks | `bartworks:BW_ExtraGlass` | `1..5` (`*Transparent` 透明强化硼硅) | 1 | `0` (标准 Cube) | `gtnh:bw_transparent_borosilicate_glass` (IOR **1.47**, `useDiffuseLayer=true`, `transmittanceTex=0`) |
| GTNH-Lanthanides (GT JAR) | `gtnhlanth:casing.shielded_accelerator_glass` | `0` | 1 | `GTRendererCasing.mRenderID` (ISBRH) | `gtnh:gt_shielding_glass` (IOR 1.58) |
| IC2 (`industrialcraft-2-2.2.828`) | `IC2:blockAlloyGlass` | `0` | **0** | **`0` (标准 Cube)** | `gtnh:ic2_reinforced_glass` (IOR 1.54, `useDiffuseLayer=true`, `transmittanceTex=0`, **工业 Pass 0**) |
| AE2 (`appliedenergistics2-rv3-beta-1095`) | `appliedenergistics2:tile.BlockQuartzGlass` / `BlockQuartzLamp` | `*` | 0 | 自定义 ISBRH (`RenderQuartzGlass`) | `CUSTOM_CTM_HOST_FALLBACK`（已预备 `gtnh:ae2_quartz_glass` IOR 1.544） |
| TecTech (GT JAR) | `tectech:tile.quantumGlass` / `spatiallyTranscendentGravitationalLens` | `*` | 1 | 自定义 (`RenderDoubleSidedGlass`) | `CUSTOM_CTM_HOST_FALLBACK`（双面自定义渲染器，先安全保留宿主） |
| EnderIO (`EnderIO-2.10.51`) | `EnderIO:blockFusedQuartz` | `*` | 1 | 自定义 `renderId` | `CUSTOM_CTM_HOST_FALLBACK` |
| Railcraft (`Railcraft-9.17.36`) | `Railcraft:glass` | `0..15` | 1 | 自定义 CTM (`RenderBlockStrengthGlass`) | `CUSTOM_CTM_HOST_FALLBACK` |
| Chisel (`chisel-2.17.34`) | `chisel:glass`, `glass2`, `glass_pane`, `ice` | `*` | 0 / 1 | 自定义 CTM (`renderCTMId` / `RendererCTMPane`) | `CUSTOM_CTM_HOST_FALLBACK` |
| AE2FC / OpenBlocks / BC / TiC | `ae2fc:certus_quartz_tank`, `OpenBlocks:tank`, `BuildCraft\|Factory:tankBlock`, `TConstruct:LavaTank` | `*` | 1 | TESR / 自定义流体渲染 | `TANK_OR_TESR_HOST_FALLBACK`（保护内部动态流体液面） |
| IronChests (`IronChest-6.1.13`) | `IronChest:BlockIronChest` | **`5`** (Crystal Chest) | 1 | TESR | `TANK_OR_TESR_HOST_FALLBACK`（保护箱内展示物品） |
| 模组流体 | 石油、蒸汽、XP 液、熔融金属等 | `*` | 1 | 流体渲染器 | 默认 `HOST_RASTER`；支持用户在配置中用 `fluid.<name>=<profile>` 显式映射 |

> **注**：`tools/New-TransparencyTestRoom.py` 第 23 行将 `gregtech:gt.blockglass1` 默认 `meta=0` 标记为 `"reinforced"`。经字节码核实，`meta=0` 实际是 `GlassPHResistant`（耐酸碱玻璃），真正的 `ReinforcedGlass` 是 `meta=10`（IC2 强化玻璃为 `IC2:blockAlloyGlass`）。新建的 `tools/New-TranslucentValidationSuite.py` 已同时包含 `meta=0, 1, 2, 6(格栅对照), 10` 及 `IC2:blockAlloyGlass`。

### 3.1 首批工业玻璃代码与贴图实测核验（GT 强化玻璃 meta 10 / BartWorks 硼硅玻璃 / IC2 强化玻璃）

全部结论均经 `javap -c -p` 反汇编 GTNH 2.9.0 实际类字节码与 Pillow 解析 JAR 内原始 PNG RGBA 通道核实：

| 维度 | IC2 强化玻璃 (`IC2:blockAlloyGlass`) | BartWorks 硼硅玻璃 (`BW_TieredGlass` `0..10` / `BW_ExtraGlass` `0..5`) | GregTech 强化玻璃 (`gregtech:gt.blockglass1` `meta 10`, 兼核 `0..9`) |
| --- | --- | --- | --- |
| **实现类** | `ic2.core.block.BlockTexGlass` (`extends BlockMetaData extends BlockBase`) | `bartworks.common.blocks.BWBlocksGlass` (`0..10`) / `BWBlocksGlass2` (`0..5`) | `gregtech.common.blocks.BlockGlass1` (`extends BlockCasingsAbstract`) |
| **渲染层 (`getRenderBlockPass`)** | **`0`（Pass 0 / `CUTOUT_MIPPED`）** | **`1`（Pass 1 / `TRANSLUCENT`）** | **`1`（Pass 1 / `TRANSLUCENT`）** |
| **`getRenderType()`** | **`0`**（标准立方体，无 ISBRH） | **`0`**（标准立方体，无 ISBRH） | **`GTRendererCasing.mRenderID`（自定义 ISBRH！）** |
| **`isOpaqueCube` / `renderAsNormalBlock`** | `false` / `false` | `false` / `false` | `false` / `false` |
| **6 面贴图机制** | `BlockMetaData.getIcon(IBlockAccess,x,y,z,side)` 委托 `getIcon(side, meta)`；6 面统一单贴图 `ic2:blockAlloyGlass`（无 CTM/覆盖层） | `BWBlocks.getIcon(side, meta)` 返回 `texture[meta]`；6 面统一单贴图（无 CTM/覆盖层；`BW_TieredGlass@7,9,10` 为帧动画贴图） | `GTRendererCasing.renderWorldBlock` 对 6 面先调 `TextureFactory.of(block, meta, side)`（即 `BlockGlass1.getIcon(side, meta)`），再叠加 `RenderOverlay.get(world,x,y,z)`（GT 覆盖板）。无覆盖板时 6 面统一单贴图；`meta 2, 3` 为帧动画贴图 |
| **PNG RGBA 实测分布** | `blockAlloyGlass.png` (16×16): **`a0=59%` (`rgba=255,255,255,0`), `amid=0%`, `a255=41%` (`104,107,98,255`)** — 纯二值透明窗+金属框 | `BW_TieredGlass@0..10` 与 `BW_ExtraGlass@0`: **`a0=0%`, `amid=77%` (`avgA=128`, `rgb≈238,250,237`), `a255=23%`**；`BW_ExtraGlass@1..5` (`*Transparent.png`): **`a0=77%`, `amid=0%`, `a255=23%`**（其中 `UniversiumTransparent` 的 `a0` 像素 RGB 为 `(0,0,0)`！） | **`meta 10` (`REINFORCED_GLASS.png`)**: **`a0=50%` (`0,0,0,0`), `amid=0%`, `a255=50%` (`84,87,79,255`)** — 纯二值透明窗+框架；`meta 0` (`GLASS_PH_RESISTANT.png`): **`a0=0%`, `amid=75%` (`156,166,168,150`), `a255=25%`**；`meta 1..5,7,9`: 均 `a0=0%, amid>0%`；**`meta 6` (`SPINMATRON_GRATE.png`)**: `a0=25%, a255=75%` 格栅（排除） |
| **同材 / 异材相邻面剔除 (`shouldSideBeRendered`)** | `neighbor != this`：**仅剔除同方块 (`IC2:blockAlloyGlass`)**；与原版玻璃、水、冰、GT/BW 玻璃相接均发射贴合面 -> 需跨介质分离 | **`BWBlocksGlass`: `!(neighbor instanceof BWBlocksGlass)` — 跨全部 `meta 0..10` 统一剔除内部面！** `BWBlocksGlass2`: `!(neighbor instanceof BWBlocksGlass2)` — 跨 `0..5` 剔除，但 **与 `BW_TieredGlass` 之间不剔除**（需跨介质分离！） | `neighbor != this \|\| neighborMeta != thisMeta`：**仅同方块且同 meta 剔除**；`meta 10` 与 `meta 0..9`、水、冰、原版玻璃相接均发射贴合面 -> 需跨介质分离 |
| **默认光学参数（稳定 Profile ID）** | `gtnh:ic2_reinforced_glass`: `IOR=1.54`, `transmittance=(0.93,0.95,0.93)`, `distance=0.45`, **`useDiffuseLayer=true`, `sampleAtlasTransmittance=false`** | `gtnh:bw_borosilicate_glass` (`0..5`, `Extra@0`): `IOR=1.47`, `transmittance=(0.95,0.98,0.99)`, `distance=0.45`, `sampleAtlasTransmittance=true`; `gtnh:bw_high_tier_borosilicate_glass` (`6..10`): **`IOR=1.47`**（统一防跨档剔除接缝 IOR 跳变）, `distance=0.50`, `sampleAtlasTransmittance=true`, `sampleAtlasEmission=true`; `gtnh:bw_transparent_borosilicate_glass` (`Extra@1..5`): **`IOR=1.47`**, `distance=0.50`, **`useDiffuseLayer=true`, `sampleAtlasTransmittance=false`** | `gtnh:gt_reinforced_glass` (`meta 10`): `IOR=1.52`, `transmittance=(0.94,0.96,0.95)`, `distance=0.45`, **`useDiffuseLayer=true`, `sampleAtlasTransmittance=false`**; `gtnh:gt_chemical_glass` (`meta 0`): `IOR=1.52`, `sampleAtlasTransmittance=true`, `useDiffuseLayer=false`; `meta 6`: 显式排除 (`CUTOUT`) |
| **体积 / 薄壁语义** | **闭合体积 (`MATERIAL_CLASS=PHYSICAL_TRANSLUCENT`, `thinWallThickness=0`)**；宿主回退策略 `CUTOUT` | **闭合体积 (`PHYSICAL_TRANSLUCENT`, `thinWallThickness=0`)**；宿主回退策略 `HOST_RASTER` | **闭合体积 (`PHYSICAL_TRANSLUCENT`, `thinWallThickness=0`)**；宿主回退策略 `HOST_RASTER` |

> **关键像素/渲染器注意点**：
> 1. **为何 `gt.blockglass1@10`、`IC2:blockAlloyGlass`、`BW_ExtraGlass@1..5` 必须使用 `useDiffuseLayer=true, sampleAtlasTransmittance=false`**：这三类 PNG 窗格像素的 `alpha == 0` 且 RGB 为 `(0,0,0)` 或 `(255,255,255)`，若走图集透射采样会把清玻璃染黑或破坏折射；使用 NVIDIA `L_GLASS` 漫反射覆盖层方案可将不透明边框作为漫反射叠加、透明窗格作为物理介质折射。
> 2. **为何 `BW_TieredGlass@0..10` 全部统一为 `IOR=1.47`**：`BWBlocksGlass.shouldSideBeRendered` 使用 `neighbor instanceof BWBlocksGlass` 而不比较 `meta`，HV (`0`) 与 UXV (`10`) 相邻时会剔除共享面。如果不同档位设置不同 IOR，路径追踪器从 `1.47` 进入后无法经由缺失内部面切换到 `1.56`，出射时产生介质不闭合伪影。`ee1007e` 已将全部 BartWorks 硼硅玻璃 profile 统一为真实硼硅玻璃 `IOR=1.47`。
> 3. **`gt.blockglass1@8` (`NANOCHIP_GLASS.png`) 与 `gt.blocktintedglass@15`（黑色）**：半透明区 RGB 为纯黑 `(0,0,0,150)`；按图集透射采样时 Beer-Lambert 透射率为 `0`（完全黑化不透光），首批推荐只先开放 **`meta 10`（强化玻璃）**（及可验证的 `meta 0..5, 7, 9`），`meta 8` 后续视实机表现决定是否改为定值暗灰透射色或保留宿主。

---

### 3.2 工业 Pass 0 覆盖条件（`IC2:blockAlloyGlass` 专项 — 独立于 `5a39ff9` 审查）

本节专门列出首批工业 Pass 0 玻璃（`IC2:blockAlloyGlass`）接入主渲染器所需的全部前置条件，便于与 `GEMINI_REVIEW.md` 中 `5a39ff9` 清玻璃/水遮挡审查逐项对照：

1. **Angelica / Celeritas 渲染层路由实证**（反汇编 `angelica-2.2.43.jar`：`BlockRenderLayer.fromVanillaPass` 与 `AngelicaChunkBuilderMeshingTask`）：
   - `BlockRenderLayer.fromVanillaPass(0)` 返回 `CUTOUT_MIPPED`（`supportsFragmentDiscard() == true`，本项目归入 `TerrainScene.Layer.CUTOUT`）。
   - `AngelicaChunkBuilderMeshingTask` 仅在 `block.isOpaqueCube() == true` 或 `Material.lava` 时强制降级到 `SOLID_MATERIAL`。
   - `IC2:blockAlloyGlass.isOpaqueCube() == false` 且 `getRenderBlockPass() == 0`、`getRenderType() == 0`，因此在 Celeritas Compact 与 Vanilla-like 下**稳定落入 `CUTOUT_MIPPED`（与 `Blocks.glass` 相同批次）**，可直接复用 `CeleritasTranslucentCapture.captureClearGlass(...)` 捕获路径，无需拦截 `SOLID` 层。
2. **Forge (`WorldRendererMixin`) 捕获与反照率去阴影条件**：
   - `IC2:blockAlloyGlass` 在 Forge `pass == 0`、`!renderer.hasOverrideBlockTexture()`、`getRenderType() == 0`（满足 `remixGtnh$standardDraw(0) == true`）下绘制标准 6 面四边形。
   - **关键陷阱（必须处理）**：当前 `5a39ff9` 的 `WorldRendererMixin.remixGtnh$usesStandardAlbedo`（L135-L139）写了 `name.startsWith("minecraft:")`。因此对 `IC2:blockAlloyGlass`，`captureAlbedo` 为 `false`，Forge 的方向阴影和顶点 AO 会被烘焙到顶点色中，进而污染 `useDiffuseLayer=true` 的金属边框漫反射颜色！接入 Pass 0 工业玻璃时，须对匹配到的 Pass 0 物理清玻璃统一去除 Forge 方向阴影/AO（将顶点色归一为 `-1` 或按 `colorMultiplier` 还原）。
3. **双网格与多材质表面隔离 (`TerrainSectionMeshes.ClearGlass` / `TerrainAtlas`)**：
   - 与 `minecraft:glass` 相同，Pass 0 工业玻璃进入 `DrawGroup.CLEAR_CUTOUT`（`primaryTerrain` 预览与深度对齐，复用 `Layer.CUTOUT` 材质，**不做** `1/4096` 内收）+ `DrawGroup.CLEAR_VOLUME`（终帧物理透明体积）。
   - `TerrainAtlas` 不能把 `DrawGroup.CLEAR_VOLUME` 硬编码为单一 `vanilla:clear_glass`（IOR `1.50`），需按 `BlockMatch.profile().id()` 绑定 `gtnh:ic2_reinforced_glass`（IOR `1.54`）；`MeshUploader` 已原生支持单 `DrawGroup` 内多 `WrittenSurface` 不同 `Material`，因此**无需改动 `TerrainSectionMeshes.ClearGlass` 结构**。
4. **合成门控与跨介质边界**：
   - 在 `GeometryDepthMask.renderPhysicalTranslucency` 中可直接共用 `glassSurface = 2.0`（走现有清玻璃 `previewDepth` 对齐路径），**但前提是先修复 `GEMINI_REVIEW.md` 中的 `[5a39ff9-CG-01]`**（前景不透明物/实体遮挡清玻璃时不 `discard`）。
   - 因 `BlockTexGlass.shouldSideBeRendered` 仅剔除同方块，必须在 `DrawGroup.CLEAR_VOLUME`（仅体积层，不含 `CLEAR_CUTOUT`）执行 `TranslucentMediaBoundary.separateMedia`，防止 `IC2:blockAlloyGlass` 与 `minecraft:glass` / 水 / 冰 / 染色玻璃共面闪烁。
   - 须尊重 `TranslucentMaterialRegistry.resolve(block, meta)` 的 `BlockMatch.isEligibleForNativeCapture()`，保证用户配置 `rule.IC2:blockAlloyGlass=host_raster` 或 `enableIndustrialGlass=false` 时回退到普通 `Layer.CUTOUT` 宿主/不透明路径。

### 3.3 首批 Pass 1 工业玻璃接入差异（BartWorks vs GregTech `GTRendererCasing`）与显式回退清单

- **BartWorks (`bartworks:BW_TieredGlass@0..10` & `bartworks:BW_ExtraGlass@0..5`) — 接入阻力最低**：
  - `getRenderType() == 0`、`getRenderBlockPass() == 1`、无 ISBRH、无 CTM、无覆盖层。Forge 与 Celeritas 均可直接经 `TranslucentMaterialRegistry.resolve(block, meta)` + `GlassSprite.sides(...)` 捕获并归入现有 `DrawGroup.GLASS`（按 `profile.id()` 绑定对应材质）。
  - 注意 `BW_TieredGlass` 与 `BW_ExtraGlass` 相互相邻时不剔除共享面，需跨介质分离；同表内 `BW_TieredGlass@0..10` 因统一 `IOR=1.47` 可直接安全复用原版跨档面剔除。
- **GregTech (`gregtech:gt.blockglass1@10` 等，排除 `meta 6`) — 需处理 `GTRendererCasing` ISBRH**：
  - 经反汇编 `GTRendererCasing.renderWorldBlock` 验证：**世界渲染路径不调用任何原始 `GL11` 命令**（`GL11` 仅存在于物品栏 `renderInventoryBlock`），只通过 `Tessellator` 发射标准 6 面四边形；且若方块贴有 GT 覆盖板（Cover），会额外叠加 `RenderOverlay.get(world,x,y,z)` 四边形。
  - **Celeritas 侧**：天然按 `GlassSprite.sides(block, meta)` 捕获，一旦某块玻璃贴了 GT Cover，覆盖板 UV 不在 `BlockGlass1.getIcon(side, meta)` 范围内，会被 `incompleteGlass` **自动安全整块踢回 `TRANSLUCENT_FALLBACK`**！
  - **Forge `WorldRendererMixin` 侧**：当前 `remixGtnh$standardDraw(block.getRenderType())`（L85, L130-L132）会拒绝 `GTRendererCasing.mRenderID`，将整个区块置位 `remixGtnh$translucentSupported = false`！接入 GT 玻璃时，需在 Forge 侧对 `BlockGlass1`（非 `meta 6`）做精确白名单：仅在 `RenderOverlay.get(renderer.blockAccess, x, y, z) == null` 时允许捕获且不拉低 `remixGtnh$translucentSupported`；有覆盖板时退回 `TRANSLUCENT_FALLBACK`。
- **继续显式标记为宿主回退（本批不接管）**：
  - `gregtech:gt.blockglass1@6` (`Spinmatron_Chamber_Grate`，`MaterialClass.CUTOUT`，非玻璃格栅）
  - 自定义 CTM / 非标准 ISBRH：`appliedenergistics2:tile.BlockQuartzGlass` / `BlockQuartzLamp`、`tectech:tile.quantumGlass` / `spatiallyTranscendentGravitationalLens`、`EnderIO:blockFusedQuartz`、`Railcraft:glass`、`chisel:glass` / `glass2` / `glass_pane` / `ice`
  - TESR / 动态内部液面与展示物：`ae2fc:certus_quartz_tank`、`OpenBlocks:tank`、`BuildCraft|Factory:tankBlock`、`TConstruct:LavaTank`、`IronChest:BlockIronChest@5`（水晶箱）

### 3.4 GregTech `gt.blockglass1@10` 覆盖板 (`RenderOverlay`) UV 识别可靠性与 `meta 6` 格栅回退实证

针对“能否仅凭 UV 可靠识别 `gregtech:gt.blockglass1@10` 上的覆盖板，以及 `meta 6` 格栅能否安全回退”进行全链路字节码反汇编与跨三后端自动化单测验证：

#### 1. 字节码机制实证（`gregtech-5.09.54.265.jar` + `angelica-2.2.43.jar` + `vendingmachine-0.4.103.jar`）
- **方块属性**：`BlockGlass1 extends BlockCasingsAbstract` 注册了 `NOT_TILE_ENTITY`，本身**不能**挂载机器 Cover（`CoverBehavior`）；其在世界中的唯一覆盖板入口是 `GTRendererCasing.renderWorldBlock` 读取的 `gregtech.api.render.RenderOverlay.get(IBlockAccess, x, y, z)`（GTNH 2.9.0 全 Mod JAR 扫描共 9 个调用源：`MTEAirFilterBase`、`MTEIndustrialCentrifuge`、`MTELargeTurbineBase`/`Legacy`、`MTEHatchTurbine`、`MTEIsaMill`、`GTUtilityClient.setTurbineOverlay`、`vendingmachine.OverlayHelper` 等）。
- **无覆盖板 (`RenderOverlay.get == null`)**：
  - `textureArray[side] = { TextureFactory.of(block, 10, side), null }`（槽 0 为 `GTCopiedBlockTextureRender(BlockGlass1, side, 10)`）。
  - `SBRWorldContext.render*Facing` 将边界外推 **1 个 `double` ULP**（`Math.nextDown(0.0)` / `Math.nextUp(1.0)`）并输出**每面恰好 1 个四边形**；转为 `float`（Forge / Vanilla-like）或 `1/65536` 定点数（Celeritas Compact）后与标准单位立方体坐标完全一致。
  - 若加载 Angelica，`GTCopiedBlockTextureRender.getIcon` 会调用 `CTMUtils.getBlockIcon(...)`，资源包若对该方块启用 CTM 则 UV 会离开 `REINFORCED_GLASS`，可被 UV 检查识别回退。
- **有覆盖板 (`RenderOverlay.get != null`, `textureArray[side][1] = overlay[side]`) 的 4 种实际分支**：
  1. **Pass-0 `IIconContainer` 覆盖板**（默认 `IIconContainer.getRenderIconPass() == 0`，如 `TURBINE_NEW` / `OVERLAY_*` / `vendingmachine`）：在正常 Forge 与 Angelica `AngelicaChunkBuilderMeshingTask`（`setRenderPass(1)`）中，`BlockGlass1` 仅在 Pass 1 调用 `GTRendererCasing`，`GTRenderedTexture.canRenderInPass` 返回 `false`，槽 1 不输出四边形（仅当外部渲染器以 `worldRenderPass == -1` 调用时才输出）。
  2. **Pass-1 异贴图覆盖板**（`GTCustomAlphaBlockIconContainer` `getRenderIconPass() == 1` 或异方块 `GTCopiedBlockTextureRender`）：`SBRWorldContext` 对槽 0 和槽 1 连续执行 `Math.nextDown`/`Math.nextUp` 并发射**同面 2 个四边形**（底图 UV + 异贴图 UV）——**仅凭 UV 即可触发 `incompleteGlass` 将整块回退至 `TRANSLUCENT_FALLBACK`**。
  3. **挖掘裂纹覆盖 (`RenderBlocks.hasOverrideBlockTexture()`)**：`SBRWorldContext.renderOverrideFace` 发射 `destroy_stage_*` 异 UV 四边形，可被 UV 检查与 Forge `!hasOverrideBlockTexture()` 拦截。
  4. **同贴图 / 染色 / 发光叠加覆盖板（仅凭 UV 的真实盲区！）**：若 `RenderOverlay` 叠加了与 `REINFORCED_GLASS` 相同 UV 矩形的 `ITexture`（例如 `GTCopiedBlockTextureRender(BlockGlass1, side, 10)`、带 `mRGBa` 染色或 `glow=true` 的 `GTRenderedTexture(REINFORCED_GLASS, ...)` 或 `GTMultiTextureRender`），`SBRWorldContext` 两次 `Math.nextDown`/`Math.nextUp` 仅偏移 `double` ULP，在 `float` 与 Celeritas `COMPACT` 下完全量化为**同平面重复四边形且 UV 完全落在 `REINFORCED_GLASS` 内**。

#### 2. 结论：能否仅凭 UV 可靠识别覆盖板？
- **结论：不能仅凭 UV 做到 100% 可靠**（异贴图 Pass-1 覆盖板与 Angelica CTM 可被 UV 拦截，但**同 UV 叠加覆盖板**会绕过纯 UV 检查，并向体积折射网格泄漏重复共面四边形与丢失的染色/发光效果，已由 `TranslucentGeometryPipelineTest.gtMeta10WithSameSpriteOverlayEvadesUvOnlyCaptureAndRequiresDuplicateFaceOrOverlayGuard` 在 `FORGE` / `VANILLA_LIKE` / `COMPACT` 三后端实测复现）。
- **推荐双保险拦截条件（均零侵入、开销极低）**：
  1. **世界级精确判断（主闸门）**：查询 `RenderOverlay.get(world, x, y, z)`（可选反射/适配封装，无 GT 时直接返回 `null`）；只要存在任意非空槽位，Forge 与 Celeritas 两侧直接按宿主回退处理（同时免疫 `worldRenderPass == -1` 与未来 Pass-0 覆盖板变化）。
  2. **几何级单面唯一性守卫（副闸门）**：在 `CeleritasTranslucentCapture` 分类循环中，对每个完整立方体 owner 维护 6-bit 轴向法线掩码（`±X, ±Y, ±Z`）；同一方块在同一主轴面出现第 2 个四边形时即置位 `incompleteGlass.set(owner)`，无需依赖 GT 类即可捕获所有同 UV 叠加覆盖板与重复面 ISBRH（已在 `TranslucentGeometryValidator.inspectOverlaySafety` 验证通过）。

#### 3. `meta 6` 格栅 (`Spinmatron_Chamber_Grate`) 回退实证
- **字节码与贴图**：`BlockGlass1.getRenderBlockPass() == 1`、`getIcon(side, 6) == SPINMATRON_GRATE`（PNG `a0=25%, amid=0%, a255=75%`，金属格栅非玻璃）；`BlockGlass1.shouldSideBeRendered` 仅在同方块同 `meta` 时剔除，因此 `meta 6` 与 `meta 10` 相邻时双方在**同一 Pass 1 批次**中均发射贴合面。
- **验证结果**（`TranslucentGeometryPipelineTest.gtMeta6GrateRemainsHostFallbackEvenWhenAdjacentToMeta10InSamePass1Chunk`）：
  1. `TranslucentMaterialRegistry.resolve("gregtech:gt.blockglass1", 6)` 固定返回 `MaterialClass.CUTOUT`、`TranslucentFallbackPolicy.CUTOUT`、`isEligibleForNativeCapture() == false`；
  2. 当 `meta 6` 与 `meta 10` 同处 Pass 1 区块且直接相邻时，`CeleritasTranslucentCapture.capture` 在三种顶点格式下均将 `meta 6` 的全部 6 面路由至 `TRANSLUCENT_FALLBACK`，同时无损采集相邻 `meta 10` 的 6 面；
  3. `TranslucentMediaBoundary.separateMedia` 将 `meta 6` 视为 `NO_MEDIUM`（不内收 `meta 10` 紧贴 `meta 6` 的面，仅对 `meta 10` 紧贴 `meta 0` 的异材质玻璃面做 `1/4096` 分离）。

---

## 4. 配置文件与资源包优先级 (`config/rtxremixgtnh-translucent.properties`)

由 `TranslucentMaterialConfig.java` 解析，采用 `key=value` 行解析（无需转义 `:`），默认 `respectResourcePack=true` 优先使用当前激活资源包的方块图集及 LabPBR `_n` / `_s` 贴图：

```properties
respectResourcePack=true
thinWallGlassPanes=false
enableIndustrialGlass=true

# 覆写内置 profile（颜色支持线性 r,g,b 或 sRGB #RRGGBB）
profile.vanilla:ice.ior=1.31
profile.vanilla:ice.measurementDistance=0.85

# 添加自定义模组玻璃规则：rule.<modid>:<block>[@meta|@min-max]=<profileId> [cube|pane|fluid] [pass0|pass1]
rule.botania:manaGlass=gtnh:gt_exotic_glass cube pass1

# 将特定方块/元数据回退到宿主渲染
rule.bartworks:BW_TieredGlass@0=host_raster

# 显式启用某个模组流体的物理折射
# fluid.oil=custom:crude_oil
```

---

## 5. 接入 `primaryTerrain` 与 `sameFrameScene` 的接口设计（交由 Codex 整合）

为避免与 Codex 正在修改的 `ChunkManager.java` / `TerrainSectionMeshes.java` 发生冲突，透明材质分类与光学描述已作为零冲突独立模块落地。后续接入主渲染管线建议采用以下最小接口：

1. **Pass 0 清玻璃分流（Forge `WorldRendererMixin` + Celeritas `RenderRegionManagerMixin`）**：
   - **关键差异**：`minecraft:glass`、`minecraft:glass_pane`、`IC2:blockAlloyGlass` 在 1.7.10 中位于 **Pass 0 (`cutout` / `cutout_mipped`)**，而非 Pass 1 (`translucent`)。
   - 当 `primaryScene + physicalGlass` 启用时，这些方块不应留在不透明/镂空层（否则会写入宿主不透明深度，挡住后方折射），而应经 `TranslucentMaterialRegistry.resolve(block, meta)` 分流到独立的 Clear Glass 原生网格层，并在 `TerrainAtlas` 中绑定 `profile.toMaterialInfo(...)`（`useDiffuseLayer=true`, `transmittanceTexture=0`）。
   - 注意：`primaryTerrain` 首轮提交会先输出不透明地形底图；若 Pass 0 清玻璃从 `OPAQUE` 迁出到物理透明层，原版不透明层取消后清玻璃会在第二轮（同帧完整场景）与染色玻璃、冰、水一起由 RTX 输出，避免原版镂空清玻璃被重复绘制！
2. **Pass 1 统一规则路由（`WorldRendererMixin` + `CeleritasTranslucentCapture`）**：
   - 将硬编码的 `block == Blocks.stained_glass || block == Blocks.stained_glass_pane` 替换为 `TranslucentMaterialRegistry.resolve(block, meta)`，检查 `match.isEligibleForNativeCapture() && match.expectedRenderPass() == 1`。
   - 对 `CeleritasTranslucentCapture`，同时核对块 6 个面的 `Block.getIcon(side, meta)`（去重），避免多面贴图资源包或工业玻璃顶/侧不同贴图被误判为不完整玻璃而整块回退。
3. **跨介质边界分离（`TerrainScene`）**：
   - 将 `StainedGlassFaces.separateMedia(...)` 替换为 `TranslucentMediaBoundary.separateMedia(...)`，并在 **捕获阶段** 记录邻接介质快照（或在上传阶段统一查询所有物理透明方块），消除玻璃↔水、玻璃↔冰、染色玻璃↔清玻璃/工业玻璃之间的共面 Z-fighting。
4. **`TerrainAtlas` 材质缓存按 `profile.id()` 懒创建**：
   - 用 `Map<String, Material> translucentMaterials` 替代单一 `Material stainedGlass`，按 `profile.toMaterialInfo(nextHash.getAsLong(), texture, pbr.normal(), pbr.emission(), 100f)` 创建并在 `TerrainAtlas.close()` 中统一释放，保证所有材质引用同一套 `RemixTextureStore` 生命周期，资源包重载 (`F3+T`) 时安全先删网格再删材质最后删纹理。
