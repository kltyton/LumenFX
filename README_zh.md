<p align="center">
  <img src="docs/showcase/lumenfx-icon-400.png" width="140" alt="LumenFX 图标" />
</p>

<h1 align="center">LumenFX</h1>

<p align="center">
  <strong>Minecraft 1.20.1–26.3 的特效与实体动态 PBR 运行库。支持 Unity、UE4 至 UE5.9 的 Niagara 和 Cascade 资产导入、Effekseer、动态光、体积雾、自定义 GLSL 着色器，以及配光影使用的实体动态 PBR 与跨骨骼连续反光。</strong>
</p>

<p align="center">
  <a href="README.md">English</a> | <strong>简体中文</strong> | <a href="https://github.com/kltyton/LumenFX/releases/tag/v0.4.9">0.4.9 更新日志</a> | <a href="https://github.com/kltyton/LumenFX/wiki/Home-zh">中文 Wiki</a> | <a href="examples/showcase-pack/README.md">示例特效包（27 组）</a> | <a href="examples/vanilla-entity-surfaces/README.md">原版实体材质包</a> | <a href="examples/riverlight-pack/README.md">江上星河</a> | <a href="docs/wiki/AI-Agent-Skill-zh.md">AI Skill</a>
</p>

**开发中** · [GPU 模拟与接口](docs/wiki/GPU-Runtime-zh.md) · [物理示例](examples/gpu-physics-pack/README.md) · [灯光示例](examples/gpu-lighting-pack/README.md) · [外部节点图](tools/graph/README.md) · [液面与烟火](examples/gpu-medium-pack/README.md) · [实时破碎](examples/gpu-fragment-pack/README.md) · [Blender](tools/blender/README.md) · [glTF](tools/gltf/README.md)

---

## 简介

