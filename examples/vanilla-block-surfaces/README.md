# LumenFX · 原版方块基础材质（Vanilla Block Surfaces）

本扩展包为对应 Minecraft 版本的原版方块与常见方块实体（如钟、告示牌、箱子）提供轻量级 **LabPBR 基础法线、孔隙度与镜面反射贴图**，完整保留原版底色与动态贴图帧序，便于玩家在没有专门高清 PBR 材质包时快速体验方块法线起伏与雨天光影反光。

> **独立包声明**：本包与「LumenFX · 原版实体材质」相互独立，可在资源包菜单中各自开关；包内**不包含**任何基础颜色贴图、角色模型、光影包或粒子特效。

---

## 使用方式与优先级建议

1. 在游戏 **选项 → 资源包** 中单独启用对应版本的 **「LumenFX · 原版方块基础材质」**。
2. 在支持 LabPBR 的光影设置中开启资源包 PBR 支持（例如 Complementary Reimagined 的 `labPBR`、Photon 光影的 `Normal Mapping` / `Specular Mapping` 或 BSL 的 `Advanced Materials → labPBR 1.3`）。
3. **强烈推荐优先使用专门制作的第三方 PBR 材质包**：若你同时安装了高清或手绘 PBR 材质包，请将其拖放在本基础包**上方**，让本包仅作缺省回退使用。
4. 若你使用的第三方资源包替换了原版底色、UV 布局或动画帧序，却未附带完整的法线/高光贴图，请关闭本基础包，以免法线纹理与底色细节错位。实际表面质感亦取决于当前光影及方块所用渲染器对各 LabPBR 通道的读取策略。

## 构建生成方式

本扩展包通过 Gradle 任务 `packageVanillaBlockMaterials` 在构建阶段按目标 Minecraft 版本自动派生对应的法线与镜面贴图（保持原版动画贴图帧序与目录结构），生成对应版本的独立 ZIP 资源包。

---

## English

**LumenFX · Vanilla Block Surfaces** is an optional, standalone fallback LabPBR resource pack that supplies basic normal, porosity, and specular maps for vanilla block sprites and common block-entity textures (such as bells, signs, and chests) while preserving vanilla base colors and animation frame timing.

- **How to Enable:** Activate **Vanilla Block Surfaces** in **Options → Resource Packs** (independent from **LumenFX · Vanilla Entity Materials**) and enable LabPBR resource-pack support in your shader pack. This pack adds no albedo textures, character models, shader packs, or playable VFX.
- **Pack Priority:** **Place dedicated hand-authored PBR resource packs above this fallback** for best visual fidelity. Disable this pack if another resource pack alters vanilla base colors, UVs, or animation strips without providing complete companion PBR maps, so normal relief never drifts out of alignment.
- **Build-Time Generation:** Built per Minecraft version via the Gradle `packageVanillaBlockMaterials` task to match that version's exact block sprites and animated frame sequences.
