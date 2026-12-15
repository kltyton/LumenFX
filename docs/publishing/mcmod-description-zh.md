<!-- ====================================================================== -->
<!-- 一句话简介 / About（可直接填入 MC百科 简介栏，≤ 256 字符）               -->
<!-- ====================================================================== -->
<!--
Minecraft 1.20.1–26.3 的特效与实体动态 PBR 运行库：支持 Unity、UE5 Niagara、Effekseer、动态光、体积雾、自定义 GLSL、跨骨骼连续反光，并开放 WorldSurfaceOverlay 客户端渲染接口。
-->

# LumenFX

Minecraft `1.20.1`–`26.3` 的客户端特效与实体动态 PBR 运行库。支持直接播放 Unity ParticleSystem、Unreal Engine Niagara（含 `.uasset`）、Effekseer（`.efkefc` / `.efk`）、`.fx` NBT 档案与原生 JSON 特效，提供动态光源、体积雾、全屏后处理、镜头震动、自定义 GLSL 着色器，以及配 Iris 光影使用的实体动态 PBR 与跨骨骼连续反光。

覆盖 **1.20.1（Forge / Fabric）** 和 **1.21.1、26.1.2、26.2、26.3（NeoForge / Fabric）** 共 10 个目标，每个目标只发一个 JAR。`26.2` / `26.3` 支持 Vulkan 时默认走 Vulkan（`26.3` 下搭配 Iris `1.12+` 同样支持 Vulkan / OpenGL 双后端），其余情况自动切回 OpenGL。原创代码与工具采用 **MIT** 开源，附带的 Unreal 着色器兼容组件按 [NOTICE](https://github.com/kltyton/LumenFX/blob/main/NOTICE) 条款使用。

---

## 实体动态 PBR 与配套模组

想要开箱即用的真实下雨、积水、淋湿水珠、玻璃挂雨和屋檐滴水，可以直接装配套附属模组 **[落雨 (Luoyu)](https://github.com/kltyton/Luoyu)**。模组开发者也可以通过 `EntitySurfaceOverlays`、`EntitySurfaceStateProvider` 和 `WorldSurfaceOverlay` 接入自定义的实体表面状态与世界覆盖层。

开启 **Iris（Forge `1.20.1` 用 Oculus）+ 支持实体材质的光影**（如 iterationRP、Photon 光影、Complementary Reimagined、BSL）后，实体可保持原生 `GL_NEAREST` 像素边缘和透明通道，同时支持逐像素 PBR 材质响应：

- **23 种基材预设与 10 类光学分区**：用 `surface_zones` 区分皮肤、眼睛、头发、棉布、尼龙、半透丝袜、虹彩膜、漆皮、真皮和金属，提供 `velvet`、`waxed_canvas`、`glazed_ceramic` 等 23 种预设；可单独调粗糙度、镜面、各向异性、清漆和 `material.normal_filter`（`linear` / `nearest`），也支持导入 UE 材质实例参数和 Unreal Editor 烘焙贴图（[UE 烘焙指南](https://github.com/kltyton/LumenFX/blob/main/docs/wiki/UE-Entity-Material-Baking.md)）。
  - 光影设置提示：Complementary Reimagined 选 `labPBR`，Photon 光影开 `Normal Mapping` 和 `Specular Mapping`，BSL 开 `Advanced Materials -> labPBR 1.3`。
- **跨骨骼连续反光（`block_merge`）与骨骼挂点**：通过 `block_merge.surface_groups` 和 `textures.normal` / `textures.connected_normal` 让袖片、靴筒、护甲片跨骨骼共享平滑反光，原画与骨骼动画不变；表面水珠默认绑在渲染 UV 上随动作形变，出水点可通过 `wetness.runoff_outlets` 绑到 `VfxBoneSocketRegistry`。
- **默认保守策略与四个可选示例包**：
  - 首次启动生成 `config/lumenfx/entity-surfaces.json`，默认 `DEFAULT`（仅生效已写配置的实体），支持 `ALL`、`SELECTED`（ID / `namespace:*` / UUID）和最高优先级 `OFF`，改后按 `F3+T` 重载。
  - **原版实体材质**（JAR 内置 + 独立 ZIP）：29 份原版配置（159 个实体 ID）+ 6 张法线/镜面图，有外部 LabPBR 包时优先保留其干态贴图。
  - **原版方块基础 PBR**：独立可选的轻量 LabPBR 回退包，专用 PBR 包放在上面即可覆盖。
  - **官方粒子示例包（27 组特效）** 与 **江上星河（Riverlight）**：前者含 8 组 `aether/*`、4 组 `cinema/*` 及 15 组基础/综合特效；后者基于 [Kurie 的 MIT Niagara 素材](https://github.com/Kurie-vfx/UE5-VFX-MasterMaterial-Library/tree/d314fa143760d737541b8bbb30b43024a1d73ad9) 烘焙并实时合成两组夜空特效。

### 铜傀儡四阶段氧化质感
内置「原版实体材质」包按氧化、锈蚀、斑驳、新铜四个阶段分别匹配粗糙度与金属反光。

![铜傀儡四阶段氧化质感](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/entity-surfaces/copper-oxidation.png)

### 漆皮袖面跨骨骼连续反光
袖片跨骨骼共享反光法线并保留原始像素边缘和袖口结构。

![初音漆皮袖面连续反光](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/entity-surfaces/miku-patent-rain.png)

> *展示用 YSM 模型来自 [快乐的小盛子](https://space.bilibili.com/10544873?spm_id_from=333.788.upinfo.detail.click)。*

### 铁傀儡干湿状态与外部 LabPBR 叠加
左侧湿态、右侧干态，开启原版实体材质包后仍保留外部 LabPBR 包的铁板法线与藤蔓细节。

![铁傀儡干湿与 LabPBR 对照](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/entity-surfaces/iron-golem-labpbr.png)

> *外部 LabPBR 材质包为 [零雾构想](https://space.bilibili.com/350715147?spm_id_from=333.788.upinfo.detail.click)，仅用于演示，未打入下载包。*

---

## 粒子特效实机画面（无需光影）

以下均为 LumenFX 原生粒子渲染器无光影实录（Vulkan 1.4 / OpenGL）。其中 `01`–`02` 来自 [`examples/riverlight-pack`](https://github.com/kltyton/LumenFX/tree/main/examples/riverlight-pack)（基于 [Kurie](https://github.com/Kurie-vfx/UE5-VFX-MasterMaterial-Library) MIT 开源 UE5.9 Niagara 素材烘焙 64 帧序列实时合成），`03`–`10` 及全部 27 组原创示例特效位于 [`examples/showcase-pack`](https://github.com/kltyton/LumenFX/tree/main/examples/showcase-pack)。

### UE5.9 Niagara · 江上星潮
![UE5.9 Niagara 江上星潮](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/01_ue5_celestial_tide.gif)

### UE5.9 Niagara · 水墨明月
![UE5.9 Niagara 水墨明月](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/02_ue5_ink_moon.gif)

### Aether · 余烬之翼
![Aether 余烬之翼](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/03_aether_ember_wings.gif)

### Cinema · 极光帷幕
![Cinema 极光帷幕](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/04_cinema_polar_veil.gif)

### Cinema · 雷暴之门
![Cinema 雷暴之门](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/05_cinema_tempest_gate.gif)

### 黑洞与吸积盘
![黑洞与吸积盘](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/06_supernova_black_hole.gif)

### 六芒法阵与三色丝带拖尾
![六芒法阵与三色丝带拖尾](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/07_arcane_prism_ribbons.gif)

### 轨道等离子光束与冲击波
![轨道等离子光束与冲击波](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/08_orbital_plasma_beam.gif)

### 3D 冰霜晶体与低温雾
![3D 冰霜晶体与低温雾](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/09_frost_nova_shatter.gif)

### 月夜樱花与动态微光
![月夜樱花与动态微光](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/10_celestial_sakura_sanctuary.gif)

---

## 主要功能

- **多引擎资源加载**：统一接口播放 LumenFX JSON、纯 Java Effekseer（`.efkefc` / `.efk`）、独立解析的 `.fx` NBT 档案、Unity ParticleSystem 导出包和 UE5 Niagara（CPU VectorVM、GPU SPIR-V 计算、SimCache、直接读 `.uasset`）。
- **渲染能力**：Sprite / Ribbon（支持刀光双端扫描 `setBladeSegment`）/ Beam / 3D Mesh / Nanite LOD / 3DGS / RVT / Groom / 体积雾 / 延迟贴花 / 点光源与聚光灯 / 软粒子 / 全屏后处理 / 镜头震动 / 模型材质槽覆写 / 3D OpenAL 音效 / 内置 HDR 泛光。
- **性能与兼容性**：多线程模拟 + 进图管线预热 + Iris 着色器分析缓存 + 显存池化 + `/tick` 变速同步；Fabric 只需对应版本的 Fabric API，Forge / NeoForge 无硬前置，Iris、Sodium、GeckoLib（4/5）、KBR / KBR-Lite、PAL / PALMore、合拍（AnimCue 0.1.2+）均为可选软兼容；专用服不加载客户端渲染代码。
- **离线制作工具**：[ParticleCue Studio](https://github.com/kltyton/ParticleCue-Studio)（Blockbench 插件）、Unity UPM 导出插件、UE5 导出插件与 `.NET 10` 离线编译器（均不打入游戏 JAR）。

---

## 支持版本（`0.4.8.1`）

| Minecraft | 加载器 | 渲染后端 | 实体动态 PBR 光影说明 |
| :---: | :---: | :--- | :--- |
| `26.3` | NeoForge、Fabric | Vulkan 优先 / OpenGL 回退 | 适配 Iris `1.12+`（Vulkan / OpenGL 双后端）+ 兼容光影 |
| `26.2` | NeoForge、Fabric | Vulkan 优先 / OpenGL 回退 | 需 Iris + 兼容光影 |
| `26.1.2` | NeoForge、Fabric | `LumenGpu` DirectGL | 需 Iris + 兼容光影 |
| `1.21.1` | NeoForge、Fabric | `LumenGpu` DirectGL | 需 Iris + 兼容光影 |
| `1.20.1` | Forge、Fabric | `LumenGpu` DirectGL | Fabric 用 Iris / Forge 用 Oculus + 兼容光影 |

---

## 链接与许可

- GitHub：[github.com/kltyton/LumenFX](https://github.com/kltyton/LumenFX)
- 中文 Wiki：[github.com/kltyton/LumenFX/wiki/Home-zh](https://github.com/kltyton/LumenFX/wiki/Home-zh)
- Maven：`https://maven.sighs.cc/repository/maven-public/`（`com.kltyton.lumenfx:lumenfx-<加载器>-<MC版本>:0.4.8.1`）
- 许可：原创代码与离线工具为 **MIT**；附带 Unreal 着色器兼容组件遵循 Unreal Engine EULA（见 `NOTICE`）。
- 展示素材致谢：YSM 模型来自 [快乐的小盛子](https://space.bilibili.com/10544873?spm_id_from=333.788.upinfo.detail.click)（初音 1.1 / 安比 1.1 建模 `Tu_tou`，初音技术支持 `sheng_zi`）；外部 LabPBR 包来自 [零雾构想](https://space.bilibili.com/350715147?spm_id_from=333.788.upinfo.detail.click)；Riverlight 序列源素材来自 [Kurie](https://github.com/Kurie-vfx/UE5-VFX-MasterMaterial-Library/tree/d314fa143760d737541b8bbb30b43024a1d73ad9)（MIT）。第三方角色模型和外部光影/方块包均不包含在发行文件中。

---

## 项目历史、致歉与独立性说明

本项目最早起源于对 **[Photon](https://github.com/Low-Drag-MC/Photon)**（作者：KilaBash / Low-Drag-MC）的代码分叉，早期版本曾直接修改、引用并分发过 Photon 的部分源码与资产。针对早期我们在开源规范与版权尊重上犯下的严重错误，在此公开承认并承担全部责任：

1. **未经沟通与许可即行分叉与二创**：早期版本在未与 Photon 作者沟通、未获明确许可的情况下，直接基于 Photon 源码进行了二次修改与分发。
2. **仓库缺失 Fork 来源标识**：建库时未通过 GitHub Fork 机制保留上游仓库关联与来源标识。
3. **包名归属不当**：曾将修改后的 Photon 源码类直接移入本项目自有包路径（`com.kltyton.lumenfx`）之下。
4. **开源协议变更冲突**：在仓库仍包含 Photon 衍生代码期间，贸然将整个仓库的许可协议变更为 MIT，与上游原有许可条款相冲突。

在收到 Photon 作者的严肃警告与提醒后，我们第一时间彻底肃清了全部与 Photon、LDLib2 及 KilaGraph 相关的源码、着色器、测试与演示资产，并对受影响的模块全部进行了独立重写。**我们刻意保留了仓库完整的 Git 提交历史而不作抹除**，既是为后来者留作警示、提醒社区严守开源协议，也是立此存照、警醒自己绝不再犯类似错误。在此再次向 Photon 作者及社区致以诚挚歉意。自当前独立重构版本起，**LumenFX 已作为完全独立的模组发布，与 Photon 模组无任何代码、资产或归属关系。**
