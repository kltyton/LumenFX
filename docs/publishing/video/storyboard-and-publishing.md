# LumenFX `0.4.7` 独立宣传片制作指南、分镜脚本与发布文案

> **给视频制作智能体的总指令**：本片只展示 **LumenFX** 这款开源运行库本身的能力——**跨引擎粒子特效** 与 **实体动态 PBR 材质管线**。  
> **严格禁令**：
> 1. **全程禁止出现任何附属降雨模组与具体玩法（不要出现自动降雨、檐口滴水、玻璃挂珠或手持道具展示）**。实体材质只做「原版/原生光影 vs +LumenFX」的干燥静态与基础材质展示，不挂自动降雨。
> 2. **禁止人机味与论文式字幕**：删掉冗长说明、删掉测试报表式角标、删掉前 20 秒致谢墙。开场第 1 秒直接上最炸的画面；全片文字轨最多 2 条，单镜文字不超过 6 个字，画面能看懂的绝不多写一个字。
> 3. **禁止拖沓**：每个镜头控制在 **2.5–5.5 秒**，全片成片总长控制在 **01:15 – 01:30**（1920×1080，60fps 优先 / 最低 30fps），节奏干脆利落，按引擎 Tech Demo 标准剪辑。

---

## 一、核心调性与视听规范

- **定位**：Minecraft 开源跨引擎特效与实体 PBR 渲染库实机展示（Tech Showcase，不是教程、不是测试报告）。
- **配乐与音效**：使用节奏清晰、有起承转合的纯音乐（电子管弦 / 氛围合成器，无版权或由作者最终在剪映自换）；开场重拍卡黑洞/光翼切镜，中段切实体 PBR 时节奏放缓留出看材质反光的呼吸感，尾段收束落版。剪映工程保持音频独立分轨，方便作者直接替换 BGM。
- **字体与排版**：全片只保留两种层级——① 居中/左下极简大字关键词（2–6 字，思源黑体 Bold 或思源宋体 Heavy，淡入淡出 0.25s）；② 分屏对比时的极简顶栏小字（只写 `原版` / `+ LumenFX` 或 `NEAREST` / `LINEAR`，不加长串型号和光影名）。
- **署名放片尾**：片头不放致谢墙！所有第三方开源素材、光影与展示模型署名统一在片尾 **01:14 – 01:18** 用一张清爽极简致谢页呈现，并完整写入视频简介。

---

## 二、逐镜分镜脚本（目标总长约 `01:18`）

