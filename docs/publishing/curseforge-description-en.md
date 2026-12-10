<!-- ====================================================================== -->
<!-- ONE-SENTENCE ABOUT / SUMMARY (Paste into CurseForge Summary field)     -->
<!-- ====================================================================== -->
<!--
A lightweight cross-engine VFX runtime bringing Unity, Unreal Niagara (.uasset), Effekseer (.efkefc/.efk), dynamic lights, volumetric fog, and custom GLSL particle VFX to Minecraft with automatic Vulkan/OpenGL support.
-->

# ✨ LumenFX

**A lightweight, resource-driven next-gen VFX runtime for Minecraft — bringing Unity ParticleSystem, Unreal Engine Niagara (including `.uasset`), Effekseer (`.efkefc` / `.efk`), dynamic lights, volumetric fog, 3D mesh swarms, and custom GLSL shaders to life with built-in HDR bloom and automatic Vulkan / OpenGL rendering.**

> **Independent Open-Source Runtime:** LumenFX is an independent, MIT-licensed cross-engine client VFX runtime supporting Minecraft **1.20.1, 1.21.1, 26.1.2, 26.2, and 26.3** across **Forge, NeoForge, and Fabric**. All previously bundled Photon / LDLib2 / KilaGraph code and assets have been completely removed.

---

## 🌟 Visual Showcase

*All 10 live animated captures below were captured live in-game using LumenFX's native renderer — **no shader mod required!** Every effect is also available in the official [`examples/showcase-pack`](https://github.com/kltyton/LumenFX/tree/main/examples/showcase-pack) resource pack.*

### 💡 Dynamic Point & Spot Lights
Real-time colored point and spot lights that illuminate blocks, pillars, and world geometry — paired with glowing Fresnel orbs, vertical light beams, and pentagram magic seals.

![Dynamic Point & Spot Lights](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/01_dynamic_lights.gif)

### 🌫️ Volumetric Lights & Fog Volumes
3D raymarched fog volumes, warm interior point/spot lights, and depth-soft volumetric light shafts streaming through temple doorways with illuminated dust motes.

![Volumetric Lights & Fog Volumes](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/02_volumetric_light_shafts.gif)

### 🎨 All-in-One Procedural VFX Materials (Custom GLSL)
Drive custom fragment shaders for cel-shaded toon fireballs, crisp HDR energy rings, crackling lightning arcs, translucent Fresnel forcefields, swirling astral vortices, cellular dissolve cores, organic flames, and glowing ground sigils.

![All-in-One Procedural VFX Materials](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/03_kila_material_gallery.gif)

### 💥 Real-Time Particle Collision
Gravity-driven sparkle showers colliding against real Minecraft stairs, slabs, and walls — bouncing, damping, cascading across every step, and spilling onto the grass.

![Real-Time Particle Collision](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/04_particle_collision.gif)

### 🦊 3D Hologram Mesh Swarms
Render custom 3D `.lfmesh` and glTF models as particle swarms with animated horizontal hologram scanlines, edge glow, and dynamic ground lighting.

![3D Hologram Mesh Swarms](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/05_hologram_fox_swarm.gif)

### 🕳️ Black Hole & Relativistic Accretion Disk
Combine opaque pitch-black event horizons, blazing Einstein photon rings, tilted swirling accretion disk shaders, relativistic polar jets, and orbiting star dust.

![Black Hole & Relativistic Accretion Disk](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/06_supernova_black_hole.gif)

### 🔮 Arcane Mandala & Multi-Ribbon Trails
Weave smooth, multi-layered glowing ribbons, orbital curves, and double-layered rotating golden-cyan arcane hexagram seals directly in the world.

![Arcane Mandala & Multi-Ribbon Trails](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/07_arcane_prism_ribbons.gif)

### ⚡ Orbital Plasma Cannon & Shockwave Impact
Sky-to-ground HDR plasma pillars with rising charge rings, expanding ground shockwave rings, deferred ground scorch decals, volumetric mist, and bouncing sparks.

![Orbital Plasma Cannon & Shockwave Impact](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/08_orbital_plasma_beam.gif)

### ❄️ Crystalline 3D Frost Nova
Erupting faceted 3D hexagonal ice crystal spires with translucent glacial Fresnel shading, glowing snowflake ground seals, cryogenic volumetric fog, and snowflakes.

![Crystalline 3D Frost Nova](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/09_frost_nova_shatter.gif)

### 🌸 Celestial Sakura & Golden Firefly Sanctuary
Noise-driven drifting cherry blossom petals, HDR glowing golden fireflies, multi-color localized dynamic lighting, and dreamy moonlit volumetric mist.

![Celestial Sakura & Golden Firefly Sanctuary](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/10_celestial_sakura_sanctuary.gif)

---

## ⚡ Why Players & Modpack Makers Love LumenFX

