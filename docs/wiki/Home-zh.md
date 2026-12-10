<p align="right">
  <a href="Home">English</a> | <strong>简体中文</strong>
</p>

# 欢迎来到 LumenFX Wiki

**LumenFX** 是一款面向 Minecraft 的轻量级、纯资源驱动跨引擎粒子特效运行库，同时支持 **LumenFX JSON**、**Effekseer（`.efkefc` / `.efk`）**、**Unity ParticleSystem（Shuriken）** 导出资源与 **Unreal Engine Niagara**（CPU VectorVM、GPU SPIR-V 计算着色器、`.uasset` 直接加载与 SimCache `.lfsc`），覆盖 **Minecraft 1.20.1、1.21.1、26.1.2、26.2 与 26.3**（Forge、NeoForge、Fabric）。

> **独立 MIT 运行库声明：** LumenFX 为独立原创的 **MIT** 开源运行库（详见 [NOTICE](https://github.com/kltyton/LumenFX/blob/main/NOTICE) 与 [[开源许可与净室声明|Fork-and-Licensing-zh]]）。此前包含的全部 Photon / LDLib2 / KilaGraph 代码与资源已彻底清退。

---

## 架构总览

```mermaid
flowchart LR
    UE[Unreal Engine Niagara / .uasset] --> C[离线编译器 / UAsset 加载器]
    U[Unity ParticleSystem] --> E[Unity 编辑器导出器]
    EFK[Effekseer .efkefc / .efk] --> L[客户端资源重载]
    BB[Blockbench + ParticleCue Studio] --> R[效果 JSON / GLSL / 纹理 / LFSC]
    P[Photon .fx 资产] --> L
    C --> R
    E --> R
    R --> L
    L --> S[WorldEffectPlayback、预算/LOD 与工作线程池]
    API[模组 Java API: VfxEffects / EffekseerEffects / EffectHandle] --> S
    S --> EX[提取/绘制解耦快照与显存/GPU 资源池]
    EX --> B{LumenGpu HAL 后端}
    B -->|26.2 / 26.3 支持 Vulkan| VK[Renderpearl Vulkan + OIT 渲染管线]
    B -->|26.2 / 26.3 自动回退 / Iris / 1.20.1–26.1.2| GL[统一 DirectGL / OpenGL 渲染管线]
```

---

## 文档目录

| 页面 | 内容概要 |
| :--- | :--- |
| **[[快速入门与 API\|Getting-Started-zh]]** | 玩家安装步骤、10 目标支持矩阵（`0.4.1`）、Sighs Maven 依赖配置、Java API 快速上手（`VfxEffects` / `EffekseerEffects` / `EffectHandle` / `VfxBoneSocketRegistry` / `VfxViewportRenderer`）及运行时 JVM 调优参数。 |
| **[[示例特效与参考资源包\|Examples-zh]]** | 收录全部 15 组独立示例特效（`classic/*` 入门模板、`photon/*` 对标场景、`bonus/*` 复合大招）、自定义 GLSL 着色器与 `.lfmesh` 模型源码（位于 [`examples/showcase-pack`](https://github.com/kltyton/LumenFX/tree/main/examples/showcase-pack)，不打入库本体 JAR）。 |
| **[[效果格式与着色器参考\|Effect-Format-Reference-zh]]** | 资源目录约定、LumenFX JSON v1 字段表、曲线与随机范围、发射形状、渲染器与自定义 GLSL 片元着色器。 |
| **[[Niagara、Unity、Effekseer 与 Photon 工作流\|Niagara-and-Unity-Workflow-zh]]** | Unity UPM 编辑器插件、Unreal Engine 5 编辑器插件 / Niagara 离线编译器 / `.uasset` 直接加载、纯 Java Effekseer `.efkefc` / `.efk` 运行时与单 JAR CLI 转换器、Photon `.fx`，以及通过 **[ParticleCue Studio](https://github.com/kltyton/ParticleCue-Studio)** 在 Blockbench 中可视化创作特效与 KilaGraph 着色器。 |
| **[[GeckoLib 与 KBR 粒子关键帧\|GeckoLib-and-KBR-Keyframes-zh]]** | 在 GeckoLib 4.x / 5.x、KBR、PAL / PALMore 与合拍（AnimCue）的 Blockbench `particle_effects` 关键帧中触发 LumenFX 特效、3D 定位点跟随与 `LumenFxKeyframeBridge` API。 |
| **[[图形后端与模组兼容\|Graphics-Backends-and-Compatibility-zh]]** | 统一 `LumenGpu` HAL（26.2/26.3 Renderpearl Vulkan + OIT / OpenGL 自动回退，1.20.1–26.1.2 DirectGL）、GPU Ribbon、粒子预算与动态 LOD、VRAM 资源池、Vibrant Visuals `.texture_set.json` 以及 Iris / Sodium / GeckoLib / KBR / PAL / AnimCue / KilaGraph 可选兼容说明。 |
| **[[开源许可与净室声明\|Fork-and-Licensing-zh]]** | MIT 许可明细、已清退旧 Photon / LDLib2 / KilaGraph 代码声明与其余第三方许可说明。 |
| **[[AI Agent Skill（实验性功能）\|AI-Agent-Skill-zh]]** | 面向 Codex、Antigravity、Claude Code 与 Cursor 的实验性 LumenFX 专用技能包（[`skills/lumenfx-vfx`](https://github.com/kltyton/LumenFX/tree/main/skills/lumenfx-vfx)），内置 JSON v1 / GLSL 330 规范参考与零依赖校验脚本。 |
