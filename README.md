# RTX Remix for GTNH

这个客户端移植将 NVIDIA RTX Remix 的路径追踪地形合成到 Minecraft 1.7.10 Forge。当前实测环境是 GTNH 2.9.0、LWJGL3ify 3.0.42、Windows x64、RTX 5070。可以关闭 Angelica，使用 Forge 的区块渲染器。安装 Angelica 时适配的版本是 2.2.43。

## 安装和使用

1. 关闭目标实例，将 `build/libs/rtxremixgtnh-0.1.0-alpha.1.jar` 放进客户端的 `mods` 目录。
2. 从 NVIDIA v0.1.1 发行页取得 Windows 原生运行时所在的发行 JAR。在仓库目录运行脚本，把路径换成实际位置。`-MaterialsZip` 是独立 Forge 路径的可选参数。Angelica 路径从游戏当前资源包读取方块图集。[NVIDIA 发行文件](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/releases/tag/v0.1.1)

```powershell
.\tools\Stage-RemixRuntime.ps1 -GameDirectory "路径\到\.minecraft" `
    -RemixReleaseJar "路径\到\rtx-remix-renderer-0.1.1-202611060211-7d2ba9f.jar" `
    -MaterialsZip "路径\到\RTX-Remix-Materials-0.61.0.zip"
```

3. **零参数开箱即用**：除原生 Vulkan 窗口/帧生成外，主场景（`primaryScene`）、物理玻璃与模组流体（`physicalGlass`、`modFluids`、`celeritasTranslucentProvenance`）、持久地形与箱子（`retainedTerrain`、`retainedChests`）、异步地形解码（`asyncTerrain`）、Angelica 透明/实体仅深度与跳过透明排序（`angelicaTranslucentDepthOnly`、`angelicaEntityDepthOnly`、`skipTranslucentSort`）、诸神锻炉旋转环光追与恒星光源（`godforgeRtx`、`godforgeStarRadiance=18.0`）、进服自动开启（`startOnJoin`）以及旧驱动测试门限（自动生成 `.minecraft/dxvk.conf` 写入 `dxvk.nvidiaMinDriver = 535.00`）均已内置为默认启用，无需额外填写 JVM 参数（任意项仍可用 `-Drtxremix.gtnh.<项>=false` 单独关闭，或用 `-Drtxremix.gtnh.minNvidiaDriver=0.00|default` 调整驱动校验）。进入世界后默认自动开启，也可随时用 `/rtxremix on` / `/rtxremix off` / `/rtxremix status` 控制。
4. 游戏设置中可打开「RTX Remix 设置」，也可在世界里输入 `/rtxremix settings`。保存后写入实例的 `config/rtxremixgtnh-graphics.properties`，启动光追时载入。会话内可用 `/rtxremix preset medium` 临时切换画质。`/rtxremix status` 显示运行时实际采用的画质、超分辨率方式和输入输出尺寸。[NVIDIA RTX Remix 画质设置](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/main/docs/SETTINGS.md)

调整「间接光反弹上限」会进入自定义预设，可设为 3、4、6 或 8 次。自定义反弹上限时，随机提前终止前的最少间接反弹数设为 3。低光适应默认使用增强档，为已经进入洞内的微弱光照保留曝光空间，也可手动恢复标准档。「局部对比度」可切换到增强档，饱和度可以单独调节。

进入世界并启用 RTX 后，设置面板右侧会保留实时游戏画面。左上箭头切换画质、光照、色彩和后期、天空和云雾、水面、材质和植被六页。滑块及开关即时预览，「保存」写入实例配置，「取消」或 Esc 恢复打开时的效果。「本页默认」只重置正在查看的分类，保存前仍可取消。随渲染后端而异的选项会显示为灰色。

「白天阴影补光」控制主世界白天的散射天光强度，默认 300%，100% 对应旧版，0% 关闭补光。补光参与光追的遮挡计算。「暗部亮度」调节色调映射对暗部的提亮幅度，默认 2。「色彩饱和度」默认 120%，100% 保留色调映射后的原始饱和度。切换画质预设时保留这三项。

设置页右侧显示光追内部尺寸和输出尺寸。Minecraft 帧缓冲尺寸不同时会另外显示。用 2560×1440 显示器全屏测试时，DLSS 自动档使用 1485×835 内部渲染，质量档使用 1707×960，DLAA 原分辨率档使用 2560×1440。档位的内部尺寸取决于 GPU 和输出尺寸。开着光追时可用 F11 切换全屏或调整窗口尺寸，Remix 会按游戏帧缓冲的尺寸重建输出。

