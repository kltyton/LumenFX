<p align="center">
  <img src="docs/publishing/artwork/lumenfx-icon-400.png" width="140" alt="LumenFX 图标" />
</p>

<h1 align="center">LumenFX</h1>

<p align="center">
  <strong>面向 Minecraft 的资源驱动跨引擎粒子特效运行库——原生支持 Unity ParticleSystem、Unreal Engine Niagara、Effekseer、动态光源、体积光雾、自定义 GLSL 着色器与 3D 网格粒子，并在 26.2 / 26.3 自动适配 Vulkan / OpenGL 渲染。</strong>
</p>

<p align="center">
  <a href="README.md">English</a> | <strong>简体中文</strong> | <a href="https://github.com/kltyton/LumenFX/wiki/Home-zh">中文 Wiki 文档</a> | <a href="examples/showcase-pack/README.md">官方示例特效包</a>
</p>

---

## 独立架构与开源许可声明

**LumenFX 是一款独立原创、基于 MIT 许可证开源的 Minecraft 跨引擎 VFX 运行库。**

> **代码清退与独立声明：** 本仓库已**彻底移除**此前包含的全部源自或对应 Photon（`com.lowdragmc.photon.*`、`assets/photon/**`，CC BY-NC-SA 4.0）、LDLib2 迁移适配层（`internal/photon/**`）、KilaGraph 桥接（`compat/kilagraph/**`）及 `expr` 的源代码、着色器与模型资源。LumenFX 为独立项目，与 Photon、LDLib2、KilaGraph、Low-Drag-MC 或 KilaBash 无任何从属、授权或衍生关系。LumenFX 原创代码与离线工具均遵循 [MIT 许可证](LICENSE)（详见 [NOTICE](NOTICE) 与 [开源许可与净室声明](docs/wiki/Fork-and-Licensing-zh.md)）。

核心架构特点：

- **极致轻量、无重型外部前置与游戏内编辑器**——零重型外部前置依赖，运行 JAR 不含编辑器、演示贴图或冗余文件，所有特效均以标准 Minecraft 资源包形式加载（`assets/<namespace>/lumenfx/...`）。
- **跨引擎资产兼容与前端编辑器插件**——同时运行 LumenFX 原生 JSON、纯 Java **Effekseer（`.efkefc` / `.efk`）**、**Unity ParticleSystem（Shuriken）**（配套标准 **Unity UPM 编辑器插件**）与 **Unreal Engine Niagara**（CPU VectorVM、GPU SPIR-V 计算、`.uasset` 直接加载与 SimCache `.lfsc`，配套 **UE5 编辑器插件** 与离线编译器）。
- **原生软兼容 GeckoLib（4.x / 5.x）、KBR / KBR-Lite、PAL / PALMore 与合拍（AnimCue）粒子关键帧**——全部 10 个目标均为零前置纯可选联动：独立 GeckoLib 与 PAL / PALMore 保持原生回调接口语义（回调中调用 `LumenFxKeyframeBridge.trigger(...)` 即可自动追踪 3D 定位点、玩家骨骼与 bend 变形并在停止/重置时自动清理）；共装 KBR / KBR-Lite 与合拍（AnimCue 0.1.2+）时按原版 → KBR → LumenFX 优先级自动分流且支持联机服务端同步与多参与者定位点隔离。
- **多版本多加载器统一交付**——完整覆盖 Minecraft **1.20.1、1.21.1、26.1.2、26.2 与 26.3**（Forge、NeoForge、Fabric），每个目标仅交付单一统一 JAR；26.2 与 26.3 提供**动态 Vulkan 优先 / OpenGL 自动回退**，1.20.1 / 1.21.1 / 26.1.2 提供全特性原生 OpenGL 管线。

---

## 实机特效展示

以下全部 10 组画面均由 LumenFX 在游戏内实时渲染截屏——**无需安装任何光影模组即可呈现动态光源、体积雾、HDR 泛光与自定义着色器效果**。展示中涉及的所有特效资产均已整理至可直接加载的 [`examples/showcase-pack/`](examples/showcase-pack/README.md) 资源包中。

### 核心能力展示