| 镜号 | 时间轴 | 时长 | 画面内容与运镜 | 屏幕文字（极简） | 素材来源（优先复用 / 建议补录） |
| :---: | :---: | :---: | :--- | :--- | :--- |
| **S01** | `00:00–00:05` | 5.0s | **开场暴击**：夜晚开阔水面，双星黑洞吸积盘（`binary_horizon`）在水面投下冷暖倒影，镜头极缓慢前推 | 00:01.5 淡入大字：`LumenFX`（右下无杂字） | **可直接复用**：`E:\.aaabackup\智能体产物\测试结果\LumenFX\公益Niagara实机\檐雨复剪\三方长版\净场光环\实机\horizon.mp4` |
| **S02** | `00:05–00:09` | 4.0s | **东方意境特效**：月下青绿山峦流岚（`riverlight:ink_moon`，UE5 Niagara 离屏 64 帧序列 + LumenFX 实时合成） | 左下极简：`跨引擎特效` | **可直接复用**：`...\特效与伞\实机\mountain.mp4` |
| **S03** | `00:09–00:13` | 4.0s | **卡点快切（2 镜各 2s）**：① 余烬之翼展开（`aether/ember_wings`）；② 双倾斜星潮光环（`riverlight:celestial_tide`） | 无字（让画面直接说话） | **可直接复用**：`...\特效与伞\实机\feathers.mp4`、`tide.mp4` / `prism-alt.mp4` |
| **S04** | `00:13–00:18` | 5.0s | **原生无光影特效蒙太奇（快切 3 镜）**：① 彩色动态点光源照亮神殿石柱；② 体积光束穿过门洞；③ 粒子在真实楼梯上弹跳滑落 | 左下极简：`无需光影 · 原生渲染` | **建议 60fps 实机补录**：`lumenfx_showcase:photon/dynamic_lights_plaza`、`volumetric_temple_shafts`、`particle_collision_stairs`（无光影，原生 Vulkan/OpenGL） |
| **S05** | `00:18–00:23` | 5.0s | **自定义 GLSL 与 3D 网格粒子**：极光帷幕（`cinema/polar_veil`）接 3D 全息低模狐狸群（`photon/hologram_fox_swarm`）或冰晶新星（`bonus/frost_nova_shatter`） | 左下极简：`自定义 GLSL · 3D 网格` | **建议实机补录**（或从既有 `examples/showcase-pack` 实拍，2.5s + 2.5s 快切） |
| **S06** | `00:23–00:25` | 2.0s | **转场黑底标题**：干净过渡到实体 PBR 篇章 | 居中：`实体动态 PBR` | 极简转场卡（0.3s 淡入，停留 1.4s，0.3s 淡出） |
| **S07** | `00:25–00:31` | 6.0s | **漆皮袖口同机位滑动对比（干态）**：竖线从左扫到右，哑光扁平黑袖瞬间变成带曲面高光的漆皮质感 | 顶角极简：`原生` \| `+ LumenFX` | **可直接复用**：`...\同机位\实机\sleeve-off.mp4` + `...\光照与随动\实机\sleeve-dry.mp4`（**只用 off 与 dry，不用 wet！**） |
| **S08** | `00:31–00:36` | 5.0s | **漆皮近景特写 + 法线采样切换**：前半段近看袖面流动的曲面高光；后半段对半展示 `NEAREST`（像素高光）与 `LINEAR`（丝滑漆面） | 仅后半段顶角：`像素高光` \| `平滑曲面` | **可直接复用**：`...\光照与随动\实机\macro-dry.mp4` + `pixel-dry.mp4` vs `sleeve-dry.mp4` |
| **S09** | `00:36–00:42` | 6.0s | **跨骨骼连续反光（过膝靴）**：对半/滑动对比，靴筒到鞋面跨方块接缝的连续长亮带随视角自然游走 | 左下极简：`跨骨骼连续反光` | **可直接复用**：`...\同机位\实机\boots-off.mp4` + `...\光照与随动\实机\boots-dry.mp4` |
| **S10** | `00:42–00:47` | 5.0s | **发丝高光与饰边分区**：对比原版平面色块与分区着色后的发束层次感 | 左下极简：`多材质分区` | **可直接复用**：`...\同机位\实机\hair-off.mp4` + `...\光照与随动\实机\hair-dry.mp4` |
| **S11** | `00:47–00:54` | 7.0s | **薄尼龙透肤与外套金属扣（安比）**：① 暖色阳光下薄尼龙保留原绘底色与明暗（3.5s）；② 外套布料、皮带与金属扣分区反光（3.5s） | 顶角极简：`原生` \| `+ LumenFX` | **可直接复用**：`...\原版金属\实机\silk-off.mp4` + `silk-dry.mp4`；`attire-off.mp4` + `attire-dry.mp4`（**仅用 off 与 dry！**） |
| **S12** | `00:54–01:00` | 6.0s | **原版实体材质包实机**：① 铜傀儡从完全氧化到新铜四阶段缓慢横移（3s）；② 铁傀儡叠层外部 LabPBR 干态细节对比（3s） | 左下极简：`内置原版实体材质` | **铜傀儡建议实机补录 3s 缓慢横移**（参考 `docs/publishing/screenshots/entity-surfaces/copper-oxidation.png`）；铁傀儡可复用 `...\原版金属\实机\iron-off.mp4` + `iron-dry.mp4` |
| **S13** | `01:00–01:07` | 7.0s | **高潮收束快剪（1.5s × 4）**：日蚀（`cinema/solar_eclipse`）→ 琉璃花开（`aether/crystal_lotus`）→ 轨道光束（`bonus/orbital_plasma_beam`）→ 夜空焰火（`aether/sky_festival`） | 无字（纯视觉冲击推向结尾） | **建议从 `examples/showcase-pack` 实机录制 4 个短镜** |
| **S14** | `01:07–01:13` | 6.0s | **主落版页**：黑底微粒子余韵 + Logo + 极简信息 | `LumenFX 0.4.7`<br/>`1.20.1 – 26.3 · Forge / NeoForge / Fabric`<br/>`MIT 开源运行库 · Vulkan / OpenGL` | 图形排版页 |
| **S15** | `01:13–01:18` | 5.0s | **极简致谢页**（只列本片实际出现的第三方素材，字号清晰不密麻） | 光影：iterationRP (Tahnass) · Complementary (EminGT)<br/>素材：Kurie (UE5 Niagara, MIT) · 零雾构想 (零雾〇五Fogg05)<br/>模型：YSM (TartaricAcid) · 快乐的小盛子 (Tu_tou / sheng_zi) | 图形排版页 |

