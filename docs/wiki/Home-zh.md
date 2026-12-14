<p align="right">
  <a href="Home">English</a> | <strong>简体中文</strong>
</p>

# 欢迎来到 LumenFX Wiki

**LumenFX** 是一款面向 Minecraft **1.20.1、1.21.1、26.1.2、26.2 与 26.3**（Forge、NeoForge、Fabric）的轻量级、纯资源驱动跨引擎视觉特效与实体动态 PBR 运行库：同时支持 **LumenFX JSON**、纯 Java **Effekseer（`.efkefc` / `.efk`）**、独立净室 **`.fx`** 资产、**Unity ParticleSystem（Shuriken）** 导出资源与 **Unreal Engine Niagara**（CPU VectorVM、GPU SPIR-V 计算、`.uasset` 直接加载与 SimCache `.lfsc`），并在搭配 Iris 与兼容光影时提供完整的**实体动态 PBR、物理天气浸湿与跨骨骼连续反光**能力。

> **独立 MIT 运行库声明：** LumenFX 为独立原创的 **MIT** 开源运行库（详见 [NOTICE](https://github.com/kltyton/LumenFX/blob/main/NOTICE) 与 [[开源许可与净室声明|Fork-and-Licensing-zh]]）。此前包含的全部 Photon / LDLib2 / KilaGraph / `expr` 代码与资源均已彻底清退。

---

## 架构总览

```mermaid
flowchart LR
    UE[Unreal Engine Niagara / .uasset] --> C[离线编译器 / UAsset 加载器]
    U[Unity ParticleSystem] --> E[Unity 编辑器导出器]
    EFK[Effekseer .efkefc / .efk] --> L[客户端资源重载]
    BB[Blockbench + ParticleCue Studio] --> R[效果 JSON / GLSL / 纹理 / LFSC]
    FX[净室 .fx NBT 资产] --> L
    PBR[实体动态 PBR Profile & 分区图] --> L
    C --> R
    E --> R
    R --> L
    L --> S[WorldEffectPlayback、预算/LOD 与工作线程池]
    API[模组 Java API: VfxEffects / EffekseerEffects / EntitySurfaceOverlays] --> S
    S --> EX[提取/绘制解耦快照与显存/GPU 资源池]
    EX --> B{LumenGpu HAL 后端}
    B -->|26.2 / 26.3 支持 Vulkan（含 26.3 Iris 1.12+）| VK[Renderpearl Vulkan + OIT + Iris 1.12+ 实体 PBR 管线]
    B -->|26.2 Iris / 自动回退 / 1.20.1–26.1.2| GL[统一 DirectGL / OpenGL + Iris 实体动态 PBR 管线]
```

---

## 文档目录

| 页面 | 内容概要 |
| :--- | :--- |
| **[[快速入门与 API\|Getting-Started-zh]]** | 玩家安装步骤、10 目标 `0.4.7` 支持矩阵、Sighs Maven 依赖配置、Java API 快速上手（`VfxEffects` / `EffekseerEffects` / `VfxCameraShakes` / `MaterialSlotOverlays` / `VfxBoneSocketRegistry` / `VfxViewportRenderer`）与实体材质开启方式。 |
| **[[实体动态 PBR 与多材质表面\|Entity-Dynamic-PBR-Surface-zh]]** | 全版本实体动态 PBR、10 类光学材质分区、23 种基材预设、跨骨骼连续反光（`block_merge`）、随动水珠、客户端扩展接口（`WorldSurfaceOverlay` / `EntitySurfaceStateProvider`）与内置原版包。 |
| **[[UE 材质编辑器烘焙实体表面\|UE-Entity-Material-Baking]]** | 从 Unreal Editor 导出 glTF 烘焙贴图并导入为 LumenFX 实体材质配置与 LabPBR 贴图。 |
| **[[示例特效与参考资源包\|Examples-zh]]** | 收录 **27 组**独立粒子示例特效（含 8 组 `aether/*` 与 4 组 `cinema/*`）与「江上星河 · Riverlight」UE5 序列合成包（均不打入运行 JAR）。 |
| **[[效果格式与着色器参考\|Effect-Format-Reference-zh]]** | 资源目录约定、LumenFX JSON v1 字段表、曲线与随机范围、发射形状、渲染器与自定义 GLSL 片元着色器。 |
| **[[Niagara、Unity、Effekseer 与 .fx 工作流\|Niagara-and-Unity-Workflow-zh]]** | Unity UPM 编辑器插件、Unreal Engine 5 编辑器插件 / Niagara & DXIL 离线编译器 / `.uasset` 直接加载、纯 Java Effekseer `.efkefc` / `.efk` 运行时与单 JAR CLI、独立净室 `.fx` 资产兼容，以及 **[ParticleCue Studio](https://github.com/kltyton/ParticleCue-Studio)** Blockbench 可视化创作。 |
| **[[GeckoLib 与 KBR 粒子关键帧\|GeckoLib-and-KBR-Keyframes-zh]]** | 在 GeckoLib 4.x / 5.x、KBR、PAL / PALMore 与合拍（AnimCue）的 Blockbench `particle_effects` 关键帧中触发 LumenFX 特效、3D 定位点跟随与 `LumenFxKeyframeBridge` API。 |
| **[[图形后端与模组兼容\|Graphics-Backends-and-Compatibility-zh]]** | 统一 `LumenGpu` HAL（26.2/26.3 Renderpearl Vulkan + OIT / OpenGL 自动回退，1.20.1–26.1.2 DirectGL）、全量管线预热、Iris/Oculus 光影兼容（含 26.3 Iris `1.12+` Vulkan/OpenGL 双后端）、Sodium `0.9.4+` 兼容、粒子预算与动态 LOD、VRAM 资源池、Vibrant Visuals 与可选模组兼容矩阵。 |
| **[[AI Agent Skill（实验性）\|AI-Agent-Skill-zh]]** | 面向 Codex / Antigravity / Claude Code / Cursor 的专用技能包（粒子 JSON / GLSL 严格校验脚本与实体动态 PBR 制作指南）。 |
| **[[开源许可与净室声明\|Fork-and-Licensing-zh]]** | MIT 许可明细、已清退旧 Photon / LDLib2 / KilaGraph / `expr` 代码声明与其余第三方组件许可说明。 |