<table>
<tr>
<td width="50%">
<img src="docs/publishing/screenshots/01_dynamic_lights.gif" alt="动态点光源与聚光灯广场" /><br/>
<strong>动态点光源与聚光灯（Dynamic Lights）</strong><br/>
实时彩色点光源/聚光灯照亮方块、石柱与建筑立面，结合青色菲涅尔能量球、金色光柱核心与紫色五芒星法阵。
</td>
<td width="50%">
<img src="docs/publishing/screenshots/02_volumetric_light_shafts.gif" alt="体积光束与体积雾" /><br/>
<strong>体积光与体积雾（Volumetric Lights &amp; Fog Volumes）</strong><br/>
3D 光线步进体积雾、暖金室内光源与深度软边缘丁达尔光束穿过神殿门洞洒向广场，伴随光束尘埃粒子。
</td>
</tr>
<tr>
<td width="50%">
<img src="docs/publishing/screenshots/03_kila_material_gallery.gif" alt="全能程序化 VFX 材质陈列" /><br/>
<strong>全能程序化 VFX 材质（Custom GLSL 着色器矩阵）</strong><br/>
三渲二卡通火焰、锐利白光能量环、分支电弧闪电球、青色菲涅尔护盾球、极坐标星界漩涡、蜂窝溶解紫核、扰动火焰灵火与大型发光五芒星阵。
</td>
<td width="50%">
<img src="docs/publishing/screenshots/04_particle_collision.gif" alt="粒子实时方块碰撞" /><br/>
<strong>实时粒子世界碰撞（Particle Collision）</strong><br/>
星光粒子在重力下倾泻并与真实 Minecraft 木楼梯、台阶及石墙碰撞弹跳、逐级滑落并散落在草地上。
</td>
</tr>
<tr>
<td colspan="2" align="center">
<img src="docs/publishing/screenshots/05_hologram_fox_swarm.gif" width="780" alt="3D 全息扫描线网格粒子群" /><br/>
<strong>3D 全息网格粒子群（3D Mesh / glTF Swarms）</strong><br/>
自定义 3D <code>.lfmesh</code> 与 glTF 模型作为粒子群组渲染，叠加动态水平全息扫描线、边缘高光与青色地面照明。
</td>
</tr>
</table>

### 更多次世代进阶特效展示

<table>
<tr>
<td width="50%">
<img src="docs/publishing/screenshots/06_supernova_black_hole.gif" alt="黑洞与吸积盘" /><br/>
<strong>引力黑洞与相对论吸积盘</strong><br/>
深邃事件视界黑核、耀眼爱因斯坦光子环、倾斜旋转吸积盘着色器、双极相对论喷流与环绕星尘。
</td>
<td width="50%">
<img src="docs/publishing/screenshots/07_arcane_prism_ribbons.gif" alt="奥术法阵与三色螺旋丝带" /><br/>
<strong>奥术六芒法阵与三色螺旋丝带拖尾</strong><br/>
双层旋转金青奥术法阵，交织释放青、品红、金三色螺旋丝带（Ribbon）流光与星芒微粒。
</td>
</tr>
<tr>
<td width="50%">
<img src="docs/publishing/screenshots/08_orbital_plasma_beam.gif" alt="轨道等离子光束炮" /><br/>
<strong>轨道等离子天基光束与冲击波</strong><br/>
贯通天地的 HDR 青白等离子光柱、上升紫色蓄能环、地面扩散冲击波、延迟贴花焦痕、体积雾与弹跳火星。
</td>
<td width="50%">
<img src="docs/publishing/screenshots/09_frost_nova_shatter.gif" alt="冰霜新星 3D 晶体" /><br/>
<strong>凛冬冰霜新星（3D 晶体 + 低温雾）</strong><br/>
破土而出的半透明多面体 3D 冰晶尖刺、发光雪花法阵、低温体积雾与飞舞冰晶雪花。
</td>
</tr>
<tr>
<td colspan="2" align="center">
<img src="docs/publishing/screenshots/10_celestial_sakura_sanctuary.gif" width="780" alt="月夜樱花与萤火圣域" /><br/>
<strong>月夜樱花与金萤圣域</strong><br/>
噪声风场驱动飘落的樱花花瓣、HDR 暖金萤火虫、多色柔和局部动态照明与梦幻月夜薄雾。
</td>
</tr>
</table>

---

## 核心特性

