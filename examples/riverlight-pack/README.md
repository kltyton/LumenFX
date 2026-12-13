# 江上星河 · Riverlight

本目录是随 LumenFX 提供的独立开源特效资源包，包含两组面向开阔夜空与水面场景打造的东方意境视觉特效。

> **独立包声明**：本包独立于 LumenFX 核心运行库、原版实体材质包与原版方块材质包，**不包含**光影、角色模型或任何第三方方块材质，也不会打入 LumenFX 的运行 JAR 中。

---

## 收录特效

将本目录复制或打包为 ZIP 放入 `.minecraft/resourcepacks/` 并启用，搭配 LumenFX `0.4.7+` 即可在拥有命令权限的单人世界或通过 Java API（`VfxEffects.spawn(...)`）生成。建议于夜晚开阔水面上方触发，镜头距特效中心约 8–10 格以获得最佳层次感：

| 特效 ID | 画面表现 | 引用的 UE5 Niagara 素材 |
| :--- | :--- | :--- |
| `riverlight:celestial_tide` | 流光星潮与双层倾斜消散光环，伴随实时发射的星芒微粒 | `FX_Star_01`、`FX_Mat_DissolveRing`、`T_Star_01` |
| `riverlight:ink_moon` | 水墨青绿流岚与月下远山剪影，结合实时明月与星轨层次 | `FX_Aura_01` |

---

## 技术原理与开源署名

- **离线烘焙 + 实时 GLSL 合成**：本包所用的三组 Niagara 系统与 `T_Star_01` 纹理，已在 Unreal Engine 5.9 中离屏渲染为每组 **64 帧**（按 `8 × 8` 排列，单帧 `320 × 320` 像素）的序列图集；游戏内由 LumenFX 自定义 GLSL 着色器完成相邻帧平滑插值，并实时绘制星轨、山脊、月相与动态粒子，**运行时无需安装 Unreal Engine，也不执行 Niagara 虚拟机**。
- **第三方开源素材许可**：`FX_Star_01`、`FX_Mat_DissolveRing`、`FX_Aura_01` 与 `T_Star_01` 由 **[Kurie](https://github.com/Kurie-vfx/UE5-VFX-MasterMaterial-Library/tree/d314fa143760d737541b8bbb30b43024a1d73ad9)** 创作并基于 **MIT 许可证** 发布。完整许可原文已随包保留于 [`licenses/Kurie-MIT.txt`](licenses/Kurie-MIT.txt)，二次分发时请保留该许可文件。

---

## English

**Riverlight (江上星河)** is a standalone MIT-licensed example resource pack for **LumenFX `0.4.7+`**, featuring two atmospheric night-sky effects designed for open water vistas (best viewed at night roughly 8–10 blocks from the effect center):

| Effect ID | Visual Composition | Source UE5 Niagara Assets |
| :--- | :--- | :--- |
| `riverlight:celestial_tide` | Flowing star tide with twin tilted dissolve rings and real-time spark emitters | `FX_Star_01`, `FX_Mat_DissolveRing`, `T_Star_01` |
| `riverlight:ink_moon` | Moonlit mountain silhouettes veiled in flowing cyan-emerald mist | `FX_Aura_01` |

- **How It Runs:** The three UE5 Niagara systems and `T_Star_01` were rendered offscreen in Unreal Engine 5.9 into 64-frame flipbooks (`8 × 8` grid, `320 × 320` px per frame). LumenFX's custom GLSL shaders smoothly interpolate between adjacent frames while compositing real-time star trails, silhouettes, moonlight, and live particles—no Unreal Engine installation or in-game Niagara VM is required.
- **Attribution & License:** The Niagara source assets and `T_Star_01` are authored by **[Kurie](https://github.com/Kurie-vfx/UE5-VFX-MasterMaterial-Library/tree/d314fa143760d737541b8bbb30b43024a1d73ad9)** under the **MIT License** (retained in [`licenses/Kurie-MIT.txt`](licenses/Kurie-MIT.txt)). This pack is completely independent of LumenFX's vanilla entity/block packs and bundles no shader packs, character models, or third-party block textures.
