<!-- ====================================================================== -->
<!-- 一句话简介 / About（可直接填入 MC百科 简介栏）                           -->
<!-- ====================================================================== -->
<!--
基于 Photon 26.2 的轻量级跨引擎粒子特效运行库，支持 Unity、Unreal Niagara（含 .uasset）、Effekseer（.efkefc/.efk）、Photon 特效、动态光源、体积雾与自定义着色器，26.2/26.3 支持动态 Vulkan/OpenGL 自动切换。
-->

# ✨ LumenFX

**面向 Minecraft 的轻量级、纯资源驱动次世代粒子特效运行库——原生支持 Unity ParticleSystem、Unreal Engine Niagara（含 `.uasset`）、Effekseer（`.efkefc` / `.efk`）、Photon `.fx`、动态光源、体积光雾、3D 网格粒子与自定义着色器渲染，内置炫目 HDR 泛光，并在 26.2 / 26.3 自动适配 Vulkan / OpenGL。**

> **分支与衍生说明：** 本模组是 **[Photon](https://github.com/Low-Drag-MC/Photon)**（原作者 **KilaBash** / Low-Drag-MC，Photon 26.2）的独立衍生分支（Fork）。在保留 Photon `.fx` 特效播放与模拟核心的基础上，移除了游戏内编辑器以保持运行库轻量化，并将特效管线扩展至 **Unity / UE Niagara 跨引擎资产** 与 **多版本统一架构**（支持 1.20.1、1.21.1、26.1.2、26.2 与 26.3 的 Forge / NeoForge / Fabric）。

---

## 🌟 实机特效展示

*以下全部 10 组图片均为 LumenFX 原生引擎在游戏内实时渲染截图——**无需安装任何光影模组即可呈现动态光源、体积光雾、HDR 泛光与自定义着色器效果！** 所有特效均已开源收录于仓库 [`examples/showcase-pack`](https://github.com/kltyton/LumenFX/tree/main/examples/showcase-pack) 示例资源包。*

### 💡 动态点光源与聚光灯（Dynamic Lights）
实时彩色点光源与聚光灯照亮方块、石柱与神殿建筑立面，结合青色菲涅尔能量球、金色垂直光柱与紫色五芒星法阵。

![动态点光源与聚光灯](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/01_dynamic_lights.gif)

### 🌫️ 体积光与体积雾（Volumetric Lights & Fog Volumes）
3D 光线步进体积雾与深度软边缘丁达尔光束穿过神殿门洞洒向广场，伴随浮动的受光尘埃微粒。

![体积光与体积雾](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/02_volumetric_light_shafts.gif)

### 🎨 全能程序化 VFX 材质（自定义 GLSL 着色器矩阵）
支持自定义 GLSL 片元着色器，呈现三渲二卡通火焰、锐利白光能量环、分支电弧闪电、青色菲涅尔护盾、星界漩涡、蜂窝溶解紫核、扰动火焰与发光五芒星法阵。

![全能程序化 VFX 材质](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/03_kila_material_gallery.gif)

### 💥 实时粒子世界碰撞（Particle Collision）
金色星光粒子在重力下倾泻，与真实 Minecraft 楼梯、台阶与石墙碰撞弹跳、逐级滑落并散落在草地上。

![实时粒子世界碰撞](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/04_particle_collision.gif)

### 🦊 3D 全息网格粒子群（3D Mesh / glTF Swarms）
自定义 3D `.lfmesh` 与 glTF 模型作为粒子群组渲染，叠加动态水平全息扫描线、边缘高光与青色地面照明。

![3D 全息网格粒子群](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/05_hologram_fox_swarm.gif)

### 🕳️ 引力黑洞与相对论吸积盘
深邃事件视界黑核、耀眼爱因斯坦光子环、倾斜旋转吸积盘着色器、双极相对论喷流与环绕星尘。

![引力黑洞与相对论吸积盘](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/06_supernova_black_hole.gif)

### 🔮 奥术六芒法阵与三色螺旋丝带拖尾
双层旋转金青奥术法阵，交织释放青、品红、金三色螺旋丝带（Ribbon）流光与星芒微粒。

![奥术六芒法阵与三色螺旋丝带拖尾](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/07_arcane_prism_ribbons.gif)

### ⚡ 轨道等离子天基光束与冲击波
贯通天地的 HDR 青白等离子光柱、上升紫色蓄能环、地面扩散冲击波、延迟贴花焦痕、体积雾与弹跳火星。

![轨道等离子天基光束与冲击波](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/08_orbital_plasma_beam.gif)

### ❄️ 凛冬冰霜新星（3D 晶体 + 低温雾）
破土而出的半透明多面体 3D 冰晶尖刺、发光雪花法阵、低温体积雾与飞舞冰晶雪花。

![凛冬冰霜新星](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/09_frost_nova_shatter.gif)

### 🌸 月夜樱花与金萤圣域
噪声风场驱动飘落的樱花花瓣、HDR 暖金萤火虫、多色柔和局部动态照明与梦幻月夜薄雾。

![月夜樱花与金萤圣域](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/10_celestial_sakura_sanctuary.gif)

---

## ⚡ 模组特色

- **单一统一包，26.2 / 26.3 动态 Vulkan（Renderpearl + OIT）/ OpenGL 自动回退与 Iris 深度/景深融合**：玩家无需纠结下载“Vulkan 版”还是“OpenGL 版”！在 Minecraft 26.2 与 26.3 中，LumenFX 深度适配 Renderpearl、半透明实体后不透明深度捕获与顺序无关透明（OIT），在显卡驱动与模组环境支持时**默认启用 Vulkan**，在不支持 Vulkan 或安装 Iris 光影时**自动无缝回退至 OpenGL**（支持动态 `colortexN`、`AFTER_DOF` 景深后延迟合成与线性 HDR 交接），并通过无损着色器打包（`compute.lfpack`）精简包体。
- **1.20.1 / 1.21.1 / 26.1.2 统一 `LumenGpu` DirectGL 管线**：全部 10 个版本目标共享统一 `LumenGpu` HAL，提供内置 HDR 泛光、自定义 GLSL 着色器材质、实例级材质覆写、深度软粒子、武器刀光 Catmull–Rom 丝带扫描（`CustomSideVector` / `setBladeSegment`）、完整 Photon `.fx` 时间线/力场/碰撞/子发射器、纯 Java **Effekseer（`.efkefc` / `.efk`）** 运行时与单 JAR CLI 转换器、Niagara GPU 零回读直出与 GPU Ribbon、GPU 驱动 JSON 粒子、Nanite 簇级 LOD、3D 高斯泼溅、RVT、Groom 毛发、Vibrant Visuals `.texture_set.json` PBR 材质、体积雾/贴花/动态光与 3D 空间音频。
- **高吞吐多线程模拟、`/tick` 变速时钟与显存资源池**：全 10 目标配备无锁工作窃取线程池与自适应模拟路由、提取/绘制不可变快照解耦、GPU 预热与 Shader/Pipeline 缓存、全局粒子预算与动态距离 LOD、方块变更即时失效的世界几何与环境缓存、移动参考系、`/tick rate` / `/tick freeze` / `/tick step` 变速时钟支持、集中式显存/GPU 资源池、预编译 Niagara 参数绑定、指令提升 VectorVM 与多帧环形直写上传。
- **轻量运行库、专用服隔离与可选兼容**：Fabric 版需要对应 Minecraft 版本的 Fabric API。LDLib2、Iris、Sodium、GeckoLib（4.x / 5.x）、KBR / KBR-Lite、PAL / PALMore、合拍（AnimCue）和 KilaGraph 均为可选。运行 JAR 不含游戏内编辑器并保持严格的专用服务端类加载隔离。
- **全版本动画关键帧、骨骼插槽与独立预览视口**：零硬前置支持 **GeckoLib（4.x / 5.x）**、**KBR / KBR-Lite**、**PAL / PALMore** 与 **合拍（AnimCue 0.1.2+）**——提供 6-DOF 骨骼插槽注册表（`VfxBoneSocketRegistry`）、离屏/UI 独立预览视口（`VfxViewportRenderer`）、通过 `LumenFxKeyframeBridge.trigger(...)` 触发的 3D 定位点与 3 轴 bend 跟随、KBR 共存分流，以及合拍本地与联机服务端权威 `epoch` 同步。
- **跨引擎生态与官方创作插件**：同时支持 LumenFX JSON、**Effekseer `.efkefc` / `.efk`**（兼容 AAA Particles 目录结构，纯 Java 无需原生动态库）、Photon `.fx`、**Unity ParticleSystem（Shuriken）**（配套 **Unity UPM 编辑器插件**）、**Unreal Engine Niagara**（CPU VectorVM、GPU 计算着色器、SimCache 与 **UE5 `.uasset`** 直接加载器，配套 **UE5 编辑器插件** 与离线编译器），以及 Blockbench 可视化工作台 **[ParticleCue Studio](https://github.com/kltyton/ParticleCue-Studio)**。

---

## 📦 支持版本与加载器

| Minecraft 版本 | 加载器 | 图形后端 |
| :---: | :---: | :--- |
| **26.3** | NeoForge、Fabric | 动态 Vulkan 优先 / OpenGL 自动回退 |
| **26.2** | NeoForge、Fabric | 动态 Vulkan 优先 / OpenGL 自动回退 |
| **26.1.2** | NeoForge、Fabric | 原生 OpenGL（全特性对等管线） |
| **1.21.1** | NeoForge、Fabric | 原生 OpenGL（全特性对等管线） |
| **1.20.1** | Forge、Fabric | 原生 OpenGL（全特性对等管线） |

---

## 🛠️ 模组开发者与创作者资源

- **GitHub 开源仓库（含官方示例特效包、Unity UPM / UE5 编辑器插件与离线编译器）：** [https://github.com/kltyton/LumenFX](https://github.com/kltyton/LumenFX)
- **完整 Wiki 文档、关键帧兼容与 Java API 教程：** [https://github.com/kltyton/LumenFX/wiki](https://github.com/kltyton/LumenFX/wiki)
- **Maven 仓库（Sighs Maven）：** `https://maven.sighs.cc/repository/maven-public/`（坐标 `com.kltyton.lumenfx:lumenfx-<加载器>-<MC版本>:0.4.1`）

---

## 📜 开源协议与致谢

- 本模组为 **KilaBash** / Low-Drag-MC 著作的 **[Photon](https://github.com/Low-Drag-MC/Photon)（Photon 26.2）** 之衍生分支（Fork）。
- 源自 Photon 的运行层代码遵循 **CC BY-NC-SA 4.0** 协议（详见仓库内 `licenses/photon/LICENSE`）；LumenFX 原创代码与离线工具遵循 **MIT** 协议。
- 允许在非商业整合包中自由收录使用。