- **跨引擎统一运行时**：单一公共 Java API（`VfxEffects`）即可播放 LumenFX JSON、Effekseer `.efkefc` / `.efk`、Unity ParticleSystem 导出资源及 Unreal Engine Niagara CPU/GPU、`.uasset` 与 SimCache 特效。
- **丰富渲染模式、内置 HDR 泛光与全版本原生 OpenGL 对等管线**：全版本（1.20.1–26.3）支持精灵（公告板 / 速度拉伸 / 水平 / 垂直）、丝带拖尾（支持 `CustomSideVector` / `setBladeSegment` 刀光双端扫描）、光束（Beam）、3D 网格、Nanite 簇级 LOD 网格、3D 高斯泼溅（Gaussian Splatting）、运行时虚拟纹理（RVT）、Groom 毛发发丝、体积雾与体积材质、延迟贴花、动态点光源/聚光灯、深度软粒子、实例级材质覆写（`MaterialParametersOverride`）及 3D OpenAL 空间音频，无需光影即可呈现 HDR 泛光。
- **Niagara GPU 零回读直出、Iris 光影深度融合与自定义 GLSL 材质**：GPU 模拟的 Niagara 粒子直接从 OpenGL/Vulkan 存储缓冲渲染并进行 GPU 距离排序（无 CPU 回读上限）；支持自定义 GLSL 片元/顶点着色器（`assets/<namespace>/shaders/vfx/*.fsh`）、半透明实体后不透明深度捕获、Iris 动态 `colortexN` / 景深后延迟注入（`AFTER_DOF`）与线性 HDR 交接。
- **跨库生态接口、`/tick` 变速时钟与独立预览视口**：提供零前置 6-DOF 骨骼插槽注册表（`VfxBoneSocketRegistry`）、离屏/UI 独立预览视口（`VfxViewportRenderer`）、移动参考系（`MovingReferenceFrame`）、`/tick rate` / `/tick freeze` / `/tick step` 变速时钟支持（`VfxGameClock`）及专用服务端类加载隔离。
- **动态图形后端自适应与无损着色器打包（Minecraft 26.2 & 26.3）**：
  - 每个版本目标仅发布**单一统一 JAR**，采用无损计算着色器打包（`compute.lfpack`）显著缩小包体并完整支持资源包覆盖；
  - 当系统显卡驱动及已装渲染模组支持 Vulkan 时（包含独立运行与 Sodium 共装），**默认自动启用 Vulkan**；
  - 当环境不支持 Vulkan 或检测到必须使用 OpenGL 的渲染模组（如 Iris）时，**自动无缝回退至 OpenGL**；
  - 始终尊重用户的显式图形后端参数（`--graphicsBackend`）、视频设置及原版崩溃恢复。
- **Fabric API 与可选兼容**：Fabric 版需要对应 Minecraft 版本的 Fabric API。Iris、Sodium、GeckoLib、KBR / KBR-Lite、PAL / PALMore 与合拍（AnimCue）均为可选。
- **动画粒子关键帧兼容（GeckoLib、KBR / KBR-Lite、PAL / PALMore、合拍 AnimCue）**：独立 GeckoLib 与 PAL / PALMore 保持原有回调接口、不做自动生成粒子，通过 `LumenFxKeyframeBridge.trigger(...)` 触发后自动提供 3D 定位点、玩家弯曲骨骼（含 PALMore 3 轴 bend）姿态跟随与重置清理；共装 KBR / KBR-Lite 时自动分流并避免未知 ID 报错；支持合拍（AnimCue 0.1.2+）本地与联机场景按原版 → KBR → LumenFX 优先级自动播放与骨骼跟随。
- **无锁工作窃取多线程模拟与零拷贝 GPU 上传**：全版本采用持久化无锁工作窃取线程池、LPT 负载排序、主线程重叠调度、预编译 Niagara 参数绑定、指令提升 VectorVM 与多帧环形缓冲直写。

---

## 支持版本与加载器

