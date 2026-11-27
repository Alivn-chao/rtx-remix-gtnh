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
| GregTech (`gregtech-5.09.54.265.jar`) | `gregtech:gt.blockglass1` | `0` (`GlassPHResistant`) | 1 | 0 (Cube) | `gtnh:gt_chemical_glass` (IOR 1.52, `useDiffuseLayer=true`) |
| GregTech | `gregtech:gt.blockglass1` | `1` (`GlassUVResistant`) | 1 | 0 (Cube) | `gtnh:gt_uv_glass` (IOR 1.54, 抗紫外琥珀透射) |
| GregTech | `gregtech:gt.blockglass1` | `2..3` (Infinity / Quark) | 1 | 0 (Cube) | `gtnh:gt_exotic_glass` (IOR 1.65, 图集透射+自发光) |
| GregTech | `gregtech:gt.blockglass1` | `4` (`Hawking_Glass`) | 1 | 0 (Cube) | `gtnh:gt_hawking_glass` (IOR 1.70, 图集透射+自发光) |
| GregTech | `gregtech:gt.blockglass1` | `5, 7..9` (Nanite/Exo/Nanochip/EM) | 1 | 0 (Cube) | `gtnh:gt_shielding_glass` (IOR 1.58, 图集透射+自发光) |
| GregTech | `gregtech:gt.blockglass1` | **`6` (`Spinmatron_Chamber_Grate`)** | 1 | 0 (Cube) | **显式排除 (`MaterialClass.CUTOUT`)** — 实为腔室格栅，非玻璃！ |
| GregTech | `gregtech:gt.blockglass1` | **`10` (`ReinforcedGlass`)** | 1 | 0 (Cube) | `gtnh:gt_reinforced_glass` (IOR 1.52, `useDiffuseLayer=true`, `ore:glassReinforced`) |
| GregTech | `gregtech:gt.blocktintedglass` | `0..15` (16色 EV 工业染色玻璃) | 1 | 0 (Cube) | `gtnh:gt_tinted_industrial_glass` (IOR 1.52, 图集透射, distance 0.40) |
| BartWorks (内嵌于 GT JAR) | `bartworks:BW_TieredGlass` | `0..5` (HV..UV 硼硅玻璃) | 1 | 0 (Cube) | `gtnh:bw_borosilicate_glass` (IOR 1.47, 真实硼硅玻璃折射率) |
| BartWorks | `bartworks:BW_TieredGlass` | `6..10` (UHV..UXV 强化硼硅) | 1 | 0 (Cube) | `gtnh:bw_high_tier_borosilicate_glass` (IOR 1.56, 图集透射+自发光) |
| BartWorks | `bartworks:BW_ExtraGlass` | `0` (`ThoriumYttriumGlass`) | 1 | 0 (Cube) | `gtnh:bw_borosilicate_glass` |
| BartWorks | `bartworks:BW_ExtraGlass` | `1..5` (Transparent 强化硼硅) | 1 | 0 (Cube) | `gtnh:bw_transparent_borosilicate_glass` (IOR 1.54, `useDiffuseLayer=true`) |
| GTNH-Lanthanides (GT JAR) | `gtnhlanth:casing.shielded_accelerator_glass` | `0` | 1 | 0 (Cube) | `gtnh:gt_shielding_glass` (IOR 1.58) |
| IC2 (`industrialcraft-2-2.2.828`) | `IC2:blockAlloyGlass` | `0` | **0** | 0 (Cube) | `gtnh:ic2_reinforced_glass` (IOR 1.54, `useDiffuseLayer=true`, Pass 0) |
| AE2 (`appliedenergistics2-rv3-beta-1095`) | `appliedenergistics2:tile.BlockQuartzGlass` / `BlockQuartzLamp` | `*` | 0 | 自定义 ISBRH (`RenderQuartzGlass`) | `CUSTOM_CTM_HOST_FALLBACK`（已预备 `gtnh:ae2_quartz_glass` IOR 1.544） |
| TecTech (GT JAR) | `tectech:tile.quantumGlass` / `spatiallyTranscendentGravitationalLens` | `*` | 1 | 自定义 (`RenderDoubleSidedGlass`) | `CUSTOM_CTM_HOST_FALLBACK`（双面自定义渲染器，先安全保留宿主） |
| EnderIO (`EnderIO-2.10.51`) | `EnderIO:blockFusedQuartz` | `*` | 1 | 自定义 `renderId` | `CUSTOM_CTM_HOST_FALLBACK` |
| Railcraft (`Railcraft-9.17.36`) | `Railcraft:glass` | `0..15` | 1 | 自定义 CTM (`RenderBlockStrengthGlass`) | `CUSTOM_CTM_HOST_FALLBACK` |
| Chisel (`chisel-2.17.34`) | `chisel:glass`, `glass2`, `glass_pane`, `ice` | `*` | 0 / 1 | 自定义 CTM (`renderCTMId` / `RendererCTMPane`) | `CUSTOM_CTM_HOST_FALLBACK` |
| AE2FC / OpenBlocks / BC / TiC | `ae2fc:certus_quartz_tank`, `OpenBlocks:tank`, `BuildCraft\|Factory:tankBlock`, `TConstruct:LavaTank` | `*` | 1 | TESR / 自定义流体渲染 | `TANK_OR_TESR_HOST_FALLBACK`（保护内部动态流体液面） |
| IronChests (`IronChest-6.1.13`) | `IronChest:BlockIronChest` | **`5`** (Crystal Chest) | 1 | TESR | `TANK_OR_TESR_HOST_FALLBACK`（保护箱内展示物品） |
| 模组流体 | 石油、蒸汽、XP 液、熔融金属等 | `*` | 1 | 流体渲染器 | 默认 `HOST_RASTER`；支持用户在配置中用 `fluid.<name>=<profile>` 显式映射 |

> **注**：`tools/New-TransparencyTestRoom.py` 第 23 行将 `gregtech:gt.blockglass1` 默认 `meta=0` 标记为 `"reinforced"`。经字节码核实，`meta=0` 实际是 `GlassPHResistant`（耐酸碱玻璃），真正的 `ReinforcedGlass` 是 `meta=10`（IC2 强化玻璃为 `IC2:blockAlloyGlass`）。新建的 `tools/New-TranslucentValidationSuite.py` 已同时包含 `meta=0, 1, 2, 6(格栅对照), 10` 及 `IC2:blockAlloyGlass`。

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
