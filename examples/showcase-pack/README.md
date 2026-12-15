# LumenFX 官方示例特效资源包 · Official Showcase & Example Pack

本目录是随 LumenFX 开源提供的独立 Minecraft 示例资源包，共收录 **27 组原创视觉特效**——涵盖 **8 组 Aether 原创宣传片特效**、**4 组 Cinema 电影级场景特效**、**5 组单特性入门模板**、**5 组核心渲染能力展示场景** 与 **5 组高阶多层复合特效**，全部附带可直接阅读与二次修改的 JSON 配置、GLSL 330 片元着色器、程序化贴图与 `.lfmesh` 3D 模型。

> **库本体与示例包严格隔离：** 本资源包仅存放于仓库 `examples/showcase-pack/` 目录，**绝不写入** `common/` 或 `targets/` 运行库源码，也**绝不打入**任何公开发布的 LumenFX `.jar` 包中。

---

## 收录特效总览（共 27 组）

### 1. Aether 原创演出特效（`lumenfx_showcase:aether/*` · 8 组）
采用 LumenFX 原生粒子配置与自定义 GLSL 材质编写，对应源码位于 `assets/lumenfx_showcase/lumenfx/effects/aether/` 与 `shaders/vfx/`：

| 特效 ID | 画面构图与视觉特点 |
| :--- | :--- |
| `lumenfx_showcase:aether/ember_wings` | 炽焰光羽成对展开与收拢，环绕明亮核心跃动（余烬之翼） |
| `lumenfx_showcase:aether/binary_horizon` | 冷暖双色吸积盘绕深邃黑核弯曲旋转（双星视界） |
| `lumenfx_showcase:aether/frozen_heart` | 多面体寒晶在荡漾冰蓝光晕中缓缓自转（凝霜之心） |
| `lumenfx_showcase:aether/crystal_lotus` | 多层半透粉晶花瓣绕金蕊层叠绽放（琉璃花开） |
| `lumenfx_showcase:aether/celestial_engine` | 三道不同倾角的彩色星轨交错运转（天穹星仪） |
| `lumenfx_showcase:aether/woven_light` | 虹彩光丝以行波形态相互穿织流转（流光织影） |
| `lumenfx_showcase:aether/tidal_column` | 旋转蔚蓝光柱自上而下与地面扩散光环交汇（沧澜光柱） |
| `lumenfx_showcase:aether/sky_festival` | 红、绿、金三色扇形烟火花簇错落划破夜空（夜空焰火） |

### 2. Cinema 电影级场景特效（`lumenfx_showcase:cinema/*` · 4 组）
将朝向相机的程序化 GLSL 场与世界空间粒子结合呈现，建议在距离镜头 8–10 格、上方留出至少 5 格净空处播放：

| 特效 ID | 画面构图与视觉特点 |
| :--- | :--- |
| `lumenfx_showcase:cinema/solar_eclipse` | 暗日核心边缘翻涌湍流等离子体与上升星火（日蚀） |
| `lumenfx_showcase:cinema/polar_veil` | 三层独立流动的极光帷幕、垂直光丝与飘浮微芒（极光） |
| `lumenfx_showcase:cinema/tempest_gate` | 双股跃动电弧被涟漪状电离光环环绕（雷暴之门） |
| `lumenfx_showcase:cinema/sidereal_clock` | 五重旋转椭圆星轨、沿轨流星与刻度星盘（星盘时钟） |

### 3. 单特性入门模板（`lumenfx_showcase:classic/*` · 5 组）
结构精简，每组聚焦 1–2 个核心特性，适合直接拷贝到自己的模组或资源包中改造：

| 特效 ID | 示范核心特性 |
| :--- | :--- |
| `lumenfx_showcase:classic/rune_ribbon_stream` | 地面网格法阵 + 环绕丝带拖尾（`ribbon`）与生命周期四通道色彩曲线 |
| `lumenfx_showcase:classic/astral_vortex_portal` | 极坐标星漩 GLSL 着色器 + 体积雾 + 向心径向速度吸引粒子 |
| `lumenfx_showcase:classic/blazing_ember_fireball` | 原生 HDR 泛光白炽火核 + 旋度噪声上升余烬 |
| `lumenfx_showcase:classic/emerald_plasma_comet` | 细胞溶解 GLSL 核心 + 噪声扰动翡翠等离子丝带 |
| `lumenfx_showcase:classic/luminous_physics_fountain` | 圆锥喷流结合重力、阻力与真实世界方块碰撞反弹/阻尼 |