| Minecraft 版本 | 加载器 | Maven Artifact ID | Java 版本 | 图形后端策略 |
| :---: | :---: | :--- | :---: | :--- |
| **26.3** | NeoForge | `lumenfx-neoforge-26.3` | Java 25 | 动态 Vulkan 优先 / OpenGL 自动回退 |
| **26.3** | Fabric | `lumenfx-fabric-26.3` | Java 25 | 动态 Vulkan 优先 / OpenGL 自动回退 |
| **26.2** | NeoForge | `lumenfx-neoforge-26.2` | Java 25 | 动态 Vulkan 优先 / OpenGL 自动回退 |
| **26.2** | Fabric | `lumenfx-fabric-26.2` | Java 25 | 动态 Vulkan 优先 / OpenGL 自动回退 |
| **26.1.2** | NeoForge | `lumenfx-neoforge-26.1.2` | Java 25 | 原生 OpenGL（全特性对等管线） |
| **26.1.2** | Fabric | `lumenfx-fabric-26.1.2` | Java 25 | 原生 OpenGL（全特性对等管线） |
| **1.21.1** | NeoForge | `lumenfx-neoforge-1.21.1` | Java 21 | 原生 OpenGL（全特性对等管线） |
| **1.21.1** | Fabric | `lumenfx-fabric-1.21.1` | Java 21 | 原生 OpenGL（全特性对等管线） |
| **1.20.1** | Forge | `lumenfx-forge-1.20.1` | Java 17 | 原生 OpenGL（全特性对等管线） |
| **1.20.1** | Fabric | `lumenfx-fabric-1.20.1` | Java 17 | 原生 OpenGL（全特性对等管线） |

---

## 开发者快速上手

### 1. 添加 Maven 依赖

LumenFX 发布于 **Sighs Maven**：

```groovy
repositories {
    maven {
        name = 'Sighs Maven'
        url = uri('https://maven.sighs.cc/repository/maven-public/')
    }
}

dependencies {
    // 按需替换为上表中对应版本与加载器的 Artifact ID
    implementation 'com.kltyton.lumenfx:lumenfx-neoforge-26.3:0.4.1'
}
```

### 2. 在 Java 代码中生成与控制特效

```java
EffectHandle effect = VfxEffects.spawn(
        clientLevel,
        Identifier.parse("lumenfx_showcase:photon/kila_material_gallery"),
        position,
        seed
);

effect.moveTo(nextPosition);
// 可选：setPose(position, quaternion, scale) 设置位置/旋转/缩放，setColor(r, g, b, a) 设置染色乘数
// 可选：由渲染器定位点驱动时调用一次 trackRenderSamples()
// 可选：Beam 光束特效可通过 setBeamEnd(targetPos) 设置世界终点

if (!effect.isAlive()) {
    // 特效已自然结束，或因切换维度 / 资源重载而失效
}

effect.close(); // 停止新粒子发射，让已有粒子自然播放完毕后回收
```

效果 ID `my_mod:magic/trail` 会自动解析至 `assets/my_mod/lumenfx/effects/magic/trail.json`。

---

## 仓库目录结构

```text
LumenFX/
├── common/                 # 跨版本共享 VFX 核心、渲染管线、内置着色器与原生数学/音频库
├── targets/                # 10 个版本与加载器目标工程（1.20.1–26.3 × Forge/NeoForge/Fabric）
├── examples/
│   └── showcase-pack/      # 官方示例特效资源包（含 README 与 CurseForge 展示的全部 10 组特效）
├── skills/
│   └── lumenfx-vfx/        # AI Agent Skill（实验性功能）：SKILL.md、JSON/GLSL 规范参考与确定性校验脚本
├── tools/
│   ├── unity/              # Unity UPM 编辑器插件（com.kltyton.lumenfx.exporter）
│   ├── unreal/             # Unreal Engine 5 编辑器插件（LumenFxExporter.uplugin）与导出脚本
│   ├── compiler/           # UE5 Niagara 离线命令行编译器（C#）
│   └── shaders/            # SPIR-V 与计算着色器离线烘焙清单
├── docs/
│   ├── wiki/               # GitHub Wiki 中英双语文档源
│   └── publishing/         # CurseForge / MC百科 简介文案、图标与实机展示截图
├── buildSrc/ & gradle/     # 多目标构建约定插件与配置
├── LICENSE                 # MIT 开源许可证（LumenFX 原创代码与离线工具）
└── NOTICE                  # 第三方许可与代码清退独立声明
```

---

## 文档与离线制作工具

