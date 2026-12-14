<p align="center">
  <img src="docs/publishing/artwork/lumenfx-icon-400.png" width="140" alt="LumenFX 图标" />
</p>

<h1 align="center">LumenFX</h1>

<p align="center">
  <strong>Minecraft 1.20.1–26.3 的特效与实体动态 PBR 运行库。支持 Unity、UE5 Niagara、Effekseer、动态光、体积雾、自定义 GLSL 着色器，以及配光影使用的实体动态 PBR 与跨骨骼连续反光。</strong>
</p>

<p align="center">
  <a href="README.md">English</a> | <strong>简体中文</strong> | <a href="docs/publishing/releases/0.4.8.md">0.4.8 更新日志</a> | <a href="https://github.com/kltyton/LumenFX/wiki/Home-zh">中文 Wiki</a> | <a href="examples/showcase-pack/README.md">示例特效包（27 组）</a> | <a href="examples/vanilla-entity-surfaces/README.md">原版实体材质包</a> | <a href="examples/riverlight-pack/README.md">江上星河</a> | <a href="docs/wiki/AI-Agent-Skill-zh.md">AI Skill</a>
</p>

---

## 简介

LumenFX 是一个面向 Minecraft 的客户端特效与实体动态 PBR 渲染库，配套官方天气与积水附属模组为 **[落雨 (Luoyu)](https://github.com/kltyton/Luoyu)**。

- **开源协议**：原创代码、资产与离线工具采用 [MIT 许可证](LICENSE)；附带的 Unreal 着色器兼容组件遵循 Unreal Engine EULA（见 [NOTICE](NOTICE) 与 [许可说明](docs/wiki/Fork-and-Licensing-zh.md)）。`.fx` 资产由独立的 NBT 解析与 IR 转换层加载，历史遗留的 Photon、LDLib2、KilaGraph 与 `expr` 文件均已清理。
- **单包多版本**：覆盖 `1.20.1`（Forge / Fabric）和 `1.21.1`、`26.1.2`、`26.2`、`26.3`（NeoForge / Fabric）共 10 个目标，每个目标只发一个 JAR。`26.2` / `26.3` 支持 Vulkan 时默认走 Vulkan，否则自动切回 OpenGL；其余版本走 `LumenGpu` DirectGL。
- **依赖与兼容**：Fabric 版需要同版本 Fabric API，Forge / NeoForge 版无前置依赖。Iris（`26.3` 支持 `1.12+` Vulkan / OpenGL 双后端）、Oculus、Sodium（兼容 `0.9.4+`）、GeckoLib（4/5）、KBR / KBR-Lite、PAL / PALMore、合拍（AnimCue 0.1.2+）均为可选兼容；专用服不会加载客户端渲染代码。

---

## 实体动态 PBR 与扩展接口（`0.4.7`）

配 **Iris（Forge `1.20.1` 用 Oculus）+ 支持实体材质的光影**（如 iterationRP、Photon、Complementary Reimagined、BSL）时，LumenFX 会在保留原生 `GL_NEAREST` 像素边缘与透明度的前提下提供逐像素实体 PBR：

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

![铜傀儡从完全氧化到新铜的四种状态](docs/publishing/screenshots/entity-surfaces/copper-oxidation.png)

*从左到右依次为完全氧化、锈蚀、斑驳与新铜阶段。更多截图（漆皮袖面、安比半透尼龙、铁傀儡外部 LabPBR 对照与署名）见 **[实体材质实机图库](docs/publishing/screenshots/entity-surfaces/README.md)**。*

---

## 实机特效展示（无需光影）

以下 10 组均为 LumenFX 原生粒子引擎实录，资产全部收录在 [`examples/showcase-pack/`](examples/showcase-pack/README.md)。

<table>
<tr>
<td width="50%">
<img src="docs/publishing/screenshots/01_dynamic_lights.gif" alt="动态点光源与聚光灯" /><br/>
<strong>动态点光源与聚光灯</strong><br/>
彩色点光源和聚光灯实时照亮方块与建筑立面，搭配菲涅尔球与法阵。
</td>
<td width="50%">
<img src="docs/publishing/screenshots/02_volumetric_light_shafts.gif" alt="体积光与体积雾" /><br/>
<strong>体积光与体积雾</strong><br/>
3D 光线步进体积雾、室内暖光与深度软边缘光束。
</td>
</tr>
<tr>
<td width="50%">
<img src="docs/publishing/screenshots/03_kila_material_gallery.gif" alt="自定义 GLSL 材质矩阵" /><br/>
<strong>自定义 GLSL 材质矩阵</strong><br/>
卡通火球、能量环、分支电弧、菲涅尔护盾、星界漩涡、蜂窝溶解与发光法阵。
</td>
<td width="50%">
<img src="docs/publishing/screenshots/04_particle_collision.gif" alt="粒子世界碰撞" /><br/>
<strong>粒子世界碰撞</strong><br/>
粒子沿楼梯、半砖与石墙碰撞弹跳、逐级滚落。
</td>
</tr>
<tr>
<td colspan="2" align="center">
<img src="docs/publishing/screenshots/05_hologram_fox_swarm.gif" width="780" alt="3D 网格粒子群" /><br/>
<strong>3D 网格粒子群（<code>.lfmesh</code> / glTF）</strong><br/>
自定义 3D 模型作为粒子渲染，叠加扫描线着色器与地面照明。
</td>
</tr>
<tr>
<td width="50%">
<img src="docs/publishing/screenshots/06_supernova_black_hole.gif" alt="黑洞与吸积盘" /><br/>
<strong>黑洞与吸积盘</strong><br/>
事件视界黑核、光子环、倾斜吸积盘着色器、双极喷流与环绕星尘。
</td>
<td width="50%">
<img src="docs/publishing/screenshots/07_arcane_prism_ribbons.gif" alt="奥术法阵与三色丝带" /><br/>
<strong>奥术法阵与三色丝带拖尾</strong><br/>
双层旋转法阵与青、品红、金三色螺旋丝带。
</td>
</tr>
<tr>
<td width="50%">
<img src="docs/publishing/screenshots/08_orbital_plasma_beam.gif" alt="轨道等离子光束" /><br/>
<strong>轨道等离子光束与冲击波</strong><br/>
HDR 等离子光柱、蓄能环、地面冲击波、延迟贴花焦痕、体积雾与火星。
</td>
<td width="50%">
<img src="docs/publishing/screenshots/09_frost_nova_shatter.gif" alt="3D 冰霜晶体新星" /><br/>
<strong>3D 冰霜晶体与低温雾</strong><br/>
半透明 3D 冰晶尖刺、雪花法阵与低温体积雾。
</td>
</tr>
<tr>
<td colspan="2" align="center">
<img src="docs/publishing/screenshots/10_celestial_sakura_sanctuary.gif" width="780" alt="月夜樱花与萤火" /><br/>
<strong>月夜樱花与萤火</strong><br/>
噪声风场花瓣、HDR 暖金萤火虫、多色局部动态光与月夜薄雾。
</td>
</tr>
</table>

---

## 核心特性

- **多引擎资源播放**：通过 `VfxEffects` 统一播放 LumenFX JSON、纯 Java Effekseer（`.efkefc` / `.efk`）、`.fx`、Unity ParticleSystem 导出资源和 UE5 Niagara（CPU VectorVM、GPU SPIR-V 计算、`.uasset`、SimCache）。
- **渲染器与扩展**：支持 Sprite、Ribbon（支持 `CustomSideVector` / `setBladeSegment` 刀光扫描）、Beam、3D Mesh、Nanite 簇级 LOD、3D 高斯泼溅、RVT、Groom 毛发、体积雾、延迟贴花、动态点光源/聚光灯、软粒子、全屏后处理（`PostProcessEffectComponent`）、Perlin 噪声镜头震动（`CameraShakeSourceEffectComponent`）、模型材质槽覆写（`MaterialSlotOverlays`）、自定义 GLSL 材质、实例级参数覆写、3D OpenAL 音效与内置 HDR 泛光。
- **GPU Niagara 与 Iris 兼容**：GPU Niagara 粒子直接从存储缓冲绘制并做 GPU 排序；支持半透明实体后深度与折射采样、Iris 动态 `colortexN`、`AFTER_DOF` 合成与线性 HDR 交接。
- **性能与工具链**：无锁工作窃取线程池、提取/渲染快照分离、进图全量管线预热与 Iris 着色器分析缓存、粒子预算与距离 LOD、方块变更失效的碰撞缓存、集中显存池、6-DOF 骨骼插槽（`VfxBoneSocketRegistry`）、离屏预览视口（`VfxViewportRenderer`）、移动参考系与 `/tick` 变速支持。

---

## 支持版本与加载器（`0.4.8`）

| Minecraft | 加载器 | Maven Artifact ID | Java | 图形后端 |
| :---: | :---: | :--- | :---: | :--- |
| `26.3` | NeoForge | `lumenfx-neoforge-26.3` | 25 | Vulkan 优先 / OpenGL 回退 |
| `26.3` | Fabric | `lumenfx-fabric-26.3` | 25 | Vulkan 优先 / OpenGL 回退 |
| `26.2` | NeoForge | `lumenfx-neoforge-26.2` | 25 | Vulkan 优先 / OpenGL 回退 |
| `26.2` | Fabric | `lumenfx-fabric-26.2` | 25 | Vulkan 优先 / OpenGL 回退 |
| `26.1.2` | NeoForge | `lumenfx-neoforge-26.1.2` | 25 | `LumenGpu` DirectGL |
| `26.1.2` | Fabric | `lumenfx-fabric-26.1.2` | 25 | `LumenGpu` DirectGL |
| `1.21.1` | NeoForge | `lumenfx-neoforge-1.21.1` | 21 | `LumenGpu` DirectGL |
| `1.21.1` | Fabric | `lumenfx-fabric-1.21.1` | 21 | `LumenGpu` DirectGL |
| `1.20.1` | Forge | `lumenfx-forge-1.20.1` | 17 | `LumenGpu` DirectGL |
| `1.20.1` | Fabric | `lumenfx-fabric-1.20.1` | 17 | `LumenGpu` DirectGL |

---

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
    implementation 'com.kltyton.lumenfx:lumenfx-neoforge-26.2:0.4.8'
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
│   └── publishing/                 # 平台简介、更新日志、图标与实机截图
├── LICENSE                         # MIT 许可证
└── NOTICE                          # 第三方许可与清理说明
```

---

## 文档与离线工具

- [0.4.8 更新日志](docs/publishing/releases/0.4.8.md) · [0.4.7 更新日志](docs/publishing/releases/0.4.7.md)
- [官方粒子示例包](examples/showcase-pack/README.md) · [江上星河特效包](examples/riverlight-pack/README.md) · [原版实体材质包](examples/vanilla-entity-surfaces/README.md) · [原版方块基础 PBR](examples/vanilla-block-surfaces/README.md)
- [AI Agent Skill（`lumenfx-vfx`）](docs/wiki/AI-Agent-Skill-zh.md)
- Wiki：[首页](docs/wiki/Home-zh.md) · [快速入门](docs/wiki/Getting-Started-zh.md) · [实体动态 PBR](docs/wiki/Entity-Dynamic-PBR-Surface-zh.md) · [UE 材质烘焙](docs/wiki/UE-Entity-Material-Baking.md) · [效果 JSON / GLSL](docs/wiki/Effect-Format-Reference-zh.md) · [Niagara / Unity / Effekseer / `.fx`](docs/wiki/Niagara-and-Unity-Workflow-zh.md) · [GeckoLib / KBR 关键帧](docs/wiki/GeckoLib-and-KBR-Keyframes-zh.md) · [图形后端与兼容](docs/wiki/Graphics-Backends-and-Compatibility-zh.md) · [许可说明](docs/wiki/Fork-and-Licensing-zh.md)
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
