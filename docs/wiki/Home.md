<p align="right">
  <strong>English</strong> | <a href="Home-zh">简体中文</a>
</p>

# Welcome to the LumenFX Wiki

**LumenFX** is a lightweight, resource-driven cross-engine VFX and dynamic entity PBR runtime for **Minecraft 1.20.1, 1.21.1, 26.1.2, 26.2, and 26.3** (Forge, NeoForge, and Fabric), supporting **LumenFX JSON**, pure-Java **Effekseer (`.efkefc` / `.efk`)**, clean-room **`.fx`** archives, **Unity ParticleSystem (Shuriken)** exports, and **Unreal Engine Niagara** (CPU VectorVM, GPU compute SPIR-V, direct `.uasset`, and SimCache `.lfsc`), alongside Iris-compatible **Entity Dynamic PBR, weather wetness, and cross-bone connected reflections**.

> **Independent MIT Runtime:** LumenFX is an independent, original runtime licensed under **MIT** (see [NOTICE](https://github.com/kltyton/LumenFX/blob/main/NOTICE) and [[Licensing & Clean-Room Notice|Fork-and-Licensing]]). All previously bundled Photon / LDLib2 / KilaGraph / `expr` code and assets have been completely removed.

---

## Architecture Overview

```mermaid
flowchart LR
    UE[Unreal Engine Niagara / .uasset] --> C[Offline Compiler / UAsset Loader]
    U[Unity ParticleSystem] --> E[Unity Editor Exporter]
    EFK[Effekseer .efkefc / .efk] --> L[Client Resource Reload]
    BB[Blockbench + ParticleCue Studio] --> R[Effect JSON / GLSL / Textures / LFSC]
    FX[Clean-Room .fx NBT Archives] --> L
    PBR[Entity Dynamic PBR Profiles & Zones] --> L
    C --> R
    E --> R
    R --> L
    L --> S[WorldEffectPlayback, Budget/LOD & Worker Pool]
    API[Mod Java API: VfxEffects / EffekseerEffects / EntitySurfaceOverlays] --> S
    S --> EX[Decoupled Extract Snapshot & GPU/VRAM Pool]
    EX --> B{LumenGpu HAL Backend}
    B -->|26.2 / 26.3 Vulkan (incl. 26.3 Iris 1.12+)| VK[Renderpearl Vulkan + OIT + Iris 1.12+ Entity PBR Pipeline]
    B -->|26.2 Iris / Fallback / 1.20.1–26.1.2| GL[Unified DirectGL / OpenGL + Iris Entity PBR Pipeline]
```

---

## Documentation Index

| Page | Topics Covered |
| :--- | :--- |
| **[[Getting Started\|Getting-Started]]** | Mod installation, 10-target `0.4.7` support matrix, Sighs Maven coordinates, Java API quickstart (`VfxEffects`, `EffekseerEffects`, `VfxCameraShakes`, `MaterialSlotOverlays`, `VfxBoneSocketRegistry`, `VfxViewportRenderer`), and enabling entity materials. |
| **[[Entity Dynamic PBR & Multi-Material Surfaces\|Entity-Dynamic-PBR-Surface]]** | Cross-version dynamic entity PBR, 10 material classes, 23 reusable presets, cross-bone connected reflections (`block_merge`), animation-following droplets, client extension APIs (`WorldSurfaceOverlay` / `EntitySurfaceStateProvider`), and built-in vanilla packs. |
| **[[UE Entity Material Baking\|UE-Entity-Material-Baking]]** | Export lit glTF material bakes from Unreal Editor and import them as LumenFX entity surface profiles and LabPBR maps. |
| **[[Example Effects & Showcase Pack\|Examples]]** | Developer guide to all **27** standalone particle showcase effects (+8 `aether/*` and +4 `cinema/*`) and the **Riverlight** UE5 Niagara flipbook-composited pack (never bundled into runtime JARs). |
| **[[Effect Format Reference\|Effect-Format-Reference]]** | Resource layout, LumenFX JSON v1 schema, curves/ranges, shapes, emitters, renderers, and custom GLSL fragment shaders. |
| **[[Niagara, Unity, Effekseer & .fx Workflow\|Niagara-and-Unity-Workflow]]** | Unity UPM Editor Plugin, Unreal Engine 5 Editor Plugin / Niagara & DXIL CLI compiler / `.uasset` loader, pure-Java Effekseer `.efkefc` / `.efk` runtime & CLI converter, clean-room `.fx` archive support, and Blockbench authoring via **[ParticleCue Studio](https://github.com/kltyton/ParticleCue-Studio)**. |
| **[[GeckoLib & KBR Particle Keyframes\|GeckoLib-and-KBR-Keyframes]]** | Triggering LumenFX effects from Blockbench `particle_effects` keyframes on GeckoLib 4.x / 5.x, KBR, PAL / PALMore, and AnimCue with 3D locator tracking and `LumenFxKeyframeBridge`. |
| **[[Graphics Backends & Compatibility\|Graphics-Backends-and-Compatibility]]** | Unified `LumenGpu` HAL (Renderpearl Vulkan/OpenGL + OIT on 26.2/26.3, DirectGL on 1.20.1–26.1.2), startup pipeline prewarming, Iris/Oculus integration (including MC 26.3 Iris `1.12+` Vulkan & OpenGL), Sodium `0.9.4+`, Particle Budget & Dynamic LOD, VRAM Pool, Vibrant Visuals, and optional mod compatibility matrix. |
| **[[AI Agent Skill (Experimental)\|AI-Agent-Skill]]** | Open-standard Agent Skill for Codex, Antigravity, Claude Code, and Cursor covering strict VFX JSON/GLSL validation and entity PBR authoring. |
| **[[Licensing & Clean-Room Notice\|Fork-and-Licensing]]** | MIT licensing summary, clean-room removal of legacy Photon/LDLib2/KilaGraph/`expr` code, and remaining third-party notices. |
