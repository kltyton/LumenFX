# LumenFX · 原版实体材质扩展包（Vanilla Entity Materials）

本包是随 **LumenFX `0.4.7`**（Minecraft **1.20.1–26.3**，Forge / NeoForge / Fabric）一并提供的可选客户端示例资源包，既直接内置于运行 JAR 的资源包列表中，也提供内容完全一致的独立 ZIP 文件（放入 `.minecraft/resourcepacks/` 后在游戏内启用，两者任选其一即可）。

本包仅定义原版实体的静态与动态材质规则。如需在游戏内自动驱动动态湿度或其他环境表面状态，由接入 LumenFX `EntitySurfaceStateProvider` / `WorldSurfaceOverlay` 接口的客户端模组提供。

启用 **Iris（Forge `1.20.1` 使用 Oculus）与支持实体材质的兼容光影** 并在资源包菜单勾选 **「LumenFX · 原版实体材质」** 后，拥有相应纹理表面的原版实体即可获得贴合各自材质特性的动态反光、雨滴聚珠、涉水水线与自然风干效果。本包共收录 **29 份原版实体材质配置**（跨五个支持版本共 159 个拥有适用纹理的实体 ID；按当前游戏版本自动匹配）与 **6 张 LumenFX 原创法线/镜面贴图**，实体的基础颜色完全沿用玩家当前使用的资源包贴图；若玩家已启用外部 LabPBR 资源包，干燥状态下的法线与镜面细节同样会被优先保留。

---

## 代表性配置示例（可直接拆解学习）

| 材质类别 | 参考配置文件 | 配置思路与效果特点 |
| :--- | :--- | :--- |
| **铸铁与外部 LabPBR 叠层** | [铁傀儡（`iron_golem.json`）](assets/lumenfx/lumenfx/entity_surfaces/vanilla/metal/iron_golem.json) | 开启 `material.native_labpbr`，干燥时沿用当前资源包的法线与镜面图，淋雨或涉水后在金属表面叠加动态水膜与疏水微珠。 |
| **按纹理变体区分氧化阶段** | [铜傀儡（`copper_golem.json`）](assets/lumenfx/lumenfx/entity_surfaces/vanilla/metal/copper_golem.json) · [完全氧化（`oxidized_copper.json`）](assets/lumenfx/lumenfx/entity_surfaces/vanilla/metal/oxidized_copper.json) | 基础配置按实体类型设定新铜质感，特定氧化纹理规则采用更高 `priority`（`-80 > -100`），实现新铜→斑驳→锈蚀→铜绿的差异化表面响应。 |
| **半透明凝胶外壳** | [史莱姆（`slime.json`）](assets/lumenfx/lumenfx/entity_surfaces/vanilla/gel/slime.json) | 完整保留原版渲染器的半透明外层与内部核心几何，叠加润泽胶面高光、细微水珠与轻度湿态压暗。 |
| **多层毛皮与剪毛皮肤区分** | [毛皮（`fur.json`）](assets/lumenfx/lumenfx/entity_surfaces/vanilla/organic/fur.json) · [剪毛层（`sheared.json`）](assets/lumenfx/lumenfx/entity_surfaces/vanilla/organic/sheared.json) | 同一生物的毛层与底皮可分别设定吸湿深度与疏水权重，模拟真实吸湿变暗差异。 |
| **多孔木质与浸湿明度差** | [木船船体（`hulls.json`）](assets/lumenfx/lumenfx/entity_surfaces/vanilla/wood/hulls.json) | 为木材赋予明显的干湿色差与浸湿饱和度提升，对比金属与凝胶的低压暗表现。 |

---

## 基于本包编写自己的材质配置

1. 在你自己的资源包或模组资源目录 `assets/<你的命名空间>/lumenfx/entity_surfaces/` 下新建 `.json` 配置文件。
2. 用 `targets.entities` 匹配目标实体类型；若只需针对某个特定外观、变体或渲染层生效，补充 `targets.textures` 或 `targets.texture_prefixes`。
3. 本扩展包的基础规则优先级为 **`-100`**，特定纹理变体规则优先级为 **`-80`**。作者编写的自定义规则只需使用更高的 `priority`（例如 `0` 或 `20`），即可无冲突地接管并覆盖内置默认效果。
4. 如希望在干燥时保留玩家所装高清 LabPBR 资源包的细节，在 `material` 中启用 `"native_labpbr": true`，并设置 `"preset"` 作为缺省底材回退。

完整字段规范、10 类材质分区表、跨骨骼连续表面焊接（`block_merge.surface_groups`）与 Java API 见 **[实体动态 PBR 与多材质表面指南（中文）](https://github.com/kltyton/LumenFX/blob/main/docs/wiki/Entity-Dynamic-PBR-Surface-zh.md)**。

---

## English

**LumenFX · Vanilla Entity Materials** is an optional client resource pack included with **LumenFX `0.4.7`** across Minecraft **1.20.1–26.3** (Forge, NeoForge, and Fabric). Enable it directly from the in-game resource-pack menu (built into the mod JAR) or drop the identical standalone ZIP into `.minecraft/resourcepacks/`, together with **Iris** (or **Oculus** on Forge `1.20.1`) and an entity-material-capable shader pack.

This pack defines material rules only. Dynamic environmental surface states (such as rainfall or wetness) are supplied by client mods implementing LumenFX's `EntitySurfaceStateProvider` or `WorldSurfaceOverlay` hooks.

The pack ships **29 vanilla entity profiles** covering 159 distinct textured entity IDs across the five supported Minecraft versions and **6 original normal/specular maps**. Entities always keep their active albedo textures, geometry, and translucency; when `material.native_labpbr` is enabled, any matching `_n.png` / `_s.png` sidecars from the player's active LabPBR resource pack are preserved for dry detail while dynamic rain, wading waterlines, and gradual drying layer naturally on top.

- **Reference Profiles:** Start with [`iron_golem.json`](assets/lumenfx/lumenfx/entity_surfaces/vanilla/metal/iron_golem.json) (stacking wetness over external LabPBR packs), [`copper_golem.json`](assets/lumenfx/lumenfx/entity_surfaces/vanilla/metal/copper_golem.json) + [`oxidized_copper.json`](assets/lumenfx/lumenfx/entity_surfaces/vanilla/metal/oxidized_copper.json) (texture-specific overrides), [`slime.json`](assets/lumenfx/lumenfx/entity_surfaces/vanilla/gel/slime.json) (translucent gel), or [`hulls.json`](assets/lumenfx/lumenfx/entity_surfaces/vanilla/wood/hulls.json) (porous wood darkening).
- **Author Overrides:** Built-in base rules use priority `-100` and texture-specific rules use `-80`, so any custom profile in your own namespace with a higher priority overrides them cleanly. See the **[Entity Dynamic PBR Guide](https://github.com/kltyton/LumenFX/blob/main/docs/wiki/Entity-Dynamic-PBR-Surface.md)** for full JSON schemas and Java APIs.
