<!-- ====================================================================== -->
<!-- ONE-SENTENCE ABOUT / SUMMARY (Paste into CurseForge Summary, <= 256)   -->
<!-- ====================================================================== -->
<!--
Cross-engine VFX and entity PBR library for Minecraft 1.20.1–26.3. Runs Unity, UE5 Niagara, Effekseer, dynamic lights, volumetric fog, custom GLSL, and shader-ready entity PBR with WorldSurfaceOverlay hooks.
-->

# LumenFX

A client-side VFX and dynamic entity PBR library for Minecraft `1.20.1`–`26.3`. Plays Unity ParticleSystem, Unreal Engine Niagara (including `.uasset`), Effekseer (`.efkefc` / `.efk`), `.fx` NBT archives, and native JSON effects, with dynamic lights, volumetric fog, post-processing, camera shakes, custom GLSL shaders, and shader-ready entity PBR.

Covers **1.20.1 (Forge / Fabric)** and **1.21.1, 26.1.2, 26.2, 26.3 (NeoForge / Fabric)** with one unified JAR per target. `26.2` / `26.3` default to Vulkan when available (including Iris `1.12+` on `26.3`) and fall back to OpenGL automatically. Original code and offline tools are **MIT-licensed**; bundled Unreal shader compatibility components remain under the terms in [NOTICE](https://github.com/kltyton/LumenFX/blob/main/NOTICE).

---

## Entity Dynamic PBR & Companion Mod

For out-of-the-box rainfall, puddles, wet-entity droplets, window raindrops, and roof drips, install the companion mod **[Luoyu (落雨)](https://github.com/kltyton/Luoyu)**. Mod developers can also hook into `EntitySurfaceOverlays`, `EntitySurfaceStateProvider`, and `WorldSurfaceOverlay` to drive custom surface states or world overlays.

With **Iris (or Oculus on Forge `1.20.1`)** and an entity-material-capable shader pack (iterationRP, Photon Shaderpack, Complementary Reimagined, BSL), entities keep crisp `GL_NEAREST` pixels and original alpha while gaining per-fragment PBR shading:

- **23 Presets & 10 Material Zones:** Use `surface_zones` for skin, eyes, hair, cotton, satin/nylon, sheer fabric, iridescent film, glossy patent leather, leather, and brushed metal, plus 23 base presets (`velvet`, `waxed_canvas`, `glazed_ceramic`, etc.). Configure roughness, specular, anisotropy, clear coat, and `material.normal_filter` (`linear` / `nearest`), or import UE material parameters and Unreal Editor glTF bakes ([UE Baking Guide](https://github.com/kltyton/LumenFX/blob/main/docs/wiki/UE-Entity-Material-Baking.md)).
  - Shader settings: select `labPBR` in Complementary Reimagined, enable `Normal Mapping` & `Specular Mapping` in Photon Shaderpack, or enable `Advanced Materials -> labPBR 1.3` in BSL.
- **Cross-Bone Connected Normals (`block_merge`) & Sockets:** Group adjacent parts via `block_merge.surface_groups` and `textures.normal` / `textures.connected_normal` so sleeves, boots, and armor share smooth reflection normals without changing textures or bone animation. Surface droplets anchor to interpolated UVs by default, and drip tips bind to live `VfxBoneSocketRegistry` sockets via `wetness.runoff_outlets`.
- **Default Policy & Optional Example Packs:**
  - Generates `config/lumenfx/entity-surfaces.json` defaulting to `DEFAULT` (authored profiles only; supports `ALL`, `SELECTED`, and hard client `OFF`; reload with `F3+T`).
  - **Vanilla Entity Materials** (bundled + standalone ZIP): 29 profiles covering 159 entity IDs + 6 normal/specular maps, preserving dry detail from active external LabPBR packs.
  - **Vanilla Block Surfaces:** Optional lightweight LabPBR fallback pack (place dedicated PBR packs above it).
  - **Showcase Pack (27 Effects) & Riverlight:** 8 `aether/*` and 4 `cinema/*` effects plus 15 core/composite scenes; **Riverlight** composites two night-sky effects baked from [Kurie's MIT Niagara library](https://github.com/Kurie-vfx/UE5-VFX-MasterMaterial-Library/tree/d314fa143760d737541b8bbb30b43024a1d73ad9).

### Copper Golem Oxidation Stages
The optional Vanilla Entity Materials pack assigns distinct roughness and metal reflections from oxidized copper to fresh copper.

![Four stages of copper golem oxidation](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/entity-surfaces/copper-oxidation.png)

### Cross-Bone Patent Sleeve Reflections
Sleeve panels share smooth reflection normals across bones while keeping original pixel edges intact.

![Patent sleeve continuous reflection](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/entity-surfaces/miku-patent-rain.png)

> *YSM models shown are by [快乐的小盛子](https://space.bilibili.com/10544873?spm_id_from=333.788.upinfo.detail.click) (Miku 1.1 & Anby 1.1 modeling: `Tu_tou`; Miku technical support: `sheng_zi`).*

### Wet vs. Dry Iron Golems with External LabPBR
Wet on the left, dry on the right — keeping iron plates, normals, and vines from the active external LabPBR pack.

![Wet and dry iron golems with LabPBR](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/entity-surfaces/iron-golem-labpbr.png)

> *External LabPBR pack shown: [零雾构想](https://space.bilibili.com/350715147?spm_id_from=333.788.upinfo.detail.click) (showcase only, not bundled).*

---

## Particle VFX Captures (No Shaders Required)

All captures below run natively on LumenFX (Vulkan 1.4 / OpenGL, no shader pack). Captures `01`–`02` feature MIT-licensed UE5.9 Niagara 64-frame flipbooks by [Kurie](https://github.com/Kurie-vfx/UE5-VFX-MasterMaterial-Library) from [`examples/riverlight-pack`](https://github.com/kltyton/LumenFX/tree/main/examples/riverlight-pack); captures `03`–`10` and all 27 open-source showcase effects live in [`examples/showcase-pack`](https://github.com/kltyton/LumenFX/tree/main/examples/showcase-pack).

### UE5.9 Niagara · Celestial Tide
![UE5.9 Niagara Celestial Tide](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/01_ue5_celestial_tide.gif)

### UE5.9 Niagara · Ink Moon Vista
![UE5.9 Niagara Ink Moon Vista](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/02_ue5_ink_moon.gif)

### Aether · Ember Wings
![Aether Ember Wings](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/03_aether_ember_wings.gif)

### Cinema · Polar Veil Aurora
![Cinema Polar Veil Aurora](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/04_cinema_polar_veil.gif)

### Cinema · Tempest Gate
![Cinema Tempest Gate](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/05_cinema_tempest_gate.gif)

### Black Hole & Accretion Disk
![Black Hole & Accretion Disk](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/06_supernova_black_hole.gif)

### Arcane Mandala & Tri-Color Ribbons
![Arcane Mandala & Tri-Color Ribbons](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/07_arcane_prism_ribbons.gif)

### Orbital Plasma Beam & Shockwave
![Orbital Plasma Beam & Shockwave](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/08_orbital_plasma_beam.gif)

### 3D Frost Crystal Nova
![3D Frost Crystal Nova](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/09_frost_nova_shatter.gif)

### Moonlit Sakura & Fireflies
![Moonlit Sakura & Fireflies](https://raw.githubusercontent.com/kltyton/LumenFX/main/docs/publishing/screenshots/10_celestial_sakura_sanctuary.gif)

---

## Core Capabilities

- **Cross-Engine Assets:** Single `VfxEffects` API for LumenFX JSON, pure-Java Effekseer (`.efkefc` / `.efk`), standalone `.fx` NBT archives, Unity ParticleSystem exports, and UE5 Niagara (CPU VectorVM, GPU SPIR-V compute, SimCache, direct `.uasset`).
- **Renderers & Effects:** Sprites, Ribbons (including melee `setBladeSegment`), Beams, 3D Meshes, Nanite cluster LOD, 3D Gaussian Splatting, RVT, Groom hair, Volumetric Fog, Deferred Decals, Dynamic Point/Spot Lights, Depth Soft Particles, Fullscreen Post-Processing, Camera Shakes, Material Slot Overlays, 3D OpenAL Spatial Audio, and built-in HDR Bloom.
- **Performance & Compatibility:** Multi-threaded simulation, startup pipeline prewarm, Iris shader-analysis caching, GPU memory pooling, `/tick` time-dilation support. Fabric needs matching Fabric API; Forge / NeoForge have no hard dependencies. Iris, Sodium, GeckoLib (4/5), KBR / KBR-Lite, PAL / PALMore, and AnimCue (0.1.2+) are optional; client rendering stays isolated from dedicated servers.
- **Offline Creator Tools:** [ParticleCue Studio](https://github.com/kltyton/ParticleCue-Studio) (Blockbench plugin), Unity UPM Exporter, UE5 Exporter plugin, and `.NET 10` Niagara CLI compiler (none bundled in runtime JARs).

---

## Supported Versions (`0.4.8.1`)

| Minecraft | Loaders | Rendering Backend | Entity PBR Shader Note |
| :---: | :---: | :--- | :--- |
| `26.3` | NeoForge, Fabric | Vulkan-first / OpenGL fallback | Iris `1.12+` (Vulkan & OpenGL) + compatible shader pack |
| `26.2` | NeoForge, Fabric | Vulkan-first / OpenGL fallback | Iris + compatible shader pack |
| `26.1.2` | NeoForge, Fabric | `LumenGpu` DirectGL | Iris + compatible shader pack |
| `1.21.1` | NeoForge, Fabric | `LumenGpu` DirectGL | Iris + compatible shader pack |
| `1.20.1` | Forge, Fabric | `LumenGpu` DirectGL | Iris (Fabric) / Oculus (Forge) + compatible shader pack |

---

## Links & Licensing

- GitHub: [github.com/kltyton/LumenFX](https://github.com/kltyton/LumenFX)
- Wiki: [github.com/kltyton/LumenFX/wiki](https://github.com/kltyton/LumenFX/wiki)
- Maven: `https://maven.sighs.cc/repository/maven-public/` (`com.kltyton.lumenfx:lumenfx-<loader>-<mc_version>:0.4.8.1`)
- License: Original code & offline tools under **MIT**; bundled Unreal shader compatibility code under Unreal Engine EULA (see `NOTICE`).
- Showcase credits: YSM models by [快乐的小盛子](https://space.bilibili.com/10544873?spm_id_from=333.788.upinfo.detail.click) (`Tu_tou` / `sheng_zi`); external LabPBR pack by [零雾构想](https://space.bilibili.com/350715147?spm_id_from=333.788.upinfo.detail.click); Riverlight source Niagara assets by [Kurie](https://github.com/Kurie-vfx/UE5-VFX-MasterMaterial-Library/tree/d314fa143760d737541b8bbb30b43024a1d73ad9) (MIT). None of these third-party models or external shader/block packs are included in LumenFX downloads.

---

## Project History, Apology & Independence Statement

LumenFX originally began as a fork of **[Photon](https://github.com/Low-Drag-MC/Photon)** (by KilaBash / Low-Drag-MC), and earlier versions directly modified, referenced, and redistributed parts of Photon's source code and assets. We publicly acknowledge and take full responsibility for our earlier open-source compliance mistakes:

1. Forking and modifying Photon's codebase without prior communication with or consent from the Photon author;
2. Creating the repository without a GitHub fork badge or clear upstream attribution;
3. Moving modified classes derived from Photon into LumenFX's own package namespace (`com.kltyton.lumenfx`);
4. Relicensing the entire repository to MIT while Photon-derived code was still present, conflicting with Photon's original license.

Following the Photon author's warning and reminder, we removed all Photon, LDLib2, and KilaGraph code, shaders, tests, and showcase assets and replaced every affected subsystem with independent LumenFX implementations. **We intentionally keep the full Git commit history intact** as an honest public record, a warning for future developers, and a lasting reminder to ourselves never to repeat these mistakes. We sincerely apologize to the Photon author and community. From the current standalone release onward, **LumenFX is published as a completely independent mod with no code, asset, or affiliation relationship with the Photon mod.**