- **[官方示例特效资源包](examples/showcase-pack/README.md)** — 包含全部 15 组独立示例特效的 JSON、自定义 GLSL 着色器、程序化贴图与 3D `.lfmesh` 模型。
- **[GitHub 中文 Wiki 完整文档](https://github.com/kltyton/LumenFX/wiki/Home-zh)**（同步存档于 [`docs/wiki/`](docs/wiki/Home-zh.md)）：
  - [快速入门与 API 指南](docs/wiki/Getting-Started-zh.md)
  - [效果 JSON 与自定义 GLSL 材质参考](docs/wiki/Effect-Format-Reference-zh.md)
  - [Niagara、Unity 与 Effekseer 工作流](docs/wiki/Niagara-and-Unity-Workflow-zh.md)
  - [GeckoLib 与 KBR 粒子关键帧集成](docs/wiki/GeckoLib-and-KBR-Keyframes-zh.md)
  - [图形后端与模组兼容说明](docs/wiki/Graphics-Backends-and-Compatibility-zh.md)
  - [开源许可与净室声明](docs/wiki/Fork-and-Licensing-zh.md)
  - [AI Agent Skill（实验性功能）](docs/wiki/AI-Agent-Skill-zh.md)
- **AI Agent Skill（实验性功能）**：
  - [`skills/lumenfx-vfx/`](skills/lumenfx-vfx/SKILL.md) — 面向 Codex、Antigravity、Claude Code 与 Cursor 的开放规范 LumenFX 专用技能包，包含 `SKILL.md`、源码核验的 JSON v1 与跨版本 GLSL 330 参考手册、参考模板及零依赖 Python 校验脚本 `validate_lumenfx_effect.py`（支持 `npx skills add kltyton/LumenFX --skill lumenfx-vfx`）。
- **离线编辑器插件与编译工具**（不会打包进游戏运行 JAR）：
  - **[ParticleCue Studio](https://github.com/kltyton/ParticleCue-Studio)**（Blockbench 桌面插件）— 在 Blockbench 内直接创作、实时预览与编辑 LumenFX JSON v1（`sprite`/`ribbon`/`beam`/`mesh`、`.lfmesh`、自定义 `.fsh` 着色器、曲线/渐变、KilaMaterial 六模块材质合成与 **KilaGraph** 节点着色器编辑器）、Photon `.fx`、Snowstorm、KBR 3D 及 Unity/Niagara 导出资产覆盖，支持便携 ZIP 与自包含 `.bbmodel` 分享。
  - [Unity UPM 编辑器插件](tools/unity/README.md)（`com.kltyton.lumenfx.exporter`）— 支持 Unity Package Manager 直接安装，提供预设模板、Minecraft 1 格参考网格、窗口内联校验、批量导出、URP Shader Graph 编译及可选 `pack.mcmeta` 生成。
  - [Unreal Engine 5 编辑器插件](tools/unreal/LumenFxExporter/README_zh.md)（`LumenFxExporter.uplugin`）— 内容浏览器右键 `UNiagaraSystem` 直接导出，内置项目设置、导出前校验与异步编译进度面板。
  - [Unreal Engine Niagara 离线转换器](tools/compiler/README.md) — 离线编译 Niagara CPU VectorVM、GPU 计算着色器、材质图、向量场与 SimCache。

---

## 从源码构建

```powershell
# 构建默认目标（neoforge-26.2）
.\gradlew.bat --no-daemon --console=plain build

# 或进入指定目标目录单独构建（如 fabric-26.2、neoforge-1.21.1、forge-1.20.1）
cd targets\fabric-26.2
.\gradlew.bat --no-daemon --console=plain build
```

---

## 开源许可与声明

- **LumenFX 原创代码与离线工具**：采用 [MIT 许可证](LICENSE)。
- **第三方引擎着色器兼容组件与编译器依赖**：保留各自原始许可协议（Epic Games Unreal Engine 着色器兼容组件遵循 Unreal Engine EULA；`tools/compiler/licenses/` 内的 MIT / Public Domain / zlib-style 组件沿用其原协议），完整明细见 [NOTICE](NOTICE)。
- **独立净室声明**：此前引入的全部 Photon（`com.lowdragmc.photon.*`、`assets/photon/**`）、LDLib2 迁移适配层（`internal/photon/**`）、KilaGraph（`compat/kilagraph/**`）及 `expr` 源码与资源均已彻底清退；LumenFX 为独立项目，与 Photon、LDLib2、KilaGraph、Low-Drag-MC 或 KilaBash 无任何代码衍生或从属关系。