LumenFX 是一个面向 Minecraft 的客户端特效与实体动态 PBR 渲染库，配套官方天气与积水附属模组为 **[落雨 (Luoyu)](https://github.com/kltyton/Luoyu)**。

- **开源协议**：原创代码、资产与离线工具采用 [MIT 许可证](LICENSE)；附带的 Unreal 着色器兼容组件遵循 Unreal Engine EULA（见 [NOTICE](NOTICE) 与 [许可说明](docs/wiki/Licensing-zh.md)）。
- **每个目标一个 JAR**。覆盖 `1.20.1`（Forge / Fabric）和 `1.21.1`、`26.1.2`、`26.2`、`26.3`（NeoForge / Fabric）共 10 个目标。`26.2` 和 `26.3` 自动选择后端时优先使用 Vulkan，不可用时回退到 OpenGL。`26.2` 搭配 Iris 1.11.x 时自动选择 OpenGL。其余版本使用 `LumenGpu` DirectGL。
- Fabric 版需要同版本 Fabric API，Forge 和 NeoForge 版没有必装的前置模组。Iris、Oculus、Sodium、GeckoLib 4/5、KBR、KBR-Lite、PAL、PALMore、合拍（AnimCue 0.1.2+）均为可选兼容。专用服不加载客户端渲染代码。
- 在 Minecraft `26.1.2` 和 `26.2` 上，Iris `1.11.4` 请搭配 Sodium `0.9.2`。Sodium `0.9.4` 可以单装，其依赖声明排除了该版 Iris。在 `26.3` 上，Sodium `0.9.4` 请搭配 Iris `1.12.1` 或兼容的后续版本，可使用 Vulkan 和 OpenGL。

---

## 原生 PBR（无需光影包）

在原版或 Sodium 视频设置中把 **PBR** 切到 **开启**，再加载带有法线或镜面贴图的资源包。LumenFX 读取已有材质，沿用游戏的底色、透明度、光照和雾。没有对应材质的贴图保持原样。启用 Iris 或 Oculus 光影包时，光影包负责着色，关闭光影包后原生设置恢复生效。

镜面高光随天空和方块光照变化。午夜或密闭暗室里不会再出现日照般的白斑。火把等局部光源仍能照亮材质，自发光贴图也会保留。

配置文件为 `config/lumenfx/native-pbr.json`。视频设置只切换 `mode`，改文件后按 F3 + T 重载资源。

```json
{
  "mode": "AUTO",
  "entities": true,
  "blocks": true,
  "items": true
}
```

- 默认 `AUTO` 在至少一个模组请求时启用。`ON` 主动开启，`OFF` 覆盖全部模组请求。配置损坏时停用并保留原文件。
- 三个布尔项分别控制实体、方块和物品贴图。使用方块贴图的物品由 `blocks` 控制。实体仍遵守实体材质策略的禁用规则。
- 资源包可在底图旁放置同名 `_n.png` 和 / 或 `_s.png`，如 `textures/block/bricks_n.png`。读取法线 RG、遮蔽 B、平滑度、F0 / 金属标记及自发光。金属使用底色近似，方块和物品的纵向动画材质取首帧。当前不计算视差或场景倒影。
- 客户端模组用 `com.kltyton.lumenfx.api.client.surface.NativePbr.request(owner, true)` 请求启用，用同一标识和 `false` 撤销。每个标识独立且重复请求幂等。1.x 使用 `ResourceLocation`，26.x 使用 `Identifier`。`requested()`、`options()` 和 `active()` 分别返回是否有请求、玩家设置和最近渲染帧的有效状态。

## 实体动态 PBR 与扩展接口（`0.4.7`）

配 **Iris（Forge `1.20.1` 用 Oculus）+ 支持实体材质的光影**（如 iterationRP、Photon 光影、Complementary Reimagined、BSL）时，LumenFX 会在保留原生 `GL_NEAREST` 像素边缘与透明度的前提下提供逐像素实体 PBR：

- **23 种预设与 10 类光学分区**：通过 `surface_zones` 区分皮肤、眼睛、头发、棉布、尼龙、半透丝袜、虹彩膜、漆皮、真皮和金属，内置 `velvet`、`waxed_canvas`、`glazed_ceramic` 等 23 种预设；支持独立设置粗糙度、镜面、各向异性、清漆、`material.normal_filter`（`linear` / `nearest`）和 `material.height_scale`，并支持导入 UE 材质实例参数与 Unreal Editor 烘焙贴图（[UE 烘焙指南](docs/wiki/UE-Entity-Material-Baking.md) · [AI 材质参考](skills/lumenfx-vfx/references/entity-surfaces.md)）。
- **跨骨骼连续反光（`block_merge`）与骨骼挂点**：用 `block_merge.surface_groups` 和 `textures.normal` / `textures.connected_normal` 让袖片、靴筒、护甲片跨骨骼和 UV 接缝共享光滑法线，保留原画与独立骨骼动画。实体水珠默认锚定渲染 UV 随动作形变（`wetness.body_projected_water` 默认 `false`），滴落点可通过 `wetness.runoff_outlets` 绑到 `VfxBoneSocketRegistry`，光影视差默认与水珠高度解耦（`wetness.combined_parallax_height: false`）。
- **配套附属模组与扩展接口**：想要开箱即用的下雨积水、淋湿水珠、玻璃挂雨和屋檐滴水，可以直接装配套附属模组 **[落雨 (Luoyu)](https://github.com/kltyton/Luoyu)**。其他模组也可以通过 `EntitySurfaceOverlays`、`EntitySurfaceStateProvider` 和 `WorldSurfaceOverlay` 接入自己的湿润、结霜或世界覆盖层效果。
- **默认策略**：首次启动生成 `config/lumenfx/entity-surfaces.json`（默认 `DEFAULT`，仅对已有配置的实体生效），支持 `ALL`、`SELECTED`（实体 ID / `namespace:*` / UUID）与 `OFF`，修改后按 `F3+T` 热重载。
- **四个官方可选示例包**（独立于核心 JAR）：
  - **[原版实体材质（`examples/vanilla-entity-surfaces`）](examples/vanilla-entity-surfaces/README.md)**：JAR 内置 + 独立 ZIP，含 29 份配置（159 个原版实体 ID）和 6 张法线/镜面图，优先保留外部 LabPBR 包的干态细节。
  - **[原版方块基础 PBR（`examples/vanilla-block-surfaces`）](examples/vanilla-block-surfaces/README.md)**：按版本构建的轻量 LabPBR 回退包（`packageVanillaBlockMaterials`），专用 PBR 包放在上方即可覆盖。
  - **[官方粒子示例包（`examples/showcase-pack`）](examples/showcase-pack/README.md)**：27 组特效，含 8 组 `aether/*`、4 组 `cinema/*` 和 15 组基础/综合特效。
  - **[江上星河 · Riverlight（`examples/riverlight-pack`）](examples/riverlight-pack/README.md)**：独立 MIT 特效包（`riverlight:celestial_tide` / `riverlight:ink_moon`），基于 Kurie MIT Niagara 素材烘焙序列并实时合成。

> 完整配置与 API 见 **[实体动态 PBR 指南](docs/wiki/Entity-Dynamic-PBR-Surface-zh.md)**。Minecraft `26.3` 已适配 **Iris `1.12+` 的 Vulkan 与 OpenGL 双后端**（详见 [图形后端与兼容说明](docs/wiki/Graphics-Backends-and-Compatibility-zh.md)）。

![铜傀儡从完全氧化到新铜的四种状态](docs/showcase/entity-surfaces/copper-oxidation.png)

*从左到右依次为完全氧化、锈蚀、斑驳与新铜阶段。更多截图（漆皮袖面、安比半透尼龙、铁傀儡外部 LabPBR 对照与署名）见 **[实体材质实机图库](docs/showcase/entity-surfaces/README.md)**。*

---

## 实机特效展示（无需光影）

以下均为 LumenFX 原生粒子引擎无光影实录（Vulkan 1.4 / OpenGL）。其中 `01`–`02` 展示 [`examples/riverlight-pack/`](examples/riverlight-pack/README.md) 中基于 [Kurie](https://github.com/Kurie-vfx/UE5-VFX-MasterMaterial-Library) MIT 开源 UE5.9 Niagara 素材（`FX_Star_01`、`FX_Mat_DissolveRing`、`FX_Aura_01`、`T_Star_01`）离屏烘焙 64 帧序列并实时 GLSL 合成的效果；`03`–`10` 及全部 27 组原创示例场景均收录在 [`examples/showcase-pack/`](examples/showcase-pack/README.md)。

<table>
<tr>
<td width="50%">
<img src="docs/showcase/01_ue5_celestial_tide.gif" alt="UE5 Niagara 江上星潮" /><br/>
<strong>UE5.9 Niagara · 江上星潮</strong><br/>
64 帧 UE5 Niagara 烘焙序列与双层倾斜消散光环、实时星潮 GLSL 及星芒粒子合成（<code>riverlight:celestial_tide</code>）。
</td>
<td width="50%">
<img src="docs/showcase/02_ue5_ink_moon.gif" alt="UE5 Niagara 水墨明月" /><br/>
<strong>UE5.9 Niagara · 水墨明月</strong><br/>
UE5 Niagara 青绿流岚序列在程序化水墨远山与金色残月之间缓缓流转（<code>riverlight:ink_moon</code>）。
</td>
</tr>
<tr>
<td width="50%">
<img src="docs/showcase/03_aether_ember_wings.gif" alt="Aether 余烬之翼" /><br/>
<strong>Aether · 余烬之翼</strong><br/>
多层 HDR 炽焰光羽完整舒展与收拢振翅，边缘呈现金红渐层辉光（<code>aether/ember_wings</code>）。
</td>
<td width="50%">
<img src="docs/showcase/04_cinema_polar_veil.gif" alt="Cinema 极光帷幕" /><br/>
<strong>Cinema · 极光帷幕</strong><br/>
三层不同相速起伏的青紫极光帷幕、垂直光丝与微芒星点（<code>cinema/polar_veil</code>）。
</td>
</tr>
<tr>
<td width="50%">
<img src="docs/showcase/05_cinema_tempest_gate.gif" alt="Cinema 雷暴之门" /><br/>
<strong>Cinema · 雷暴之门</strong><br/>
双股紫蓝高压电弧持续跃动，外圈伴随电离脉冲光环与零星电火（<code>cinema/tempest_gate</code>）。
</td>
<td width="50%">
<img src="docs/showcase/06_supernova_black_hole.gif" alt="黑洞与吸积盘" /><br/>
<strong>黑洞与吸积盘</strong><br/>
事件视界黑核、光子环、倾斜吸积盘着色器、双极喷流与环绕星尘。
</td>
</tr>
<tr>
<td width="50%">
<img src="docs/showcase/07_arcane_prism_ribbons.gif" alt="奥术法阵与三色丝带" /><br/>
<strong>奥术法阵与三色丝带拖尾</strong><br/>
双层旋转法阵与青、品红、金三色螺旋丝带。
</td>
<td width="50%">
<img src="docs/showcase/08_orbital_plasma_beam.gif" alt="轨道等离子光束" /><br/>
<strong>轨道等离子光束与冲击波</strong><br/>
HDR 等离子光柱、蓄能环、地面冲击波、延迟贴花焦痕、体积雾与火星。
</td>
</tr>
<tr>
<td width="50%">
<img src="docs/showcase/09_frost_nova_shatter.gif" alt="3D 冰霜晶体新星" /><br/>
<strong>3D 冰霜晶体与低温雾</strong><br/>
半透明 3D 冰晶尖刺、雪花法阵与低温体积雾。
</td>
<td width="50%">
<img src="docs/showcase/10_celestial_sakura_sanctuary.gif" alt="月夜樱花与萤火" /><br/>
<strong>月夜樱花与萤火</strong><br/>
噪声风场花瓣、HDR 暖金萤火虫、多色局部动态光与月夜薄雾。
</td>
</tr>
</table>

---

## 核心特性

- **多引擎资源播放**：通过 `VfxEffects` 统一播放 LumenFX JSON、纯 Java Effekseer（`.efkefc` / `.efk`）、`.fx` NBT 档案、Unity ParticleSystem 导出资源和 UE5 Niagara（CPU VectorVM、GPU SPIR-V 计算、`.uasset`、SimCache）。
- **[虚幻资产导入](docs/wiki/Niagara-and-Unity-Workflow-zh.md)** 可直接读取带版本号和属性标签的 UE4 至 UE5.9 Niagara 与 Cascade 粒子包。外部材质和网格需显式映射。执行 Niagara VM 或使用依赖脚本绑定的灯光等渲染器时，需从原始资产离线编译。
- **渲染器与扩展**：支持 Sprite、Ribbon（支持 `CustomSideVector` / `setBladeSegment` 刀光扫描）、Beam、3D Mesh、Nanite 簇级 LOD、3D 高斯泼溅、RVT、Groom 毛发、体积雾、延迟贴花、动态点光源/聚光灯、软粒子、全屏后处理（`PostProcessEffectComponent`）、Perlin 噪声镜头震动（`CameraShakeSourceEffectComponent`）、模型材质槽覆写（`MaterialSlotOverlays`）、自定义 GLSL 材质、实例级参数覆写、3D OpenAL 音效与内置 HDR 泛光。
- **GPU Niagara 与 Iris 兼容**：GPU Niagara 粒子直接从存储缓冲绘制并做 GPU 排序；支持半透明实体后深度与折射采样、Iris 动态 `colortexN`、`AFTER_DOF` 合成与线性 HDR 交接。
- **性能与工具链**：无锁工作窃取线程池、提取/渲染快照分离、进图全量管线预热与 Iris 着色器分析缓存、粒子预算与距离 LOD、方块变更失效的碰撞缓存、集中显存池、6-DOF 骨骼插槽（`VfxBoneSocketRegistry`）、离屏预览视口（`VfxViewportRenderer`）、移动参考系与 `/tick` 变速支持。

---

### Niagara 启动预热

在 `assets/<命名空间>/lumenfx/prewarm.json` 或该命名空间的 `lumenfx/prewarm/*.json` 中声明预热优先级。`effects`、`materials`、`decal_depth` 和 `decals` 数组影响预算内的选择。特效有自定义碰撞通道时，填入与实际生成时相同的规则。

```json
{
  "effects": ["water/splash"],
  "collision_queries": [
    {"effects": ["water/splash"], "channels": {"15": "TERRAIN", "20": "TERRAIN_WATER"}}
  ]
}
```

示例编号由各项目自行定义。映射只影响本命名空间特效的预热。`TERRAIN` 用方块碰撞形状，复杂查询用轮廓。`VISUAL` 用可视形状。加上 `_WATER` 就会包含水面。未声明通道沿用默认解析。某批预热失败后，只在剩余预算内逐一重试该批。查看 `niagara_exec` 日志中的 `selected`、`failed` 和 `pending` 即可区分入选、失败和未跑完的数量。

---

## 支持版本与加载器（`0.4.9`）

| Minecraft | 加载器 | Maven Artifact ID | Java | 图形后端 |
| :---: | :---: | :--- | :---: | :--- |
| `26.3` | NeoForge | `lumenfx-neoforge-26.3` | 25 | Vulkan 优先 / OpenGL 回退 |
| `26.3` | Fabric | `lumenfx-fabric-26.3` | 25 | Vulkan 优先 / OpenGL 回退 |
| `26.2` | NeoForge | `lumenfx-neoforge-26.2` | 25 | 优先 Vulkan，搭配 Iris 1.11.x 时用 OpenGL |
| `26.2` | Fabric | `lumenfx-fabric-26.2` | 25 | 优先 Vulkan，搭配 Iris 1.11.x 时用 OpenGL |
| `26.1.2` | NeoForge | `lumenfx-neoforge-26.1.2` | 25 | `LumenGpu` DirectGL |
| `26.1.2` | Fabric | `lumenfx-fabric-26.1.2` | 25 | `LumenGpu` DirectGL |
| `1.21.1` | NeoForge | `lumenfx-neoforge-1.21.1` | 21 | `LumenGpu` DirectGL |
| `1.21.1` | Fabric | `lumenfx-fabric-1.21.1` | 21 | `LumenGpu` DirectGL |
| `1.20.1` | Forge | `lumenfx-forge-1.20.1` | 17 | `LumenGpu` DirectGL |
| `1.20.1` | Fabric | `lumenfx-fabric-1.20.1` | 17 | `LumenGpu` DirectGL |

26.2 使用 Iris 1.11.x 时，LumenFX 自动选择 OpenGL，保留手动指定的后端。26.3 使用 Iris 1.12 时支持 Vulkan 和 OpenGL。

---

## 0.5.0 开发版的材质与兼容接口

- 在 Unity 里先检查 [Shader Graph 节点与端口](tools/unity/ShaderGraphCoverage.md)，再按[导出指南](tools/unity/ShaderGraph.md)处理子图、纹理和插值器。使用 [Custom Function](tools/unity/CustomFunctions.md) 时，编译工具只需装在创作端。
- 自有[材质图](tools/graph/README.md)可从[珠光示例](tools/graph/examples/pearl.lfxgraph)开始。JSON 和 Java 仍可直接使用。
- [可选模组接口](docs/development/gpu-runtime-upgrade/interop.md)说明了模型挂点、移动结构、回放时钟和各自的独立开关。

## 开发者快速上手

### Maven 依赖（Sighs Maven）

```groovy
repositories {
    maven {
        name = 'Sighs Maven'
        url = uri('https://maven.sighs.cc/repository/maven-public/')
    }
}

dependencies {
    implementation 'com.kltyton.lumenfx:lumenfx-neoforge-26.2:0.4.9'
}
```

### 播放特效

```java
EffectHandle effect = VfxEffects.spawn(
        clientLevel,
        Identifier.parse("lumenfx_showcase:bonus/supernova_black_hole"),
        position,
        seed
);

effect.moveTo(nextPosition);
// 可选：setPose(pos, quat, scale)、setColor(r, g, b, a)、setBeamEnd(target)、setBladeSegment(base, tip)

if (!effect.isAlive()) {
    // 已自然结束，或因切换维度 / 资源重载失效
}

effect.close(); // 停止继续发射，等现有粒子播完后回收
```

效果 ID `my_mod:magic/trail` 对应资源路径 `assets/my_mod/lumenfx/effects/magic/trail.json`。

---

## 仓库目录

```text
LumenFX/
├── common/                         # 跨版本核心引擎、实体动态 PBR、渲染管线与原生数学/音频
├── targets/                        # 10 个版本与加载器目标（1.20.1–26.3 × Forge/NeoForge/Fabric）
├── examples/
│   ├── showcase-pack/              # 27 组粒子示例包（不打入运行 JAR）
│   ├── riverlight-pack/            # 江上星河 MIT 特效包
│   ├── vanilla-entity-surfaces/    # 原版实体材质扩展包（29 配置 / 159 实体 ID / 6 贴图）
│   └── vanilla-block-surfaces/     # 按版本生成的原版方块基础 PBR 包说明
├── skills/lumenfx-vfx/             # AI Agent Skill（特效 JSON / GLSL / 实体 PBR 校验与参考）
├── tools/
│   ├── unity/                      # Unity UPM 导出插件
│   ├── unreal/                     # UE5 导出插件（LumenFxExporter.uplugin）
│   ├── compiler/                   # UE5 Niagara / DXIL 离线编译器（.NET 10）
│   └── shaders/                    # SPIR-V / 计算着色器烘焙清单
├── docs/
│   ├── wiki/                       # GitHub Wiki 中英文档源
│   └── showcase/                   # 图标、特效预览与实体材质展示
├── LICENSE                         # MIT 许可证
└── NOTICE                          # 第三方许可与清理说明
```

---

## 文档与离线工具

- [0.4.9 更新日志](https://github.com/kltyton/LumenFX/releases/tag/v0.4.9) · [0.4.8.2 更新日志](https://github.com/kltyton/LumenFX/releases/tag/v0.4.8.2) · [0.4.8.1 更新日志](https://github.com/kltyton/LumenFX/releases/tag/v0.4.8.1) · [0.4.7 更新日志](https://github.com/kltyton/LumenFX/releases/tag/v0.4.7)
- [官方粒子示例包](examples/showcase-pack/README.md) · [江上星河特效包](examples/riverlight-pack/README.md) · [原版实体材质包](examples/vanilla-entity-surfaces/README.md) · [原版方块基础 PBR](examples/vanilla-block-surfaces/README.md)
- [AI Agent Skill（`lumenfx-vfx`）](docs/wiki/AI-Agent-Skill-zh.md)
- Wiki：[首页](docs/wiki/Home-zh.md) · [快速入门](docs/wiki/Getting-Started-zh.md) · [实体动态 PBR](docs/wiki/Entity-Dynamic-PBR-Surface-zh.md) · [UE 材质烘焙](docs/wiki/UE-Entity-Material-Baking.md) · [效果 JSON / GLSL](docs/wiki/Effect-Format-Reference-zh.md) · [Niagara / Unity / Effekseer / `.fx`](docs/wiki/Niagara-and-Unity-Workflow-zh.md) · [GeckoLib / KBR 关键帧](docs/wiki/GeckoLib-and-KBR-Keyframes-zh.md) · [图形后端与兼容](docs/wiki/Graphics-Backends-and-Compatibility-zh.md) · [许可说明](docs/wiki/Licensing-zh.md)
- 离线工具（不打入游戏 JAR）：[ParticleCue Studio](https://github.com/kltyton/ParticleCue-Studio) · [Unity UPM 插件](tools/unity/README.md) · [UE5 导出插件](tools/unreal/LumenFxExporter/README_zh.md) · [Niagara 离线编译器](tools/compiler/README.md)

---

## 从源码构建

```powershell
# 构建默认目标（neoforge-26.2）
.\gradlew.bat --no-daemon --console=plain build

# 进入单个目标构建（如 fabric-26.2、neoforge-1.21.1、forge-1.20.1）
cd targets\fabric-26.2
.\gradlew.bat --no-daemon --console=plain build
```

---

## 项目历史、致歉与独立性说明

本项目最早起源于对 **[Photon](https://github.com/Low-Drag-MC/Photon)**（作者：KilaBash / Low-Drag-MC）的代码分叉，在早期版本中曾直接修改、引用并分发过 Photon 的部分源码与资产。在最初的推进过程中，我们在开源规范与版权尊重上犯下了多处严重错误，在此公开承认并承担全部责任：

1. **未经沟通与许可即行分叉与二创**：早期版本在未与 Photon 作者沟通、未获明确许可的情况下，直接基于 Photon 源码进行了二次修改与分发。
2. **仓库缺失 Fork 来源标识**：建库时未通过 GitHub Fork 机制保留上游仓库关联与来源标识。
3. **包名归属不当**：曾将修改后的 Photon 源码类直接移入本项目自有包路径（`com.kltyton.lumenfx`）之下。
4. **开源协议变更冲突**：在仓库仍包含 Photon 衍生代码期间，贸然将整个仓库的许可协议变更为 MIT，与上游原有许可条款相冲突。

在收到 Photon 作者的严肃警告与提醒后，我们第一时间正视问题并进行了彻底整改：完整移除了仓库与发行产物中全部与 Photon、LDLib2 及 KilaGraph 相关的源码、着色器、测试与演示资产，并对受影响的方块缓存、碰撞解算、发射调度、帧管线、显存池及 `.fx` 档案解析等模块全部进行了独立重写。

**我们刻意保留了本仓库完整的 Git 提交历史，而不做任何抹除或重写。** 留下这段不光彩的历史记录，既是对过往错误的坦诚担责与公开警示，以提醒后来者严格遵守开源协议与作者权益，也是立此存照，时刻警醒自己切勿重蹈覆辙。在此再次向 Photon 作者及社区致以诚挚的歉意，也感谢作者的及时指正。

**当前版本声明**：自当前独立重构版本起，**LumenFX 已作为一款完全独立的模组发布，在代码、着色器、资产及项目归属上均与 Photon 模组无任何关系**（对 `.fx` NBT 档案的读取仅作为独立的文件格式兼容解析实现）。
