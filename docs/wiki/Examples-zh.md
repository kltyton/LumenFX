<p align="right">
  <a href="Examples">English</a> | <strong>简体中文</strong>
</p>

# 示例特效与开发者参考资源包

LumenFX 在仓库的 **[`examples/showcase-pack/`](https://github.com/kltyton/LumenFX/tree/main/examples/showcase-pack)** 目录提供了开箱即用的官方示例资源包，供模组与资源包开发者直接运行、拆解与复用。

> **库本体与产物严格隔离：** 所有示例特效、`.lfmesh` 三维模型、程序化贴图与自定义 GLSL 片元着色器均仅存放在仓库的 `examples/` 目录与本 Wiki 中，**绝不写入** `common/`、`targets/` 库源码本体，也**绝不打入**最终发布的任何 LumenFX `.jar` 包中。

---

## 示例资源包目录结构

```text
examples/showcase-pack/
├── pack.mcmeta
├── README.md
└── assets/lumenfx_showcase/
    ├── lumenfx/
    │   ├── effects/
    │   │   ├── aether/           # 8 组 Aether 原创宣传片演出特效（含配套自定义 GLSL）
    │   │   ├── cinema/           # 4 组 Cinema 电影级场景特效（日蚀/极光/雷暴之门/星盘）
    │   │   ├── classic/          # 5 组单特性入门模板特效（结构精简，便于直接复制改写）
    │   │   ├── core/             # 5 组核心渲染能力展示场景（动态光源/体积雾/材质/碰撞/3D全息）
    │   │   └── bonus/            # 5 组高阶多层复合特效（黑洞/奥术丝带/轨道炮/冰霜新星/樱花圣域）
    │   └── meshes/               # 6 组自定义 3D .lfmesh 模型（地阵面片、倾斜圆盘、光柱、光扇、棱晶哨兵、冰晶）
    ├── shaders/vfx/              # 28 组 GLSL 330 Core 自定义片元着色器（.fsh）
    └── textures/vfx/             # 6 组程序化 PNG 贴图（柔光、星芒、五芒星阵、冰霜阵、焦痕、樱瓣）
```

> 仓库另在 **[`examples/riverlight-pack/`](https://github.com/kltyton/LumenFX/tree/main/examples/riverlight-pack)** 提供独立的 MIT 特效包 **「江上星河 · Riverlight」**（`riverlight:celestial_tide` 与 `riverlight:ink_moon`），示范如何将 UE5 Niagara 离屏 64 帧序列与 LumenFX 实时 GLSL 着色器合成呈现。

---

## 完整示例清单（共 27 组）

### 0A. Aether 原创演出特效（`lumenfx_showcase:aether/*` · 8 组）
采用原生粒子配置与 GLSL 材质制作，覆盖宣传演示中的高辨识度光影与星穹构图：

| 特效 ID | 画面表现 | 源文件 |
| :--- | :--- | :--- |
| `lumenfx_showcase:aether/ember_wings` | 炽焰光羽成对展开与收拢，环绕明亮核心跃动（余烬之翼） | [`ember_wings.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/aether/ember_wings.json) |
| `lumenfx_showcase:aether/binary_horizon` | 冷暖双色吸积盘绕深邃黑核弯曲旋转（双星视界） | [`binary_horizon.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/aether/binary_horizon.json) |
| `lumenfx_showcase:aether/frozen_heart` | 多面体寒晶在荡漾冰蓝光晕中缓缓自转（凝霜之心） | [`frozen_heart.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/aether/frozen_heart.json) |
| `lumenfx_showcase:aether/crystal_lotus` | 多层半透粉晶花瓣绕金蕊层叠绽放（琉璃花开） | [`crystal_lotus.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/aether/crystal_lotus.json) |
| `lumenfx_showcase:aether/celestial_engine` | 三道不同倾角的彩色星轨交错运转（天穹星仪） | [`celestial_engine.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/aether/celestial_engine.json) |
| `lumenfx_showcase:aether/woven_light` | 虹彩光丝以行波形态相互穿织流转（流光织影） | [`woven_light.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/aether/woven_light.json) |
| `lumenfx_showcase:aether/tidal_column` | 旋转蔚蓝光柱自上而下与地面扩散光环交汇（沧澜光柱） | [`tidal_column.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/aether/tidal_column.json) |
| `lumenfx_showcase:aether/sky_festival` | 红、绿、金三色扇形烟火花簇错落划破夜空（夜空焰火） | [`sky_festival.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/aether/sky_festival.json) |

### 0B. Cinema 电影级场景特效（`lumenfx_showcase:cinema/*` · 4 组）
建议在距镜头 8–10 格、上方留出至少 5 格净空处播放：

| 特效 ID | 画面表现 | 源文件 |
| :--- | :--- | :--- |
| `lumenfx_showcase:cinema/solar_eclipse` | 暗日核心边缘翻涌湍流等离子体与上升星火（日蚀） | [`solar_eclipse.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/cinema/solar_eclipse.json) |
| `lumenfx_showcase:cinema/polar_veil` | 三层独立流动的极光帷幕、垂直光丝与飘浮微芒（极光） | [`polar_veil.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/cinema/polar_veil.json) |
| `lumenfx_showcase:cinema/tempest_gate` | 双股跃动电弧被涟漪状电离光环环绕（雷暴之门） | [`tempest_gate.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/cinema/tempest_gate.json) |
| `lumenfx_showcase:cinema/sidereal_clock` | 五重旋转椭圆星轨、沿轨流星与刻度星盘（星盘时钟） | [`sidereal_clock.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/cinema/sidereal_clock.json) |

### 1. 单特性入门模板（`lumenfx_showcase:classic/*`）
每个文件仅聚焦 1–2 个核心特性，结构短小清晰，适合模组作者直接拷贝到自己的项目中改造：

| 特效 ID | 示范核心特性 | 源文件 |
| :--- | :--- | :--- |
| `lumenfx_showcase:classic/rune_ribbon_stream` | 地面网格法阵 + `ribbon` 拖尾渲染器、`orbital_velocity` 环绕与颜色渐变 `stops` | [`rune_ribbon_stream.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/classic/rune_ribbon_stream.json) |
| `lumenfx_showcase:classic/astral_vortex_portal` | 极坐标星漩 GLSL 着色器 + `volumes` 体积雾 + 向心 `radial_velocity` 吸引粒子 | [`astral_vortex_portal.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/classic/astral_vortex_portal.json) |
| `lumenfx_showcase:classic/blazing_ember_fireball` | 原生 HDR 泛光（`hdr` / `emissive_scale` / `bloom_intensity`）、火焰着色器与旋度噪声余烬 | [`blazing_ember_fireball.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/classic/blazing_ember_fireball.json) |
| `lumenfx_showcase:classic/emerald_plasma_comet` | 细胞溶解核心着色器 + 噪声扰动翡翠等离子 `ribbon` 拖尾 | [`emerald_plasma_comet.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/classic/emerald_plasma_comet.json) |
| `lumenfx_showcase:classic/luminous_physics_fountain` | 圆锥发射器 + `gravity` 重力、`drag` 阻力与真实世界方块碰撞 `collision`（反弹/阻尼/寿命衰减） | [`luminous_physics_fountain.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/classic/luminous_physics_fountain.json) |

### 2. 核心渲染能力展示场景（`lumenfx_showcase:core/*`）
完全原创的 LumenFX 核心渲染场景，覆盖动态光照、体积雾与太阳光柱、多材质 GLSL 展台、世界方块碰撞与 3D 棱晶哨兵群：

| 特效 ID | 技术亮点 | 源文件 |
| :--- | :--- | :--- |
| `lumenfx_showcase:core/beacon_light_sanctum` | 多色动态点光源（`lights`）、局部体积雾（`volumes`）、螺旋能量柱、晶格护盾球与旋转奥术地阵 | [`beacon_light_sanctum.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/core/beacon_light_sanctum.json) |
| `lumenfx_showcase:core/sunwell_volumetric_atrium` | 3D 体积雾（`volumes`）、天顶聚光灯 + 点光源、深度软粒子（`soft_particles`）太阳光柱与浮尘 | [`sunwell_volumetric_atrium.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/core/sunwell_volumetric_atrium.json) |
| `lumenfx_showcase:core/glsl_shader_observatory` | 环形展台集中呈现 7 种原创程序化 GLSL 着色器（`cel_ember_bloom`、`shockwave_halo`、`tesla_corona_arc`、`aether_shield_shell`、`nebula_vortex`、`chromatic_shatter`、`solar_corona_plume`） | [`glsl_shader_observatory.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/core/glsl_shader_observatory.json) |
| `lumenfx_showcase:core/cascade_collision_foundry` | 熔金火星瀑布与真实世界方块碰撞物理，带重力、弹性反弹、速度阻尼与熔炉点光源 | [`cascade_collision_foundry.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/core/cascade_collision_foundry.json) |
| `lumenfx_showcase:core/prism_sentinel_swarm` | 原创 3D `.lfmesh` 棱晶哨兵群配合晶体扫描线着色器（`prism_lattice_scan.fsh`）、环绕丝带与地面青光照明 | [`prism_sentinel_swarm.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/core/prism_sentinel_swarm.json) |

### 3. 次世代多层复合特效（`lumenfx_showcase:bonus/*`）
展示在大型技能、Boss 演出与环境氛围中如何组合多种渲染器、着色器、地面贴花、体积雾与光照：

| 特效 ID | 技术亮点 | 源文件 |
| :--- | :--- | :--- |
| `lumenfx_showcase:bonus/supernova_black_hole` | 纯黑事件视界（`blend: "alpha"`）、爱因斯坦光子环、倾斜吸积盘网格、相对论两极喷流与环绕星尘 | [`supernova_black_hole.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/bonus/supernova_black_hole.json) |
| `lumenfx_showcase:bonus/arcane_prism_ribbons` | 双层反向旋转金青色六芒星奥术法阵 + 三色螺旋交织丝带拖尾 | [`arcane_prism_ribbons.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/bonus/arcane_prism_ribbons.json) |
| `lumenfx_showcase:bonus/orbital_plasma_beam` | 贯天 HDR 等离子光柱、上升蓄能环、地面扩散冲击波、延迟焦痕贴花（`decals`）、冲击雾与弹跳火星 | [`orbital_plasma_beam.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/bonus/orbital_plasma_beam.json) |
| `lumenfx_showcase:bonus/frost_nova_shatter` | 3D 六棱冰晶模型（`ice_crystal.lfmesh`）+ 冰晶菲涅尔着色器、冰花法阵、低温体积雾与飘雪 | [`frost_nova_shatter.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/bonus/frost_nova_shatter.json) |
| `lumenfx_showcase:bonus/celestial_sakura_sanctuary` | 旋度噪声飘落樱花瓣、HDR 金色萤火虫、多色局部动态光源与月下樱雾 | [`celestial_sakura_sanctuary.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/bonus/celestial_sakura_sanctuary.json) |

---

## 开发者快速上手

### 1. 在 Java 模组中加载与播放

将需要的 JSON、GLSL 着色器、贴图与 `.lfmesh` 复制到你模组的 `src/main/resources/assets/<你的mod_id>/` 下（或将整个 `examples/showcase-pack/` 放入 `.minecraft/resourcepacks/` 并启用），然后在客户端调用：

```java
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.VfxEffects;
import net.minecraft.resources.ResourceLocation; // 26.x 使用 Identifier
import net.minecraft.world.phys.Vec3;

ResourceLocation effectId = ResourceLocation.parse("lumenfx_showcase:bonus/supernova_black_hole");
if (VfxEffects.hasEffect(effectId)) {
    EffectHandle handle = VfxEffects.spawn(clientLevel, effectId, new Vec3(x, y, z), 2026L);
    // 可选：每 tick 更新位置/缩放，或调用 handle.close() 提前终止
}
```

### 2. 在 GeckoLib / KBR 动画关键帧中触发

在 Blockbench 的 `particle_effects` 时间轴轨道填写：
- **Effect（特效）：** `lumenfx_showcase:bonus/frost_nova_shatter`
- **Locator（定位点）：** `cast_origin`（可选 3D 骨骼定位点）
- **Pre-Effect Script（前置脚本）：** `scale=1.2; offset=0,0.1,0`

详细桥接参数见 **[[GeckoLib 与 KBR 粒子关键帧|GeckoLib-and-KBR-Keyframes-zh]]**。

### 3. 编写高质量 LumenFX 特效的实用建议

- **静态常驻元素（法阵、核心球、光柱）：** 务必使用单次爆发（`"rate": 0.0` + `"bursts": [{"time": 0.0, "min": 1, "max": 1, "cycles": 1}]` + `"max_particles": 1`），不要用持续发射率堆叠，否则叠加混合会导致过曝发白。
- **生命周期颜色渐变（跨全版本严格兼容）：** 始终使用四通道 `[R, G, B, A]` 数组，每个通道可独立填写常数、`{min, max}` 或 `{keys: [{"time": 0.0, "value": ...}, ...]}`（请勿写成 `{"stops": [...]}`，以免在 `26.2 / 26.3` 严格解析器中报错；详见 [[AI Agent Skill\|AI-Agent-Skill-zh]] 与校验脚本）。
- **HDR 与泛光控制：** 面向 `26.2 / 26.3` 启用 `"render": { "hdr": true }`，叠加层可辅以适度的 `emissive_scale` / `bloom_intensity`；需要清晰轮廓的实体核心（如黑洞视界、卡通火焰、半透明冰晶）使用 `"blend": "alpha"`。
- **自定义 GLSL 片元着色器：** 将完整 `#version 330` `.fsh` 放入 `assets/<namespace>/shaders/vfx/<name>.fsh`，使用标准 `effectUV`、`effectColor`、`effectParticle`、`EffectFrame` 与 `Sampler0` 契约，即可同时兼容 `26.2 / 26.3` 与 `1.20.1–26.1.2`。
