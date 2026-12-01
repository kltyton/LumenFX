<p align="right">
  <strong>English</strong> | <a href="Home-zh">简体中文</a>
</p>

# Welcome to the LumenFX Wiki

**LumenFX** is a lightweight, resource-driven cross-engine VFX runtime for Minecraft supporting **LumenFX JSON**, **Effekseer (`.efkefc` / `.efk`)**, **Unity ParticleSystem (Shuriken)** exports, **Unreal Engine Niagara** (CPU VectorVM, GPU compute SPIR-V, direct `.uasset`, and SimCache `.lfsc`), and **Photon `.fx`** assets across **Minecraft 1.20.1, 1.21.1, 26.1.2, 26.2, and 26.3** (Forge, NeoForge, and Fabric).

> **Fork Relationship:** LumenFX is a fork of **[Photon](https://github.com/Low-Drag-MC/Photon)** (Photon 26.2 by KilaBash / Low-Drag-MC). It preserves Photon's `.fx` particle core while removing the in-game editor from the runtime JAR and unifying the entire engine over the `LumenGpu` HAL — delivering Renderpearl Vulkan / OpenGL with OIT on 26.2 & 26.3 and a unified DirectGL OpenGL backend on 1.20.1–26.1.2.

---

## Architecture Overview

```mermaid
flowchart LR
    UE[Unreal Engine Niagara / .uasset] --> C[Offline Compiler / UAsset Loader]
    U[Unity ParticleSystem] --> E[Unity Editor Exporter]
    EFK[Effekseer .efkefc / .efk] --> L[Client Resource Reload]
    BB[Blockbench + ParticleCue Studio] --> R[Effect JSON / GLSL / Textures / LFSC]
    P[Photon .fx Assets] --> L
    C --> R
    E --> R
    R --> L
    L --> S[WorldEffectPlayback, Budget/LOD & Worker Pool]
    API[Mod Java API: VfxEffects / EffekseerEffects / EffectHandle] --> S
    S --> EX[Decoupled Extract Snapshot & GPU/VRAM Pool]
    EX --> B{LumenGpu HAL Backend}
    B -->|26.2 / 26.3 Vulkan-Capable| VK[Renderpearl Vulkan + OIT Pipeline]
    B -->|26.2 / 26.3 Fallback / Iris / 1.20.1–26.1.2| GL[Unified DirectGL / OpenGL Pipeline]
```

---

## Documentation Index

| Page | Topics Covered |
| :--- | :--- |
| **[[Getting Started\|Getting-Started]]** | Mod installation, supported 10-target matrix (`0.4.1`), Sighs Maven coordinates, Java API quickstart (`VfxEffects`, `EffekseerEffects`, `EffectHandle`, `VfxBoneSocketRegistry`, `VfxViewportRenderer`), and runtime JVM tuning flags. |
| **[[Example Effects & Showcase Pack\|Examples]]** | Complete developer guide to the 15 standalone example effects (`classic/*`, `photon/*`, `bonus/*`), custom GLSL shaders, `.lfmesh` models, and Java/keyframe usage in [`examples/showcase-pack`](https://github.com/kltyton/LumenFX/tree/main/examples/showcase-pack) (never bundled into runtime JARs). |
| **[[Effect Format Reference\|Effect-Format-Reference]]** | Resource layout, LumenFX JSON v1 schema, curves/ranges, shapes, emitters, renderers, and custom GLSL fragment shaders. |
| **[[Niagara, Unity, Effekseer & Photon Workflow\|Niagara-and-Unity-Workflow]]** | Using the Unity UPM Editor Plugin, Unreal Engine 5 Editor Plugin / Niagara CLI / `.uasset` loader, pure-Java Effekseer `.efkefc` / `.efk` runtime & CLI converter, Photon `.fx`, and Blockbench authoring with **[ParticleCue Studio](https://github.com/kltyton/ParticleCue-Studio)**. |
| **[[GeckoLib & KBR Particle Keyframes\|GeckoLib-and-KBR-Keyframes]]** | Triggering LumenFX effects from Blockbench `particle_effects` keyframes on GeckoLib 4.x / 5.x, KBR, PAL / PALMore, and AnimCue with 3D locator tracking and `LumenFxKeyframeBridge`. |
| **[[Graphics Backends & Compatibility\|Graphics-Backends-and-Compatibility]]** | Unified `LumenGpu` HAL (Renderpearl Vulkan/OpenGL + OIT on 26.2/26.3, DirectGL on 1.20.1–26.1.2), GPU Ribbon, Particle Budget & Dynamic LOD, VRAM Pool, Vibrant Visuals `.texture_set.json`, and optional Iris / Sodium / GeckoLib / KBR / PAL / AnimCue / KilaGraph compatibility. |
| **[[Fork Lineage & Licensing\|Fork-and-Licensing]]** | Relationship to upstream Photon 26.2, attribution requirements, MIT & CC BY-NC-SA 4.0 licensing breakdown. |
| **[[AI Agent Skill (Experimental)\|AI-Agent-Skill]]** | Experimental AI Agent Skill ([`skills/lumenfx-vfx`](https://github.com/kltyton/LumenFX/tree/main/skills/lumenfx-vfx)) with strict JSON v1 / GLSL 330 references and a zero-dependency validator script for Codex, Antigravity, Claude Code, and Cursor. |
