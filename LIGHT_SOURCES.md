# GTNH 灯具与彩色照明

清单来自本机 GTNH 2.9.0 实例的模组 JAR、英文物品名和随包贴图。带逻辑颜色的首批灯具另核对了实际字节码。表中的颜色接入分为读取灯具状态和从贴图估色两种方式。游戏内照墙效果待 RTX 5070 对照。

| 系列 | 已找到的灯具和发光方块 | 首批 RTX 取色 |
| --- | --- | --- |
| ProjectRed Illumination | 16 色普通及反相方块灯、Fallout Light、笼灯、嵌入灯、吊灯和发光按钮 | 活动状态和颜色索引取自灯具。ForgeMultipart 同一格的发光部件可分别提交。 |
| Computronics | 可由 OpenComputers 等控制的 Colorful Lamp | 读取每盏灯的 RGB555 值。三个通道均为零时移除其光源。 |
| Thaumic Horizons | Wand Focus of Illumination 放置的 16 色光点及太阳变体 | 按世界方块元数据读取与原模组一致的染料色表。 |
| Extra Utilities | 16 色纯色光屏 `ExtraUtilities:greenscreen` | 使用模组按颜色定义的亮度和世界染色。白色最亮，黑色关闭。 |
| Extra Utilities | 16 色染色红石灯 `ExtraUtilities:color_redstoneLight` | 这个版本的染色红石灯常亮。按摆放位置的模组调色板取色，读取方块发光等级。纯黑调色不提交光源。 |
| Chisel | 16 色纯色方块 `chisel:antiBlock` | 按当前资源包贴图取色，贴图无法采样时按 Chisel 使用的元数据顺序读取染料色。黑色关闭，其余在 RTX 中按 4 级亮度提交，Minecraft 方块光照保持原来的行为。 |
| 原版和 Et Futurum | 火把、红石火把、萤石、南瓜灯、红石灯、提灯、灵魂提灯、灵魂火把、海晶灯 | 原版火把和熔岩保留暖色，红石火把使用红光。其余在点亮时从方块图集估色。 |
| Chisel、Ztones、RandomThings | Chisel 六种提灯及萤石变体、Ztones 灯和薄灯板、青金石灯 | 在方块有发光值且能识别贴图时，从对应的点亮面和顶点染色估色。 |
| Botania、Blood Arsenal、Extra Utilities | 烈焰灯、海晶灯、血灯、血火把、注血萤石、水晶吊灯、发光玻璃 | 使用方块图集估色。没有有效灯面贴图时使用现有的通用照明。 |
| AE2、IC2 Nuclear Control | 充能石英灯、活力石英玻璃，白色和橙色 Nuclear Control 灯 | 使用能识别的方块贴图。AE2 机器灯和 GregTech 指示灯继续使用已有的材质自发光与面光源。 |
| Railcraft、Forestry、Thaumcraft、HarvestCraft | 金属及石质提灯、蜡烛、Nitor、奥术灯、浮空蜡烛、染色装饰蜡烛 | 按实际发光值提交。带粒子或只用 TESR 显示的灯，缺少可返回的方块贴图时沿用通用光色。 |
| FloodLights、Galacticraft、GalaxySpace | 电力及非电力泛光灯、紫外灯、荧光灯、弧光灯、萤石火把及星球萤石 | 常规发光方块试用图集估色。具有隐形辅助光格的泛光和弧光灯，方向光束及范围仍待专项接入。 |

## RTX 提交方式

光源从已加载的区块收集，复用 renderer-core 的光源选择和退役机制。灯具颜色以线性 RGB 进入 `LightInfo.radiance`。原版亮度与光源预算继续生效。同一格的多个 ProjectRed 部件按部件槽区分，颜色变化时更新对应光源。Computronics 原模组在修改颜色时触发方块更新，重新构建区块时读取新值。

通用取色在方块图集加载时缓存较亮且可见的像素，后续区块上传按当前方块图标选用对应颜色。资源包重载时重算图集颜色。通用规则按世界方块现有的发光等级提交。纯色光屏、染色红石灯和 Chisel 纯色方块每格最多提交一个光源，布置在外露面外侧，四周完全封闭时跳过。手持灯、掉落物、实体灯、发光粒子和自定义光束留待后续验证与接入。

## RTX 5070 对照

分别用 Forge 与 Angelica，在白墙前并排摆放红、绿、蓝三色 ProjectRed 灯、灵魂提灯和可编程 RGB 灯。核对开关、配色变化、多部件同格、区块卸载及资源包重载。另用只发光的纹理与真实灯具对照，确认材质自发光和场景照明的区别。

补测白色与黑色纯色光屏、橙色染色红石灯及红色 Chisel 纯色方块。核对墙面和天花板摆放、模组染色调整、资源包替换、拆除以及区块边界两侧的光照。