---

## 三、成片质量自检清单（交付前逐条打勾）

- [ ] 全片时长在 `01:15 – 01:30` 内，没有任何超过 7 秒的静态拖沓镜头？
- [ ] 全片 **0 处** 出现自动降雨、屋檐滴水、无缝玻璃雨珠或附属玩法模组内容？
- [ ] 屏幕没有超过 2 条文字轨，单镜文字简短克制，没有论文式长句？
- [ ] 剪映工程已保留可编辑文字轨与独立 BGM 音频轨，方便人工微调？
- [ ] 片尾致谢页覆盖本片用到的全部第三方光影、模型与 Niagara 素材，且拼写与简介一致？

---

## 四、视频标题与简介（自然人类口吻，可直接复制）

### B站标题备选
1. **【推荐】** `LumenFX：Minecraft 开源跨引擎特效与实体动态 PBR 运行库实机演示`
2. `不开光影也能跑动态光源、体积雾和黑洞：MC 开源特效运行库 LumenFX 实机`
3. `【MC 开源运行库】LumenFX：支持 Unity / UE5 Niagara / Effekseer 与实体动态 PBR`
4. `LumenFX 实机展示：跨引擎粒子特效、自定义 GLSL 与跨骨骼实体 PBR 材质`

### B站视频简介
```text
LumenFX 0.4.7 的实机能力展示。全程游戏内实时渲染录制，没做后期补画。

LumenFX 是面向 Minecraft 1.20.1–26.3（Forge / NeoForge / Fabric）的开源特效与实体 PBR 渲染库，配套的降雨与积水附属模组为「落雨 (Luoyu)」：
- 跨引擎粒子特效：直接跑原生 JSON、自定义 GLSL、Effekseer、Unity 和 UE5 Niagara 导出资产；自带动态光源、体积雾、方块碰撞、3D 网格与 HDR 泛光，不开光影也能正常渲染。
- 实体动态 PBR 材质：搭配 Iris（Forge 1.20.1 用 Oculus）和支持 LabPBR 的光影，保留原画像素边缘，支持 10 类材质分区、23 种基材预设、跨骨骼连续反光、UE 材质烘焙导入，以及内置可选的「原版实体材质」包；26.3 支持 Iris 1.12+ Vulkan / OpenGL 双后端。
- 开放接口：向其他模组开放骨骼插槽、镜头震动、全屏后处理、材质槽覆写，以及 WorldSurfaceOverlay / EntitySurfaceStateProvider 客户端表面扩展接口；26.2 / 26.3 单包自动适配 Vulkan / OpenGL。

【获取与文档】
GitHub（MIT 开源 / Wiki / 示例资源包 / Unity & UE5 导出插件）：
https://github.com/kltyton/LumenFX
配套降雨附属模组 落雨 (Luoyu)：
https://github.com/kltyton/Luoyu
CurseForge / MC百科：（发布后补充链接）

【空降】
00:00 开场特效（双星视界 / 江上星河 / 余烬之翼）
00:13 无光影原生动态光源、体积雾、碰撞与 3D 网格
00:25 实体动态 PBR（漆皮曲面反光、法线采样、跨骨骼过膝靴、发丝）
00:47 薄尼龙、金属扣与内置原版实体材质（铜傀儡 / 铁傀儡）
01:00 更多示例特效收尾 & 开源信息

【画面素材致谢（第三方光影与模型仅作展示，不包含在下载包内）】
- LumenFX 与原创特效：kltyton（https://github.com/kltyton/LumenFX）
- 「江上星河」Niagara 素材（MIT）：Kurie（https://github.com/Kurie-vfx/UE5-VFX-MasterMaterial-Library/tree/d314fa143760d737541b8bbb30b43024a1d73ad9）
- 光影：iterationRP Alpha 0.8.31（Tahnass，https://afdian.com/p/8528f17a8cc611f092db5254001e7c00）、Complementary Reimagined r5.9.3（EminGT，https://www.complementary.dev/reimagined/）
- 铁傀儡外部 LabPBR 材质：《零雾构想》（零雾〇五Fogg05，https://space.bilibili.com/350715147）
- 展示模型：Yes Steve Model（TartaricAcid，https://modrinth.com/mod/yes-steve-model）；初音未来 1.1 / 安比 1.1 模型来源 快乐的小盛子（https://space.bilibili.com/10544873），建模署名 Tu_tou，初音技术支持 sheng_zi；角色版权分属 Crypton Future Media, Inc. 与 HoYoverse。
```

