<p align="right">
  <a href="Entity-Dynamic-PBR-Surface">English</a> | <strong>简体中文</strong>
</p>

# 实体动态 PBR 与多材质表面分层指南

> **纯运行库说明**：**LumenFX `0.4.7`** 在 Minecraft `1.20.1`、`1.21.1`、`26.1.2`、`26.2` 与 `26.3` 上提供实体动态 PBR 渲染管线与客户端扩展接口（`EntitySurfaceOverlays` / `EntitySurfaceStateProvider` / `WorldSurfaceOverlay`），不含具体天气或玩法代码。需要自动降雨、环境湿度或世界表面覆盖层的模组可直接实现这些接口。

## 运行前提与主流光影配置

- **实体表面材质与衣物滴落**：需要安装 **Iris（Forge `1.20.1` 使用 Oculus）** 及支持实体材质的兼容光影；单独安装 LumenFX 时默认仅启用资源包或模组显式声明的作者配置，玩家可按需启用内置原版实体包或调整 `config/lumenfx/entity-surfaces.json`。
- **主流光影推荐设置**（修改后重载光影生效）：
  - **Complementary Reimagined**：在资源包支持中选择 **labPBR**（`RP_MODE=3`）；
  - **Photon**：同时开启 **Normal Mapping** 与 **Specular Mapping**；
  - **BSL**：开启 **Advanced Materials** 并选择 **labPBR 1.3**（`MATERIAL_FORMAT=1`）；
  - **iterationRP**：开启实体法线/镜面 PBR 支持即可直接生效。