### 4. 核心渲染能力展示（`lumenfx_showcase:core/*` · 5 组）

| 特效 ID | 示范核心特性 |
| :--- | :--- |
| `lumenfx_showcase:core/beacon_light_sanctum` | 多色动态点光源、局部体积雾光晕、螺旋能量光柱、晶格护盾球与奥术地阵 |
| `lumenfx_showcase:core/sunwell_volumetric_atrium` | 3D 光线步进体积雾、天顶聚光灯 + 点光源、深度软粒子太阳光柱与暖金浮尘 |
| `lumenfx_showcase:core/glsl_shader_observatory` | 7 组原创程序化 GLSL 材质展台（卡通余烬、双频冲击环、电弧放电、晶格护盾、对数星漩、六角裂晶、日冕火焰）与环形奥术法阵 |
| `lumenfx_showcase:core/cascade_collision_foundry` | 熔金火星瀑布与真实世界方块碰撞物理（重力、弹性反弹、速度阻尼与熔炉点光源） |
| `lumenfx_showcase:core/prism_sentinel_swarm` | 原创 3D `.lfmesh` 棱晶哨兵群配合晶体扫描线着色器、环绕丝带与地面青光照明 |

### 5. 高阶多层复合特效（`lumenfx_showcase:bonus/*` · 5 组）

| 特效 ID | 示范核心特性 |
| :--- | :--- |
| `lumenfx_showcase:bonus/supernova_black_hole` | 纯黑事件视界、爱因斯坦光子环、倾斜旋转吸积盘、双极相对论喷流与环绕星尘 |
| `lumenfx_showcase:bonus/arcane_prism_ribbons` | 双层反向旋转金青奥术法阵与三色螺旋交织丝带拖尾 |
| `lumenfx_showcase:bonus/orbital_plasma_beam` | 贯天 HDR 等离子光柱、地面扩散冲击波、延迟焦痕贴花、体积雾与弹跳火星 |
| `lumenfx_showcase:bonus/frost_nova_shatter` | 3D 六棱冰晶尖刺与菲涅尔着色器、冰花地阵、低温体积雾与飘雪 |
| `lumenfx_showcase:bonus/celestial_sakura_sanctuary` | 旋度噪声飘落樱花花瓣、HDR 金色萤火虫、多色局部动态照明与月夜薄雾 |

---

## 使用方式

1. 将 `examples/showcase-pack/` 目录直接复制或打包为 ZIP 放入 `.minecraft/resourcepacks/`，在游戏内 **选项 → 资源包** 中启用。
2. 在客户端 Java 代码中通过 `VfxEffects.spawn(clientLevel, Identifier.parse("lumenfx_showcase:aether/binary_horizon"), pos, seed)` 播放（Minecraft `1.20.1` / `1.21.1` 使用 `ResourceLocation.parse(...)`）。
3. 完整字段说明、Blockbench 关键帧配方与多版本兼容规范见 **[示例特效与参考资源包 Wiki（中文）](https://github.com/kltyton/LumenFX/wiki/Examples-zh)** / **[English Wiki](https://github.com/kltyton/LumenFX/wiki/Examples)**。

---

## English Summary

**LumenFX Official Showcase & Example Pack** is a standalone Minecraft resource pack containing **27 open-source effects**: **8 Aether originals** (`lumenfx_showcase:aether/*`), **4 Cinematic scenes** (`lumenfx_showcase:cinema/*`), **5 focused starter templates** (`lumenfx_showcase:classic/*`), **5 core rendering showcases** (`lumenfx_showcase:core/*`), and **5 next-gen composite effects** (`lumenfx_showcase:bonus/*`). It lives strictly in `examples/showcase-pack/` and is never bundled into released LumenFX `.jar` files. Copy or zip this folder into `.minecraft/resourcepacks/`, enable it in **Options → Resource Packs**, and spawn any effect ID via `VfxEffects.spawn(...)`.