**B站推荐标签**：`我的世界` `Minecraft` `MC模组` `LumenFX` `游戏特效` `开源项目` `着色器` `PBR` `YSM` `技术宅`

### YouTube 标题与简介
- **Title**: `LumenFX 0.4.7 — Open-Source Cross-Engine VFX & Entity PBR Library for Minecraft (1.20.1–26.3)`
- **Description**:
```text
Live in-game showcase of LumenFX 0.4.7 — an open-source VFX and entity PBR rendering library for Minecraft 1.20.1–26.3 (Forge, NeoForge & Fabric), with the companion rain mod Luoyu (落雨):
• Cross-engine VFX: Native JSON, custom GLSL, pure-Java Effekseer, Unity ParticleSystem, and UE5 Niagara — with dynamic lights, volumetric fog, world block collisions, 3D meshes, and built-in HDR bloom (no shader mod required).
• Entity Dynamic PBR: Pairs with Iris (including 1.12+ Vulkan & OpenGL on 26.3; Oculus on Forge 1.20.1) and LabPBR shader packs while keeping native pixels crisp — 10 material zones, 23 presets, cross-bone connected reflections, UE material bake import, and an optional built-in Vanilla Entity Materials pack.
• Single unified JAR per target with automatic Vulkan / OpenGL selection on 26.2 & 26.3.

GitHub (MIT License, Wiki, Example Packs & Editor Plugins):
https://github.com/kltyton/LumenFX
Companion rain mod Luoyu (落雨):
https://github.com/kltyton/Luoyu

[Chapters]
00:00 Opening VFX (Binary Horizon, Riverlight, Ember Wings)
00:13 Shader-Free Dynamic Lights, Volumetric Fog, Collisions & 3D Meshes
00:25 Entity Dynamic PBR (Patent Leather, Normal Filtering, Cross-Bone Boots, Hair)
00:47 Sheer Nylon, Metal Trim & Vanilla Entity Materials (Copper & Iron Golems)
01:00 Extended Showcase Montage & Credits

[Showcase Credits (Third-party models, shaders & texture packs are not bundled)]
• LumenFX & original VFX: kltyton (https://github.com/kltyton/LumenFX)
• Riverlight Niagara assets (MIT): Kurie (https://github.com/Kurie-vfx/UE5-VFX-MasterMaterial-Library/tree/d314fa143760d737541b8bbb30b43024a1d73ad9)
• Shaders: iterationRP Alpha 0.8.31 by Tahnass; Complementary Reimagined r5.9.3 by EminGT
• External LabPBR pack: 零雾构想 by 零雾〇五Fogg05 (https://space.bilibili.com/350715147)
• Character models: Yes Steve Model by TartaricAcid; Miku 1.1 & Anby 1.1 via 快乐的小盛子 (https://space.bilibili.com/10544873), modeling by Tu_tou, tech support by sheng_zi; IPs belong to Crypton Future Media, Inc. & HoYoverse.
```

---

## 五、配套专属 1080p 封面（纯 LumenFX 画面，零附属模组元素）

均已生成于 [`covers/`](covers/) 目录（1920 × 1080 无损 PNG）：
1. **[`lumenfx-cover-a-blackhole-hero.png`](covers/lumenfx-cover-a-blackhole-hero.png)** — 全幅双星黑洞水面大片风，极简克制大字 `LumenFX`，视觉冲击最强（主推）。
2. **[`lumenfx-cover-b-vfx-pbr-split.png`](covers/lumenfx-cover-b-vfx-pbr-split.png)** — 纯 LumenFX 三联展示（双星黑洞 × 江上星河 × 干态漆皮袖口反光），一眼看全「粒子特效 + 实体 PBR」两大能力。