- **实体自发光饰件**：发光部件（如 YSM 的 `ysmGlow` 组）仍由原模型渲染器直接提交至光影的发光通道，LumenFX 保留其原始自发光路由，光晕强度与色调由当前光影决定（参考 [YSM 模型制作](https://ysm.cfpa.team/wiki/tph2yetr/) · [Iris PBR 规范](https://shaders.properties/current/how-to/pbr_standards/)）。
- **Minecraft `26.3` 光影提示**：当前实体材质光影适配面向 **Iris `1.11.x`** 的 OpenGL 路径；Iris `1.12.3` 重写后的 Vulkan 渲染后端尚需另行适配（详见 [Iris 1.12.3 版本说明](https://modrinth.com/mod/iris/version/fvZhQOqk) 与 [NeoForge 渲染接口变更](https://github.com/neoforged/NeoForge/pull/3619)）。

---

## 核心能力总览

1. **原生像素零超分 + 屏幕片元级无限精度演算（`per_fragment_4k`）**
   - 无论 `64×64` 原版像素风还是 `512×512+` 高清角色贴图，基础颜色一律支持以 `GL_NEAREST`（`crisp_pixel_albedo: true`）锐利采样并规避未预乘 Mipmap 镂空暗边；水滴、蜿蜒水痕与多材质高光则在屏幕片元级实时演算，不受原贴图分辨率束缚。
2. **十类材质分区**
   - 用 `surface_zones` 的 Alpha 通道（`zones.a * 255`）指定材质。LumenFX 的 GLSL 着色器使用片元法线分别计算发丝、皮肤、眼睛、织物和清漆等表面的受光。支持的 Unreal 材质参数和烘焙贴图可作为输入，任意材质节点图需要先烘焙。
3. **开放的动态表面状态管线（湿润、微珠、涉水、霜冻与光泽）**
   - 着色器支持外部传入 `wetness`、`rainExposure`、`submersion`、`dropletActivity`、`soakedHeight`、`rainWetness`、`sheenBoost` 与 `frostLevel` 等连续参数，也支持用 `/lumenfx surface debug` 和 `MaterialSlotParameters` 在静态场景中直接调试效果。
4. **跨骨骼/跨 UV 接缝的连通表面焊接（`block_merge`）**
   - 面向分块建模的衣物、靴筒、袖套与护甲，支持在资源包或 Java API 中声明视觉连通组（`surface_groups`），在绑定姿态下自动拟合连续曲率法线并将水珠与织纹映射到实体空间，让临近面片共享湿润图样。原绘明暗、几何台阶和骨骼的独立动画都会保留。
5. **运行时重力流向图自动烘焙（基岩方块 & 任意三角网格）**
   - 除直接提供预烘焙 `flow_map` 外，只需在配置中声明 `textures.bedrock_geo`，LumenFX 即可在资源重载时自动投影站立重力 `-Y` 方向与朝上暴露度并上传 GPU；自绘三角网格渲染器也可调用 `EntityGravityFlowBaker.bakeTriangleMesh` 与 `RuntimeFlowMapRegistry.registerApiBaked` 接入。
6. **Unreal 材质参数与烘焙贴图**
   - 可在 JSON 中编写 `"ue5_material"`，也可通过 `UnrealMaterialProfileBridge` 从 `.uasset` 和配套 `.uexp` 读取支持的标量和向量参数。材质图表达式可在 Unreal Editor 中求值并烘焙为贴图，再通过 glTF 导入。[Unreal 烘焙流程](UE-Entity-Material-Baking.md)

---

## 表面状态、出水点与客户端扩展接口

### 1. 表面状态分层与材质覆写
- **状态由调用方或扩展模组提供**：LumenFX 默认以干态基准（全部状态为 `0`）求值，按顺序叠加：`WorldSurfaceOverlay.sampleBaseEntityState(...)`（可选环境基准）→ 客户端调试覆写（`/lumenfx surface debug`）→ `MaterialSlotParameters` 标量覆写（`SurfaceWetness`、`SurfaceRainExposure`、`SurfaceDropletActivity`、`SurfaceSheenBoost`、`SurfaceFrost`）→ 注册的 `EntitySurfaceStateProvider`。
- 静态场景里只调湿润度不会凭空触发外部水滴或降雨；完整的物理天气、降雨追踪、屋檐滴水等行为由接入接口的客户端模组自行实现。

### 2. 衣物出水点配置（`wetness.runoff_outlets`）
在材质配置的 `wetness` 对象中，作者最多可声明 4 个自定义出水点，供支持离体水滴的客户端扩展精确锚定袖口、裙摆或配饰最低垂缘：
- `x`（横向）与 `z`（前向）以实体碰撞箱宽度与深度为单位（范围 `-2..2`），随实体朝向旋转；`y` 从脚底起算，以碰撞箱高度为单位（范围 `0..2`）。
- 填写可选字段 `socket` 时，优先读取 `VfxBoneSocketRegistry` 逐帧上报的动态骨骼世界坐标，未命中时自动回退至 `x/y/z` 相对坐标。
- 若希望仅保留表面湿膜而不产生表面水珠与离体滴落，将 `wetness.droplet_strength` 设为 `0` 即可。

```json
{
  "wetness": {
    "runoff_outlets": [
      {"x": -0.55, "y": 0.47, "z": 0.08, "socket": "left_cuff"},
      {"x": 0.55, "y": 0.47, "z": 0.08, "socket": "right_cuff"}
    ]
  }
}
```

### 3. 客户端扩展 Java API（`EntitySurfaceStateProvider` / `WorldSurfaceOverlay`）
- **仅改实体表面状态**：用 `EntitySurfaceOverlays.registerStateProvider(...)` 注册 `EntitySurfaceStateProvider`，按实体返回调整后的 `EntitySurfaceState`（例如技能结霜、药水湿身、自定义天气湿润）。
- **自定义世界覆盖层与环境追踪**：需要自己做世界空间水效、表面覆盖层或环境状态追踪并在 `LumenGpu` 上绘制（同时自动适配 Iris 合成后阶段与折射场景色拷贝）的客户端模组，可以实现 `WorldSurfaceOverlay` 并通过 `EntitySurfaceOverlays.registerWorldOverlay(...)` 注册：

```java
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceOverlays;
import com.kltyton.lumenfx.api.client.surface.WorldSurfaceOverlay;

WorldSurfaceOverlay overlay = new WorldSurfaceOverlay() {
    @Override
    public void onClientTick(Minecraft client, boolean entitySurfacesEnabled) {
        // 更新模组自己的客户端模拟状态
    }

    @Override
    public void onRenderWorld(WorldRenderContext context) {
        // 使用 context.modelView() / projection() / target() / copySceneColor(encoder)
        // 在 LumenGpu 上提交自定义绘制
    }
};
EntitySurfaceOverlays.registerWorldOverlay(overlay);
// 卸载时注销：EntitySurfaceOverlays.unregisterWorldOverlay(overlay);
```

- 扩展若希望为无专属配置的实体启用默认回退，可覆写 `includeUnprofiledEntities()`（状态变更后调用 `EntitySurfaceOverlays.refreshWorldOverlayFallback()`）；玩家在 `config/lumenfx/entity-surfaces.json` 中配置的 `OFF` 与实体/UUID 排除规则始终拥有最高优先级。旧版 `config/lumenfx/block-rain.json` 已移除。

---

## 资源包 Profile 配置格式

将材质配置文件放入资源包或模组资源目录 `assets/<命名空间>/lumenfx/entity_surfaces/*.json`：

```json
{
  "priority": 20,
  "resolution": 1024,
  "crisp_pixel_albedo": true,
  "droplet_style": "high_res_smooth",
  "pixel_grid_size": 256,
  "targets": {
    "entities": ["minecraft:player", "minecraft:armor_stand"],
    "textures": ["my_pack:textures/entity/character.png"],
    "texture_prefixes": ["my_pack:textures/entity/characters/"],
    "match_player_skins": false,
    "match_custom_player_models": false
  },
  "textures": {
    "normal": "my_pack:textures/entity/character_n.png",
    "specular": "my_pack:textures/entity/character_s.png",
    "surface_zones": "my_pack:textures/entity/character_zones.png",
    "flow_map": "my_pack:textures/entity/character_flow.png",
    "bedrock_geo": "my_pack:geo/character.geo.json"
  },
  "material": {
    "preset": "waxed_canvas",
    "static_sheen_scale": 1.0,
    "normal_compensation": 1.18
  },
  "ue5_material": {
    "uasset": "my_pack:ue5/mi_character.uasset",
    "shading_model": "SubstrateSlab",
    "hair_angel_ring": 1.15,
    "face_sss": 1.10,
    "stocking_sheer": 1.05,
    "satin_reflect": 1.15,
    "fuzz_amount": 1.05,
    "roughness": 0.62,
    "clear_coat": 0.25,
    "clear_coat_roughness": 0.12,
    "anisotropy": 0.35,
    "specular": 0.5,
    "subsurface_tint": [1.0, 0.76, 0.68]
  },
  "wetness": {
    "enabled": true,
    "max_darkening": 0.44,
    "saturation_boost": 0.28,
    "wet_smoothness_target": 0.90,
    "wet_f0": 0.068,
    "droplet_scale": 26.0,
    "droplet_strength": 1.32,
    "droplet_speed": 0.42,
    "micro_droplet_scale": 82.0,
    "streak_strength": 0.92,
    "droplet_refraction_darken": 0.30,
    "stain_contrast": 0.56
  }
}
```

> **自动烘焙提示：** 若省略 `textures.flow_map` 但提供了 `textures.bedrock_geo`，LumenFX 会在资源重载阶段自动基于基岩 `.geo.json` 烘焙站立重力流向与朝上暴露贴图并提交至 GPU。

### 可选材质预设与 UE 标量输入

没有原生 LabPBR 高光贴图时，可将 `material.preset` 设为 `velvet`、`waxed_canvas` 或 `glazed_ceramic`。即使没有 `surface_zones` 贴图，每种预设也有独立的着色器响应：天鹅绒具有柔和掠射绒面光和细微绒毛法线；蜡布具有经纬织纹起伏与不连续疏水蜡膜；釉面陶瓷由光滑电介质基面与独立的紧致清漆高光组成。显式设置的 `clear_coat_roughness` 会同时控制清漆高光及其纹理空间平滑度近似值。原生或作者提供的 LabPBR 贴图仍优先于这些预设回退。

内置的 [`llama_decor_waxed_canvas.json`](../../examples/vanilla-entity-surfaces/assets/lumenfx/lumenfx/entity_surfaces/vanilla/fabric/llama_decor_waxed_canvas.json) 展示了限定范围且实际可见的原版用途。它只匹配羊驼装饰毯贴图：1.21.2 之前的 `textures/entity/llama/decor/` 路径，以及新版 `textures/entity/equipment/llama_body/` 路径；不会把布料预设套到羊驼毛皮上。天鹅绒和釉面陶瓷适合放在本地材质预览小样或相符的作者表面上对照，不要套用到整只动物。物品 atlas 的 sprite ID 不是实体贴图匹配目标。

在 `ue5_material` 中，`roughness` / `base_roughness` 控制干燥基面的粗糙度，不会改写独立的 `wetness.wet_smoothness_target`。`clear_coat`、`clear_coat_roughness`、`anisotropy` 与 `specular` 分别驱动各自的着色输入。纹理空间 LabPBR 烘焙会将清漆折入有效平滑度；LabPBR 没有视线方向通道，因此方向性各向异性高光和布料纤维高光仅在逐片元路径可用。省略 UE 输入时保留所选预设的基面响应。既有 UE 标量名称（如 `satin_reflect`、`fuzz_amount`、`hair_angel_ring`）维持原语义。

---

## `surface_zones` 通道规范与 10 类材质 ID

| 通道 | 物理含义 |
| :---: | :--- |
| **R** | 吸湿变暗权重（`0..1`） |
| **G** | 疏水聚珠权重（`0..1`） |
| **B** | 织物 / 表面微粗糙法线强度（`0..1`） |
| **A** | **材质类别 ID**（`0..255`，按最近档位匹配下表） |

| `zones.a` | 材质类别 | 光学着色模型与干湿响应 |
| :---: | :--- | :--- |
| `10` | **面颊与眼睛** | `baseSpec.r >= 0.55` 时显示虹膜焦散和清晰的角膜高光。低于此值时使用 Burley 漫反射和偏暖的次表面散射。两者都不产生水珠。 |
| `36` | **裸露皮肤** | 暖蜜桃边缘次表面散射搭配润泽微珠，零吸湿发黑 |
| `62` | **发丝** | 近似 Marschner 模型中的表面反射、逆光透射和内部二次反射（`R`、`TT`、`TRT`）。 |
| `88` | **软棉 / 针织布料** | 哑光多孔吸湿（湿态深饱和压暗）搭配柔和 Charlie 绒毛边缘光 |
| `114` | **缎面与防水尼龙** | 透明涂层和各向异性 GGX 高光沿织纹展开。疏水表面会形成边界清楚的水珠。 |
| `140` | **半透尼龙 / 丝袜** | 沿用原贴图的颜色、膝部明暗与透明度。掠射角的纱线覆盖略深，纤维沿织向反光；浸湿后水膜和水珠产生局部高光。 `stocking_sheer` 越高，纱线对底色的遮盖越轻。 |
| `166` | **虹彩薄膜** | 薄膜干涉移色搭配高镜面光泽 |
| `182` | **光滑 PVC / 胶感漆皮** | 洁净无噪点漆面双叶 ClearCoat 高光，掠射角保留清晰菲涅尔反射 |
| `200` | **细腻真皮皮革** | 自然大尺度柔顺微褶搭配温润半哑油光 |
| `222` | **锻造拉丝金属** | 方向性拉丝底感、零湿态发黑，破散水膜凸显镜面水珠 |

---

## 连通块表面合并与跨骨骼连续反光（`block_merge`）

在方盒与基岩模型中，为了实现自然的肢体弯曲与外轮廓造型，角色的一只袖套、一双过膝靴或一套分段护甲往往会被拆成多个相邻立方体并分配到不同骨骼与 UV 岛。默认情况下，每个立方体会按自身平面法线独立受光，在分块边缘容易出现明显的高光断层。

LumenFX 提供默认关闭的 **`block_merge`** 机制：作者只需按外观归属声明连通分组（`surface_groups`），引擎即可在绑定姿态下自动识别接触面并烘焙跨越 UV 岛边缘的连续曲率法线，同时将水珠与织纹映射到实体局部空间。同组部件可以共享高光过渡与雨痕坐标，并继续使用原有骨骼动画。

### 配置文件示例（以左右过膝漆皮靴为例）

```json
{
  "textures": {
    "normal": "example:textures/entity/boots_n.png",
    "connected_normal": "example:textures/entity/boots_connected_n.png",
    "surface_zones": "example:textures/entity/boots_zones.png",
    "bedrock_geo": "example:models/entity/boots.geo.json"
  },
  "block_merge": {
    "enabled": true,
    "scope": "bone_chain",
    "smooth_connected_normals": true,
    "continuous_droplets_and_weave": true,
    "respect_material_zones": true,
    "surface_groups": [
      {"bones": ["right_boot_shaft", "right_ankle", "right_foot"], "material_ids": [188, 182]},
      {"bones": ["left_boot_shaft", "left_ankle", "left_foot"], "material_ids": [188, 182]}
    ],
    "bake_merged_normal": true,
    "surface_curvature": 0.707,
    "world_surface_scale": 1.0
  }
}
```

> 将示例中的骨骼名替换为实际模型中的骨骼名。左右对称部位（如左袖与右袖、左靴与右靴）即使共用相同的材质 ID，也应分别拆成独立分组，避免互不相连的部位误合并；饰边、扣具、皮肤与尼龙袜等异质区域保留各自的材质 ID 即可自动隔绝边界。

### 核心字段说明

- **`scope`（连通检索范围）**：`same_bone` 仅合并同一骨骼内的相邻块；`bone_chain` 允许同一肢体链上的邻接骨骼跨骨连通；`all_connected` 按整个模型的空间邻接关系自动聚类。无论何种模式，均只连接实际几何接触的块面。
- **`surface_groups` / `bone_groups`**：每条 `surface_groups` 取指定骨骼列表与分区图 Alpha 整数 ID 的交集，同一“骨骼 + 材质区”组合仅归属一个分组；无分区图时可改用 `bone_groups` 按骨骼分组。若希望靴筒与鞋面呈现完全统一的漆面质感，两处镜面图与分区图 RGB 参数应保持一致。
- **`textures.normal` / `textures.connected_normal`** 分别指定分块与连通时使用的法线图。显式关闭合并后回到分块法线图。两张图共用一套 UV 和 LabPBR 通道布局。启用 `material.native_labpbr` 时优先采用当前资源包提供的原生法线。
- **`bake_merged_normal` 与 `surface_curvature`** 控制连通法线烘焙。已启用合并并提供 `textures.bedrock_geo` 的配置可以省略 `textures.connected_normal`。未提供普通法线，或显式开启 `bake_merged_normal` 时，LumenFX 会为连通状态生成法线。R/G 通道记录曲率，A 通道记录中性视差高度。烘焙输入无法读取时回到分块法线。
- 合并生效时，`continuous_droplets_and_weave` 把织纹放在实体局部空间。活动表面的水珠默认跟随贴图，合并组只决定连贯的材质与光照范围。
合并法线按配置的 `resolution` 烘焙，最长边最多为原 UV 图集的四倍。对于采用窄 UV 岛的袖片，256 像素原图可配 1024 像素法线，无需放大角色的底图。

- `world_surface_scale` 控制每单位长度的投影密度。它会影响实体空间织纹和显式开启的刚性水珠投影。默认随动画移动的水珠使用 `wetness.uv_pattern_scale` 调节间距。

### 进阶表面精细化选项

- **反光的平滑度**由 `material.normal_filter` 控制。默认 `"linear"` 在相邻法线之间插值，适合漆皮和抛光金属。选择 `"nearest"` 会保留每个纹素的方向，让高光呈现像素感。Java 端可调用 `builder.normalFilter(NormalMapFilter.NEAREST)`。两种模式都遵守 `shape_normal_lighting`，不会修改底色、材质编号、流向图或水滴风格。只需干态材质时无需安装供水模组。
- 对有法线图的材质，`material.height_scale`（`builder.heightScale(1.0f)`）按比例缩放 LabPBR 的凹陷深度。默认 `1` 保留原图，`0` 为平面。它不会缩弱法线、改变底色或接管光影设置。制作薄涂层时，先核实法线图的 Alpha 确实表示高度。
- **外形法线照明（`material.shape_normal_lighting`）**：当法线图用于表达整件衣物或肢体的宏观轮廓时，可在 `material` 中开启 `"shape_normal_lighting": true`（Java 端调用 `EntitySurfaceProfile.Builder.shapeNormalLighting(true)`，默认 `false`）。在支持该特性的光影（如 iterationRP）下，漫反射与阴影入射会采用平滑外形法线，而水珠与织纹继续叠加在细节法线上，从而获得更连贯的立体明暗过渡。
- **底色预画高光替换（`textures.albedo_override`）**：若原模型贴图上已手绘了较重的固定高光或块面明暗线，启用平滑法线后这些笔触仍会透过底色显现。作者可通过 `textures.albedo_override` 提供一份仅弱化手绘高光的同分辨率替代底色，未配置时默认使用模型原贴图；`crisp_pixel_albedo` 同样作用于替代底色。
- **独立控制水珠空间与密度（`wetness.entity_space_pattern` / `wetness.uv_pattern_scale`）**：
  - 动画模型默认按渲染三角形上的 UV 锚定水珠和湿痕。待机、挥臂、弯腰或跳跃时，附着点随衣料变形。水仍可沿流向图滑下。重叠 UV 会重复同一图案，贴图断岛处需检查接缝。
  - `wetness.entity_space_pattern: true`（`entitySpacePattern(true)`）单独启用实体空间织纹。旧包若要让水也跨岛投影，需显式设置 `wetness.body_projected_water: true`（`bodyProjectedWater(true)`）。该投影随实体根节点运动，适用于刚性外壳。独立活动的袖口或裙摆请保留默认值 `false`。
  - `wetness.combined_parallax_height`（`combinedParallaxHeight(true)`）默认关闭。光影的视差探测读取基材高度，最终着色仍包含水珠的法线、折射和高光。需要水膜也影响视差步进时再开启，并在近景转动视角检查开销。
  - 实际滴离衣料的位置由 `wetness.runoff_outlets` 控制。需要跟随骨骼时，指定模型渲染器逐帧上报的 `socket`。没有挂点的出口只能按实体位置和朝向推算。
  - `wetness.uv_pattern_scale`（Java：`uvPatternScale(float)`，默认 `1.0`）用于在 UV 图集排布较紧凑时微调 UV 模式下的水珠间距，数值越大水珠越细密。

### Java 运行时烘焙与覆写 API

```java
var config = SurfaceBlockMergeConfig.builder()
        .enabled(true)
        .respectMaterialZones(true)
        .addSurfaceGroup(
                java.util.List.of("right_boot_shaft", "right_ankle", "right_foot"),
                java.util.List.of(188, 182))
        .build();

var normalId = EntitySurfaceOverlays.bakeMergedBedrockNormalMap(mapId, geoJson, config, zonesId, 512);
if (normalId != null) {
    var profile = EntitySurfaceProfile.builder(profileId)
            .addTexture(albedoId)
            .normalMap(normalId)
            .surfaceZonesMap(zonesId)
            .blockMerge(config)
            .build();
    EntitySurfaceOverlays.registerProfile(profile);
}
```

- `bakeMergedBedrockNormalMap` 提供无分区图（4 参数）与带分区图资源 ID（5 参数）两种重载，成功时返回已注册可直接绑定的法线资源 ID，失败时返回 `null`；非基岩自绘三角网格可调用 `bakeMergedMeshNormalMap` 使用同一套分组与材质边界规则。
- 运行期调试可通过 `/lumenfx_surface merge on|off|auto` 实时切换对比；Java 端调用 `EntitySurfaceOverlays.setBlockMergeOverride(profileId, config)` 可针对单个 Profile 覆盖合并设置（`profileId` 传 `null` 为全局覆写，`config` 传 `null` 为清除覆写）。

---

## 内置可选原版实体材质包与 LabPBR 叠层协作

在游戏内资源包菜单启用 **「LumenFX · 原版实体材质」**（或放入内容完全一致的独立 ZIP）即可开箱覆盖原版金属、氧化铜、凝胶、木材、皮肤、鳞片、毛皮与羊驼装饰毯。29 份配置和 6 张原创法线／镜面图按各版本实际注册的纹理表面生效。五个支持版本合计覆盖 159 个可匹配的实体 ID。区域效果云、交互实体、闪电、标记和文字展示实体使用粒子、程序几何、文字或完全隐藏的表现，没有可供本包着色的实体材质。完整配置索引见 [`examples/vanilla-entity-surfaces`](https://github.com/kltyton/LumenFX/tree/main/examples/vanilla-entity-surfaces)。

- **与外部 LabPBR 资源包和谐叠加**：配置中的 `material.preset` 用于指定缺省底材，`material.native_labpbr: true` 则优先采用当前资源包叠放顺序下同名的 `_n.png` / `_s.png` 副图。干燥时实体完整保留外部高清材质的纹理、法线起伏与高光细节，遇雨或涉水后由 LumenFX 动态叠加水膜与水珠。
- **保留 LabPBR 金属编码**：根据 [LabPBR 材质标准](https://shaderlabs.org/wiki/LabPBR_Material_Standard)，镜面图绿色通道中的 `230`–`254` 对应特定金属预设（例如铁为 `230`、铜为 `234`），湿膜合成时会自动保持原物质类别不变。
- **高精度定向覆盖**：内置基础规则优先级为 `-100`，特定纹理规则为 `-80`。需要为特定皮肤或渲染层微调效果时，只需同时指定 `targets.entities` 与 `targets.textures` 并赋予更高的 `priority` 即可优雅覆写。

---

## 客户端通用开关、例外规则与模组控制 API

客户端首次加载资源时会自动创建 `config/lumenfx/entity-surfaces.json`。**通用模式默认关闭**（`mode: "DEFAULT"`），即新安装后仅对明确匹配到作者 Profile 的实体生效；修改配置文件后在游戏内按 **`F3+T`** 即可热重载，配置仅作用于当前客户端。

| `mode` 取值 | 行为说明 |
| :---: | :--- |
| **`DEFAULT`**（默认） | 仅启用匹配到资源包或模组作者 Profile 的实体；支持通过本文件例外规则或模组 API 按需开启通用湿态。 |
| **`ALL`** | 对所有受支持的带纹理实体启用动态材质：优先匹配作者 Profile，未匹配到的新模组或自定义实体自动获得通用雨水、水膜与水位线效果。 |
| **`SELECTED`** | 仅对本文件 `types` / `entities` 中显式设为 `true` 的实体类型或个体生效。 |
| **`OFF`** | 客户端最高优先级总开关，强制关闭全部实体动态材质（含资源包 Profile 与模组 API 注册项）。 |

### 客户端配置文件示例

仅需对全实体开启时，写入 `{"mode": "ALL"}` 即可。以下示例演示“仅开启玩家与指定模组的全部实体，但单独排除某个实体实例”：

```json
{
  "mode": "SELECTED",
  "types": {
    "examplemod:*": true,
    "minecraft:player": true
  },
  "entities": {
    "62904ffd-8332-4f33-b524-4ad1ccc41e65": false
  }
}
```

- **匹配优先级**：`entities` 使用实体持久化 UUID（非运行时数字 ID）；`types` 支持完整注册名、命名空间通配符（`namespace:*`）及全局通配符（`*`）。同一来源内按 **UUID > 精确实体类型 > 命名空间通配 > 全局通配** 逐级判定；**客户端配置文件规则优先于模组 API**，而客户端 `mode: "OFF"` 始终强制高于一切规则。

### 模组开发者策略 API

有些模型加载器会在每次载入时给贴图分配数字 ID。模组作者可在模型切换回调中注册当前模型的材质，按对应玩家和渲染器的贴图前缀或当次实际绘制贴图匹配。换装时替换配置，卸载时取消注册。把某次运行的数字写进材质包，会在重新加载后失去对应关系。

```java
EntitySurfaceOverlays.setEnabled(true);
EntitySurfaceOverlays.setTypeRules(Map.of(
        "minecraft:creeper", false,
        "examplemod:*", true
));
EntitySurfaceOverlays.setEntityEnabled(entity.getUUID(), false);
```

- 传入 `null` 至 `setEnabled(null)`、`setTypeEnabled(type, null)` 或 `setEntityEnabled(uuid, null)` 可清除对应的 API 选择，`setEntityRules(map)` 支持批量更新个体规则。所有 API 调用仅在内存中生效，不会改写玩家的本地配置文件。

### 通用模式下的模型兼容性说明

- **标准 `Model` / `ModelPart` 实体**：通用模式可自动利用静置姿势的网格与 UV 在后台生成连续法线图，并由同模型实例共享复用；若资源包已提供原生法线图则优先保留原生法线，当同一实体实例在同一贴图上混合提交多套不同几何时亦会安全保留其原有几何法线。
- **自定义模型与第三方渲染器**：凡通过标准带纹理实体管线绘制的自定义模型，即使切换皮肤或更换新模组外观，均可直接获得实体空间的水膜、水珠与水位线；如需更精准的材质分区与跨分块连续反光，可提供 LabPBR 副图、`surface_zones` 或通过 `bakeMergedBedrockNormalMap` / `bakeMergedMeshNormalMap` 传入网格拓扑。纯粒子、文字展示或程序化光束等无常规模型表面的绘制不受影响。

---

## 游戏内调试指令与 Java API 速查

- `/lumenfx_surface status`：查看当前激活渲染模式（`per_fragment_4k`）、已加载的材质配置数量和活动槽位。26.2 与 26.3 显示实体与纹理的绑定条目数，多条绑定可以共用一个纹理槽。
- `/lumenfx_surface wetness auto | <0.0..1.0> [rainExposure]`：手动锁定测试湿度或恢复自然天气物理演算。
- `/lumenfx_surface style auto | high_res_smooth | pixel_aligned`：切换高精度平滑水珠与像素对齐风格。
- `/lumenfx_surface merge on | off | auto`：即时对比开启/关闭连通表面合并的效果差异。
- **核心公开 API 类**：`EntitySurfaceOverlays`、`EntitySurfaceProfile`、`SurfaceBlockMergeConfig`、`UnrealSurfaceMaterial`、`EntityGravityFlowBaker`、`RuntimeFlowMapRegistry`。