- **One Unified Download — Zero Backend Headaches (26.2 & 26.3):** No separate "Vulkan edition" or "OpenGL edition" to worry about! On Minecraft 26.2 and 26.3, LumenFX integrates with Renderpearl, post-translucent-entity opaque depth capture, and Order-Independent Transparency (OIT) to automatically use **Vulkan** when your GPU and mod list support it, and seamlessly falls back to **OpenGL** when needed (including dynamic Iris `colortexN` / `AFTER_DOF` deferred compositing and linear HDR handoff with shader packs), while lossless compute-shader packaging keeps JAR sizes compact.
- **Unified `LumenGpu` DirectGL Engine on 1.20.1, 1.21.1 & 26.1.2:** Every supported Minecraft version shares the unified `LumenGpu` HAL with built-in HDR Bloom, custom GLSL material shaders, per-instance material parameter overrides, depth soft particles, weapon-trail Catmull–Rom ribbon sweeps (`CustomSideVector` / `setBladeSegment`), complete Photon `.fx` timelines/forcefields/collisions/sub-emitters, pure-Java **Effekseer (`.efkefc` / `.efk`)** runtime & single-JAR converter CLI, zero-readback GPU Niagara & GPU Ribbon rendering, GPU-driven JSON particles, Nanite cluster LOD meshes, 3D Gaussian Splatting, Runtime Virtual Textures (RVT), Groom hair strands, Vibrant Visuals `.texture_set.json` PBR support, volumetric fog/decals/lights, and 3D OpenAL spatial audio.
- **High-Throughput Multi-Threaded Simulation, `/tick` Time Dilation & VRAM Pool:** Lock-free work-stealing worker pools with adaptive simulation routing, decoupled immutable frame extraction, GPU prewarm and shader/pipeline caching, configurable global particle budgets with dynamic distance LOD, world geometry/environment caching with instant block-change invalidation, moving reference frames, `/tick rate` / `/tick freeze` / `/tick step` time-dilation support, centralized VRAM/GPU resource pooling, pre-compiled Niagara parameter bindings, hoisted VectorVM execution, and ring-buffered GPU uploads keep frame pacing smooth across all 10 targets.
- **Lightweight Runtime & Dedicated-Server Safe:** Fabric builds require Fabric API for the matching Minecraft version. The runtime JAR ships without any in-game editor or demo assets and maintains strict dedicated-server classloading isolation. Optional soft-compatibility with **Iris**, **Sodium**, **GeckoLib (4.x / 5.x)**, **KBR / KBR-Lite**, **PAL / PALMore**, and **AnimCue** activates automatically when those mods are present.
- **Animation Particle Keyframes, Bone Sockets & Preview Viewport:** Optional zero-dependency soft-compat across all 10 targets for **GeckoLib (4.x / 5.x)**, **KBR / KBR-Lite**, **PAL / PALMore**, and **AnimCue (0.1.2+)** — supporting 6-DOF bone/socket attachment (`VfxBoneSocketRegistry`), isolated offscreen/UI preview rendering (`VfxViewportRenderer`), 3D locator and 3-axis bend pose tracking via `LumenFxKeyframeBridge.trigger(...)`, seamless KBR coexistence, and Vanilla → KBR → LumenFX priority routing with authoritative server `epoch` synchronization for AnimCue local & multiplayer scenes.
- **Cross-Engine Power & Official Creator Plugins:** Runs native LumenFX JSON effects, **Effekseer `.efkefc` / `.efk`** packages (AAA Particles-compatible resource layout, no native JNI required), **Photon `.fx`** assets, offline-exported **Unity ParticleSystem (Shuriken)** hierarchies (with a dedicated **Unity UPM Editor Plugin**), and **Unreal Engine Niagara** systems (CPU VectorVM, GPU compute, SimCache, and direct **UE5 `.uasset`** loader, with a dedicated **UE5 `.uplugin` Editor Plugin** & CLI compiler) — plus Blockbench visual authoring via **[ParticleCue Studio](https://github.com/kltyton/ParticleCue-Studio)**.

---

## 📦 Supported Versions & Loaders

| Minecraft | Mod Loaders | Rendering Backend |
| :---: | :---: | :--- |
| **26.3** | NeoForge, Fabric | Dynamic Vulkan-first / Automatic OpenGL fallback |
| **26.2** | NeoForge, Fabric | Dynamic Vulkan-first / Automatic OpenGL fallback |
| **26.1.2** | NeoForge, Fabric | Native OpenGL (Full Feature Parity) |
| **1.21.1** | NeoForge, Fabric | Native OpenGL (Full Feature Parity) |
| **1.20.1** | Forge, Fabric | Native OpenGL (Full Feature Parity) |

---

## 🛠️ For Mod Developers & Creators

- **GitHub Source, Showcase Pack & Unity / UE5 Editor Plugins:** [github.com/kltyton/LumenFX](https://github.com/kltyton/LumenFX)
- **Full Wiki, Keyframe Bridge & Java API Documentation:** [github.com/kltyton/LumenFX/wiki](https://github.com/kltyton/LumenFX/wiki)
- **Maven Repository (Sighs Maven):** `https://maven.sighs.cc/repository/maven-public/` (`com.kltyton.lumenfx:lumenfx-<loader>-<mc_version>:0.4.1`)

---

## 📜 Licensing

- **LumenFX Original Code & Offline Tools:** Licensed under the **MIT License** (see `LICENSE` and `NOTICE`).
- **Third-Party Engine Shader Components:** Retain their respective original licenses (see `NOTICE` and `tools/compiler/licenses/`).
- All previously bundled Photon / LDLib2 / KilaGraph / `expr` code and assets have been completely removed. LumenFX is an independent project with no affiliation with Photon, LDLib2, KilaGraph, Low-Drag-MC, or KilaBash.