默认使用 Minecraft 的 OpenGL 窗口。要试用原生 Vulkan 输出，在实例的 `config/lwjgl3ify.cfg` 中把 `window` 段的 `B:borderless` 设为 `true`，再添加 JVM 参数 `-Drtxremix.gtnh.nativePresent=true`。进世界开启光追后，「RTX Remix 设置 → DLSS 帧生成」可选择关闭或 2× 到 6×，并会保存到该实例的画质设置。旧版的 2× 开关会自动读取为 2× 档。GPU 和驱动决定可生效的倍率。RTX 5070 的测试房中，2× 到 6× 均实测到对应的 Vulkan 提交比率，验证覆盖窗口、2560×1440 无边框全屏、切回窗口和退出。[NVIDIA 帧生成参数](https://github.com/NVIDIAGameWorks/dxvk-remix/blob/main/RtxOptions.md)

仅在客户端安装。使用 Angelica 时，`/rtxremix on` 会暂停正在运行的 Iris 光影包，`/rtxremix off` 会按 Iris 保存的配置恢复光影。切换保留 Angelica 的字体和 FPS Reducer。红蓝立体显示需要关闭。运行时使用 NVIDIA 驱动的 Win32 外部内存与时间线信号量扩展。[NVIDIA 运行时要求](https://docs.omniverse.nvidia.com/kit/docs/rtx_remix/latest/docs/changelog/remix-releasenotes.html)

实验分支可添加 JVM 参数 `-Drtxremix.gtnh.retainedTerrain=true`，让 RTX Remix 持久保存 Forge 和 Angelica/Celeritas 的地形实例。进世界后用 `/rtxremix status` 确认 `retained terrain`。移除参数并重启即可恢复逐帧提交。[架构记录](ARCHITECTURE.md) · [对照流程](BENCHMARKS.md)

`-Drtxremix.gtnh.primaryScene=true` 启用 RTX 主场景实验。Forge 普通模式和无 Iris 光影包的 Angelica/Celeritas OpenGL 每个宿主世界帧至多提交一次 RTX 场景。宿主提供地形深度和兼容底图，RTX 输出确认覆盖的地形颜色，并继续提交同帧实体、TESR 和水面。旧参数 `primaryTerrain` 和 `sameFrameScene` 兼容同一模式。用 `/rtxremix status` 查看 `RTX primary terrain frames`、`late raster composites` 和 `deferred water composites`。移除主场景参数并重启可恢复原有混合路径。 [架构记录](ARCHITECTURE.md#rtx-主场景)

使用 Angelica 时，当前方块图集和 Celeritas 网格上的 UV 决定连接纹理。基础材质验证阶段停用旧 RTX 材质档案和附加表面细节。开启主场景后，有完整覆盖且深度一致的地形像素使用 RTX 颜色。覆盖不足、晚画叠层或深度不匹配的像素沿用宿主画面。 [Angelica 验收记录](COMPATIBILITY.md#angelica-2243-连接纹理和颜色归属)

主场景加上 `-Drtxremix.gtnh.physicalGlass=true` 可试用原版玻璃、玻璃板、冰、IC2 强化玻璃以及 BartWorks 硼硅玻璃的物理透射。首轮地形保留无色玻璃的镂空深度，冰、玻璃和水进入同一最终场景。可在 `config/rtxremixgtnh-translucent.properties` 设置 `enableIndustrialGlass=false`，资源重载后恢复工业玻璃的宿主绘制。BartWorks 同一系列会跨档位剔除内侧面，任一档位退出物理采集时，该系列整体交给宿主绘制。游戏内光学效果待 RTX 5070 验证。 [透明材质说明](ARCHITECTURE.md#物理透明材质)

在主场景模式中加上 `-Drtxremix.gtnh.captureFirstPerson=true`，可将标准第一人称手臂及手持物中可采集的模型和 Tessellator 几何同帧提交给 RTX。`/rtxremix status` 中的 `first-person parts` 统计已提交部件。游戏画面继续保留原版手持物与第一人称叠层，RTX 5070 游戏验证待完成。

在主场景模式中加上 `-Drtxremix.gtnh.captureAe2=true`，可试用首批 AE2 智能线缆和 ME 接口采集。带伪装板、未知部件或动态 TESR 的总线保留原版绘制。Angelica 2.2.43 使用自己的主线程延迟绘制采集总线状态。游戏内覆盖待 RTX 5070 验证。 [AE2 接入说明](AE2_MODEL_CAPTURE.md#5-renderer-next-接入)

Angelica/Celeritas OpenGL 的标准缓存掉落物与手持装备也可提交到主场景。`/rtxremix status` 的 `instanced template parts` 统计已提交的缓存部件。现有物品颜色和附魔叠层保留。 [实机验收清单](COMPATIBILITY.md)

可独立添加 `-Drtxremix.gtnh.asyncTerrain=true`，把 Forge 和 Celeritas 顶点解码交给后台 worker。`/rtxremix status` 会显示正在转换或等待上传的 `async sections` 数量，以及等待区块重建的 `deferred captures` 数量。

Angelica 2.2.43 可用 `-Drtxremix.gtnh.angelicaChests=true` 试用普通箱、双箱和末影箱的光追合成，待 RTX 5070 实机验证。可叠加 `-Drtxremix.gtnh.retainedChests=true` 测试持久实体部件。

RTX 5070 实机验证和后续开发要求见 [接手清单](PROGRESS.md#接手清单)。

## 当前渲染范围

- 关闭 Angelica 时，从 Forge 的区块网格采集不透明与镂空地形。Angelica 路径读取 Celeritas 的 Compact 和 Vanilla-like 格式。光追覆盖客户端已经建立网格的区块，近处优先上传。网格上传完成前用游戏画面补齐，合成时按深度验证对应的光追像素。
- 地形使用游戏当前的方块颜色图集。草和树叶的生物群系颜色来自区块顶点，提交时与贴图颜色相乘，并保留旧版镂空贴图的透明裁切。独立 Forge 路径的可选材质包提供 LabPBR 法线、粗糙度、金属度和自发光。该路径为有对应贴图的旧版方块载入 64× 配色和附加贴图，玩家选择的资源包仍具优先级。RTX Remix Materials 的作者为 NVIDIA，按 CC BY 4.0 提供。[上游材质文档](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/main/docs/RESOURCE_PACKS.md)
- Forge 的树叶、薄植被和藤蔓会使用单独的散射材质。树叶区块段离相机至少 72 格时使用实心轮廓，靠近至 64 格时恢复镂空。草和藤蔓采用镂空纹理。已在 GTNH Continents 生成的神圣之泉、北方森林和雨林检查过群系着色与镂空渲染。[上游地形散射](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/main/renderer-core/src/com/nvidia/rtxremix/minecraft/texture/BlockTextureManager.java)
- 主世界使用 NVIDIA 的大气散射模型绘制昼夜天空。太阳轨迹倾斜 35°，天空、直射光与反射使用同一方向。白天的天空散射光参与场景照明，并受方块遮挡。开启 Minecraft 的「云」选项后，主世界会将社区版体积积云、卷云和雨云合成到 512×256 的天空贴图，并将同一张贴图异步传给 RTX Remix，用于环境光和水面反射。云层遮住背景中的太阳、月亮和星点。专用维度天空、云渲染器和原版降水保留原有兼容路径。[社区版云层](https://github.com/CuteEthanLeo/rtx-remix-minecraft-ce/blob/main/COMMUNITY.md)
- 太阳高度超过约 8° 时，主世界按体积云密度生成随风移动的遮挡网格，附近加载地形的云影由 RTX 光线计算。关闭 Minecraft 的「云」选项会同时关闭云层和云影。
- 已上传的区块最多提交 256 个方块光源，优先保留玩家附近的光源，其余名额分散到不同区域。火把与熔岩使用暖光。
- 主世界露天视角下，远处的光追地形和水面随距离向对应方向的天空颜色过渡。雨雾更浓，近处表面和没有天空光的洞穴保留原有照明。
- Forge 路径支持水面上方的原版静水和流水的 RTX 反射、折射。寒冷与沼泽群系采用各自的透光材质，地形深度保留前景玻璃和水中实体。Angelica 2.2.43 可用 `-Drtxremix.gtnh.celeritasWater=true` 单独试用该功能，仍待 GPU 验证。潜水和其他模组流体沿用游戏渲染。可用 `-Drtxremix.gtnh.disableWater=true` 关闭 RTX 水面。
- 采集区域所用的动画颜色贴图会随方块图集更新。独立 Forge 路径的 LabPBR 附加贴图使用图集载入时的版本。该路径也可为部分原版石材和木材、GT 机器外壳及 AE2 面板生成浅表面法线和粗糙度，并按箱子类型设置粗糙度。
- Forge 路径下的 GT 和 AE2 机器参与光追表面照明，重叠的面板贴图保留原有叠层顺序。普通箱子、末影箱和 Iron Chests 不透明箱子的盖子、箱体和锁扣也使用光追表面照明。测试房用前后火把对照验证了 LV 磨粉机、组装机、卷板机、AE2 控制器、普通箱子、末影箱、铁箱和金箱的受光，同时检查了机器图标和铁箱开盖。水晶箱及其陈列物品、玻璃、通用实体、手持物、粒子和界面继续使用游戏渲染。
- GregTech 机器的彩色发光叠图和 AE2 控制器的指示灯贴图提供自发光，颜色来自当前贴图的发光像素。内置遮罩随动画帧更新。独立 Forge 路径会读取材质包镜面附加贴图中的 LabPBR 自发光通道。[LabPBR 材质标准](https://shaderlabs.org/wiki/LabPBR_Material_Standard)
- 已放置的 ProjectRed、Computronics 和 Thaumic Horizons 灯具向 RTX 提交各自的灯光颜色。其他有发光值的方块从当前图集的亮面估色。 [GTNH 灯具清单与测试范围](LIGHT_SOURCES.md)

## 构建

使用 JDK 25 启动 Gradle。构建使用 JDK 21 和 Azul JDK 8，模组输出 Java 17 字节码。

```powershell
.\gradlew.bat build
```

可以通过 `-PgtnhGameDir` 和 `-PprismLibraries` 指定本机 GTNH 游戏目录和 Prism 的 LWJGL 库。单元测试覆盖 Forge 及两种 Celeritas 顶点布局转换。

NVIDIA v0.1.1 的 Java facade 来自提交 `7d2ba9f18415a6b518b9824a3b8faa79da0d96ac`。`GlInterop.java` 在该版本基础上适配了 Forge 的日志与 LWJGL3 API。许可证和上游声明见 `LICENSE`、`NOTICE`、`THIRD_PARTY_NOTICES.md`。
