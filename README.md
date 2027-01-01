<p align="center">
  <img src="docs/showcase/lumenfx-icon-400.png" width="140" alt="LumenFX Logo" />
</p>

<h1 align="center">LumenFX</h1>

<p align="center">
  <strong>Client-side VFX and dynamic entity PBR library for Minecraft 1.20.1–26.3 — supporting Unity, Unreal Engine 4–5.9 Niagara and Cascade imports, Effekseer, dynamic lights, volumetric fog, custom GLSL shaders, and shader-ready entity PBR with cross-bone reflections.</strong>
</p>

<p align="center">
  <strong>English</strong> | <a href="README_zh.md">简体中文</a> | <a href="https://github.com/kltyton/LumenFX/releases/tag/v0.4.9">0.4.9 Changelog</a> | <a href="https://github.com/kltyton/LumenFX/wiki">Wiki</a> | <a href="examples/showcase-pack/README.md">Showcase Pack (27)</a> | <a href="examples/vanilla-entity-surfaces/README.md">Vanilla Entity Materials</a> | <a href="examples/riverlight-pack/README.md">Riverlight</a> | <a href="docs/wiki/AI-Agent-Skill.md">AI Skill</a>
</p>

**Development build** · [GPU simulation and API](docs/wiki/GPU-Runtime.md) · [Physics examples](examples/gpu-physics-pack/README.md) · [Lighting](examples/gpu-lighting-pack/README.md) · [External graph](tools/graph/README.md) · [Liquid and smoke](examples/gpu-medium-pack/README.md) · [Runtime fracture](examples/gpu-fragment-pack/README.md) · [Blender](tools/blender/README.md) · [glTF](tools/gltf/README.md)

---

## Overview

LumenFX is a client-side VFX and dynamic entity PBR rendering library for Minecraft. Its official companion rain and wet-surface mod is **[Luoyu (落雨)](https://github.com/kltyton/Luoyu)**.

- **License:** Original code, assets, and offline tools are [MIT-licensed](LICENSE); bundled Unreal shader compatibility code follows the Unreal Engine EULA (see [NOTICE](NOTICE) and [Licensing](docs/wiki/Licensing.md)).
- **One JAR per target.** Releases cover `1.20.1` (Forge / Fabric) and `1.21.1`, `26.1.2`, `26.2`, `26.3` (NeoForge / Fabric). Automatic selection on `26.2` and `26.3` prefers Vulkan when available, with OpenGL as a fallback. On `26.2` with Iris 1.11.x it selects OpenGL. Older versions use `LumenGpu` DirectGL.
- Fabric requires the matching Fabric API. Forge and NeoForge have no mandatory mod dependencies. Iris, Oculus, Sodium, GeckoLib 4/5, KBR, KBR-Lite, PAL, PALMore and AnimCue 0.1.2+ are optional. Dedicated servers keep client rendering unloaded.
- On Minecraft `26.1.2` and `26.2`, use Sodium `0.9.2` with Iris `1.11.4`. Sodium `0.9.4` can run on its own and rejects that Iris version. On `26.3`, pair Sodium `0.9.4` with Iris `1.12.1` or a compatible later release for Vulkan or OpenGL.

---

## Native PBR without a shader pack

Set **PBR** to **On** in vanilla or Sodium video settings and enable a resource pack with material maps. LumenFX shades existing materials using the game's base color, alpha, lighting and fog. Unmapped textures retain their original appearance. An active Iris or Oculus shader pack takes priority. Disabling the pack restores the native setting.

Highlights follow skylight and block light. Polished materials no longer show sunlit white patches at midnight or in a sealed, unlit room. Nearby torches can still produce highlights, and emissive maps remain visible.

Video settings change only `mode` in `config/lumenfx/native-pbr.json`. Use F3 + T to reload manual edits.

```json
{
  "mode": "AUTO",
  "entities": true,
  "blocks": true,
  "items": true
}
```

- The default `AUTO` requires at least one mod request. `ON` enables native shading directly. `OFF` overrides all requests. An invalid file disables the feature and stays intact.
- Use the three flags to select entity, block and item textures. Items using block textures follow `blocks`. Entity policy exclusions still apply.
- Place a matching `_n.png`, `_s.png` or both alongside the base texture, e.g. `textures/block/bricks_n.png`. The GPU evaluates tangent normals (RG), occlusion (B), smoothness, F0 or metal codes and emission. Metals approximate reflectance from the base color. Vertical animated block and item material strips use their first frame. Parallax and scene reflections are outside this stage.
- Client mods can call `com.kltyton.lumenfx.api.client.surface.NativePbr.request(owner, true)` and release the same owner with `false`. Requests are independent and idempotent per owner. Use a `ResourceLocation` on 1.x or an `Identifier` on 26.x. Use `requested()` for aggregate demand, `options()` for player settings and `active()` for the last frame's effective state.

## Entity Dynamic PBR & Client Extension APIs (`0.4.7`)

With **Iris (or Oculus on Forge `1.20.1`)** and an entity-material-capable shader pack (iterationRP, Photon Shaderpack, Complementary Reimagined, BSL), entities retain crisp `GL_NEAREST` pixels and source alpha while gaining per-fragment PBR shading:

- **23 Presets & 10 Material Zones:** Author per-region optics via `surface_zones` (skin, eyes, hair, cotton, nylon, sheer fabric, iridescent film, glossy patent leather, leather, brushed metal) and 23 base presets (`velvet`, `waxed_canvas`, `glazed_ceramic`, etc.). Configure roughness, specular, anisotropy, clear coat, `material.normal_filter` (`linear` / `nearest`), and `material.height_scale`, or import UE material parameters and Unreal Editor glTF bakes ([UE Baking Guide](docs/wiki/UE-Entity-Material-Baking.md) · [AI Authoring Reference](skills/lumenfx-vfx/references/entity-surfaces.md)).
- **Cross-Bone Connected Surfaces (`block_merge`) & Sockets:** Use `block_merge.surface_groups` and `textures.normal` / `textures.connected_normal` to share smooth normals across bones and UV seams without changing textures or bone animations. Surface droplets anchor to interpolated triangle UVs by default (`wetness.body_projected_water: false`), drip tips bind to `VfxBoneSocketRegistry` via `wetness.runoff_outlets`, and shader parallax skips water-height taps by default (`wetness.combined_parallax_height: false`).
- **Companion Mod & Extension Hooks:** For out-of-the-box rain, puddles, wet-entity droplets, window raindrops, and roof drips, install the companion mod **[Luoyu (落雨)](https://github.com/kltyton/Luoyu)**. Other mods can also plug in custom wetness, frost, or world surface layers through `EntitySurfaceOverlays`, `EntitySurfaceStateProvider`, and `WorldSurfaceOverlay`.
- **Default Policy:** Generates `config/lumenfx/entity-surfaces.json` defaulting to `DEFAULT` (authored profiles only; supports `ALL`, `SELECTED`, and `OFF`; reload with `F3+T`).
- **Four Optional Example Packs** (separate from runtime JARs):
  - **[Vanilla Entity Materials (`examples/vanilla-entity-surfaces`)](examples/vanilla-entity-surfaces/README.md):** Bundled + standalone ZIP with 29 profiles (159 entity IDs) and 6 normal/specular maps, preserving dry detail from active LabPBR packs.
  - **[Vanilla Block Surfaces (`examples/vanilla-block-surfaces`)](examples/vanilla-block-surfaces/README.md):** Per-version lightweight LabPBR fallback pack (`packageVanillaBlockMaterials`; put dedicated PBR packs above it).
  - **[Showcase Pack (`examples/showcase-pack`)](examples/showcase-pack/README.md):** 27 effects (8 `aether/*`, 4 `cinema/*`, and 15 starter/core/composite scenes).
  - **[Riverlight (`examples/riverlight-pack`)](examples/riverlight-pack/README.md):** Standalone MIT pack (`riverlight:celestial_tide`, `riverlight:ink_moon`) compositing 64-frame flipbooks baked from Kurie's MIT Niagara assets.

> Full schemas and Java APIs live in the **[Entity Dynamic PBR Guide](docs/wiki/Entity-Dynamic-PBR-Surface.md)**. Minecraft `26.3` supports **Iris `1.12+` on both Vulkan and OpenGL** ([Graphics Backends & Compatibility](docs/wiki/Graphics-Backends-and-Compatibility.md)).

![Four stages of copper golem oxidation](docs/showcase/entity-surfaces/copper-oxidation.png)

*Oxidized, weathered, exposed, and fresh copper golems. See **[Entity Surfaces Gallery](docs/showcase/entity-surfaces/README.md)** for additional captures and third-party showcase credits.*

---

## Visual Showcase (No Shader Pack Required)

All captures below run natively on LumenFX (Vulkan 1.4 / OpenGL, no shader pack). Captures `01`–`02` showcase MIT-licensed UE5.9 Niagara flipbooks (`FX_Star_01`, `FX_Mat_DissolveRing`, `FX_Aura_01`, `T_Star_01` by [Kurie](https://github.com/Kurie-vfx/UE5-VFX-MasterMaterial-Library)) composited in real time from [`examples/riverlight-pack/`](examples/riverlight-pack/README.md); captures `03`–`10` and all 27 open-source original scenes live in [`examples/showcase-pack/`](examples/showcase-pack/README.md).

<table>
<tr>
<td width="50%">
<img src="docs/showcase/01_ue5_celestial_tide.gif" alt="UE5 Niagara Celestial Tide" /><br/>
<strong>UE5.9 Niagara · Celestial Tide</strong><br/>
64-frame baked UE5 Niagara star tide &amp; twin tilted dissolve rings composited with real-time GLSL waves and sparkles (<code>riverlight:celestial_tide</code>).
</td>
<td width="50%">
<img src="docs/showcase/02_ue5_ink_moon.gif" alt="UE5 Niagara Ink Moon" /><br/>
<strong>UE5.9 Niagara · Ink Moon Vista</strong><br/>
Baked UE5 Niagara emerald mist drifting over procedural ink-wash mountain ridges and a golden crescent moon (<code>riverlight:ink_moon</code>).
</td>
</tr>
<tr>
<td width="50%">
<img src="docs/showcase/03_aether_ember_wings.gif" alt="Aether Ember Wings" /><br/>
<strong>Aether · Ember Wings</strong><br/>
Procedural HDR flame wings beating across layered flight feathers and glowing ember plumes (<code>aether/ember_wings</code>).
</td>
<td width="50%">
<img src="docs/showcase/04_cinema_polar_veil.gif" alt="Cinema Polar Veil" /><br/>
<strong>Cinema · Polar Veil Aurora</strong><br/>
Three independently drifting aurora curtains with shimmering vertical filaments and floating glints (<code>cinema/polar_veil</code>).
</td>
</tr>
<tr>
<td width="50%">
<img src="docs/showcase/05_cinema_tempest_gate.gif" alt="Cinema Tempest Gate" /><br/>
<strong>Cinema · Tempest Gate</strong><br/>
Crackling twin storm lightning arcs framed inside a pulsing ionized plasma halo (<code>cinema/tempest_gate</code>).
</td>
<td width="50%">
<img src="docs/showcase/06_supernova_black_hole.gif" alt="Black Hole" /><br/>
<strong>Black Hole &amp; Accretion Disk</strong><br/>
Event horizon, photon ring, tilted accretion disk shader, polar jets, and orbiting star dust.
</td>
</tr>
<tr>
<td width="50%">
<img src="docs/showcase/07_arcane_prism_ribbons.gif" alt="Arcane Mandala &amp; Ribbons" /><br/>
<strong>Arcane Mandala &amp; Tri-Color Ribbons</strong><br/>
Dual rotating seals weaving cyan, magenta, and gold helical ribbons.
</td>
<td width="50%">
<img src="docs/showcase/08_orbital_plasma_beam.gif" alt="Orbital Plasma Beam" /><br/>
<strong>Orbital Plasma Beam &amp; Shockwave</strong><br/>
HDR plasma pillar, rising charge rings, ground shockwave, deferred scorch decal, fog, and sparks.
</td>
</tr>
<tr>
<td width="50%">
<img src="docs/showcase/09_frost_nova_shatter.gif" alt="3D Frost Crystal Nova" /><br/>
<strong>3D Frost Crystal Nova</strong><br/>
Faceted 3D ice crystal spires, snowflake seal, and cryogenic volumetric fog.
</td>
<td width="50%">
<img src="docs/showcase/10_celestial_sakura_sanctuary.gif" alt="Moonlit Sakura and Fireflies" /><br/>
<strong>Moonlit Sakura &amp; Fireflies</strong><br/>
Noise-driven cherry petals, HDR warm fireflies, localized lighting, and moonlit mist.
</td>
</tr>
</table>

---

## Core Capabilities

- **Multi-Engine Runtime:** One `VfxEffects` API for LumenFX JSON, pure-Java Effekseer (`.efkefc` / `.efk`), `.fx` NBT archives, Unity ParticleSystem exports, and UE5 Niagara (CPU VectorVM, GPU SPIR-V compute, `.uasset`, SimCache).
- **[Unreal asset import](docs/wiki/Niagara-and-Unity-Workflow.md)** reads versioned UE4–5.9 Niagara and Cascade packages with tagged properties. Map external materials and meshes explicitly. Use the original assets with the offline compiler for Niagara VM execution and renderers that need script bindings, such as lights.
- **Renderers & Post-FX:** Sprites, Ribbons (including melee `setBladeSegment`), Beams, 3D Meshes, Nanite cluster LOD, 3D Gaussian Splatting, RVT, Groom hair, Volumetric Fog, Deferred Decals, Dynamic Point/Spot Lights, Depth Soft Particles, Fullscreen Post-Processing (`PostProcessEffectComponent`), Perlin Camera Shakes (`CameraShakeSourceEffectComponent`), Material Slot Overlays (`MaterialSlotOverlays`), custom GLSL shaders, per-instance overrides, 3D OpenAL Spatial Audio, and built-in HDR Bloom.
- **GPU Niagara & Iris Integration:** Zero-readback GPU Niagara rendering & distance sorting, post-translucent-entity depth and refraction capture, dynamic Iris `colortexN`, `AFTER_DOF` deferred compositing, and linear HDR handoff.
- **Performance & Interop:** Lock-free multi-threaded simulation, snapshot extraction, startup pipeline prewarm & Iris shader-analysis caching, particle budgets & distance LOD, block-change-invalidated collision caches, GPU memory pooling, 6-DOF bone sockets (`VfxBoneSocketRegistry`), offscreen UI preview (`VfxViewportRenderer`), moving reference frames, and `/tick` clock support.

---

### Niagara startup prewarm

A pack can list priority resources in `assets/<namespace>/lumenfx/prewarm.json` or `lumenfx/prewarm/*.json`. The arrays `effects`, `materials`, `decal_depth` and `decals` control selection within the prewarm budget. If an effect uses custom collision channels, specify the same rules used at spawn.

```json
{
  "effects": ["water/splash"],
  "collision_queries": [
    {"effects": ["water/splash"], "channels": {"15": "TERRAIN", "20": "TERRAIN_WATER"}}
  ]
}
```

These numbers are examples. A profile applies only during the dry run to effects in the declaring namespace. `TERRAIN` uses collider shapes, or outlines for complex traces. `VISUAL` uses visual shapes. Append `_WATER` to include water. Other channels retain the default resolver. A failed batch is retried one effect at a time within the remaining budget. Inspect `selected`, `failed` and `pending` in the `niagara_exec` log.

---

## Supported Versions & Loaders (`0.4.9`)

| Minecraft | Loader | Maven Artifact ID | Java | Graphics Backend |
| :---: | :---: | :--- | :---: | :--- |
| `26.3` | NeoForge | `lumenfx-neoforge-26.3` | 25 | Vulkan-first / OpenGL fallback |
| `26.3` | Fabric | `lumenfx-fabric-26.3` | 25 | Vulkan-first / OpenGL fallback |
| `26.2` | NeoForge | `lumenfx-neoforge-26.2` | 25 | Vulkan preferred, OpenGL with Iris 1.11.x |
| `26.2` | Fabric | `lumenfx-fabric-26.2` | 25 | Vulkan preferred, OpenGL with Iris 1.11.x |
| `26.1.2` | NeoForge | `lumenfx-neoforge-26.1.2` | 25 | `LumenGpu` DirectGL |
| `26.1.2` | Fabric | `lumenfx-fabric-26.1.2` | 25 | `LumenGpu` DirectGL |
| `1.21.1` | NeoForge | `lumenfx-neoforge-1.21.1` | 21 | `LumenGpu` DirectGL |
| `1.21.1` | Fabric | `lumenfx-fabric-1.21.1` | 21 | `LumenGpu` DirectGL |
| `1.20.1` | Forge | `lumenfx-forge-1.20.1` | 17 | `LumenGpu` DirectGL |
| `1.20.1` | Fabric | `lumenfx-fabric-1.20.1` | 17 | `LumenGpu` DirectGL |

Iris 1.11.x on 26.2 uses OpenGL when LumenFX selects the backend automatically. Explicit backend choices are preserved. On 26.3, Iris 1.12 supports both Vulkan and OpenGL.

---

## Materials and optional integrations in the 0.5.0 development build

- For Unity, check the [Shader Graph node and port inventory](tools/unity/ShaderGraphCoverage.md), then follow the [export guide](tools/unity/ShaderGraph.md) for subgraphs, texture inputs and interpolators. [Custom Function](tools/unity/CustomFunctions.md) compilation runs on the authoring machine.
- Start a native [material graph](tools/graph/README.md) from the [pearl example](tools/graph/examples/pearl.lfxgraph). JSON and Java remain independent entry points.
- See the [optional integration guide in Chinese](docs/development/gpu-runtime-upgrade/interop.md) for model sockets, moving structures, replay clocks and per-mod switches.

## Developer Quick Start

### Maven Dependency (Sighs Maven)

```groovy
repositories {
    maven {
        name = 'Sighs Maven'
        url = uri('https://maven.sighs.cc/repository/maven-public/')
    }
}

dependencies {
    implementation 'com.kltyton.lumenfx:lumenfx-neoforge-26.2:0.4.9'
}
```

### Spawn Effects in Java

```java
EffectHandle effect = VfxEffects.spawn(
        clientLevel,
        Identifier.parse("lumenfx_showcase:bonus/supernova_black_hole"),
        position,
        seed
);

effect.moveTo(nextPosition);
// Optional: setPose(pos, quat, scale), setColor(r, g, b, a), setBeamEnd(target), setBladeSegment(base, tip)

if (!effect.isAlive()) {
    // Finished naturally or invalidated by reload / dimension change
}

effect.close(); // Stops new emission and lets live particles finish
```

Effect ID `my_mod:magic/trail` resolves to `assets/my_mod/lumenfx/effects/magic/trail.json`.

---

## Repository Structure

```text
LumenFX/
├── common/                         # Shared VFX core, entity PBR, render pipelines & native math/audio
├── targets/                        # 10 loader/version targets (1.20.1–26.3 × Forge/NeoForge/Fabric)
├── examples/
│   ├── showcase-pack/              # 27 particle showcase effects (never bundled in JARs)
│   ├── riverlight-pack/            # Standalone MIT Riverlight pack
│   ├── vanilla-entity-surfaces/    # Vanilla entity materials pack (29 profiles / 159 IDs / 6 maps)
│   └── vanilla-block-surfaces/     # Per-version fallback LabPBR block pack guide
├── skills/lumenfx-vfx/             # AI Agent Skill (VFX JSON / GLSL / Entity PBR authoring & validator)
├── tools/
│   ├── unity/                      # Unity UPM Exporter plugin
│   ├── unreal/                     # UE5 Exporter plugin (LumenFxExporter.uplugin)
│   ├── compiler/                   # Offline UE5 Niagara / DXIL CLI compiler (.NET 10)
│   └── shaders/                    # SPIR-V / compute baking manifests
├── docs/
│   ├── wiki/                       # Bilingual GitHub Wiki mirror
│   └── showcase/                   # Logo, effect previews and entity material gallery
├── LICENSE                         # MIT License
└── NOTICE                          # Third-party license & removal notice
```

---

## Docs & Offline Authoring Tools

- [0.4.9 Release Notes](https://github.com/kltyton/LumenFX/releases/tag/v0.4.9) · [0.4.8.2 Release Notes](https://github.com/kltyton/LumenFX/releases/tag/v0.4.8.2) · [0.4.8.1 Release Notes](https://github.com/kltyton/LumenFX/releases/tag/v0.4.8.1) · [0.4.7 Release Notes](https://github.com/kltyton/LumenFX/releases/tag/v0.4.7)
- [Showcase Pack](examples/showcase-pack/README.md) · [Riverlight Pack](examples/riverlight-pack/README.md) · [Vanilla Entity Materials](examples/vanilla-entity-surfaces/README.md) · [Vanilla Block Surfaces](examples/vanilla-block-surfaces/README.md)
- [AI Agent Skill (`lumenfx-vfx`)](docs/wiki/AI-Agent-Skill.md)
- Wiki: [Home](docs/wiki/Home.md) · [Getting Started](docs/wiki/Getting-Started.md) · [Entity Dynamic PBR](docs/wiki/Entity-Dynamic-PBR-Surface.md) · [UE Baking](docs/wiki/UE-Entity-Material-Baking.md) · [Effect JSON / GLSL](docs/wiki/Effect-Format-Reference.md) · [Niagara / Unity / Effekseer / `.fx`](docs/wiki/Niagara-and-Unity-Workflow.md) · [GeckoLib / KBR Keyframes](docs/wiki/GeckoLib-and-KBR-Keyframes.md) · [Graphics Backends](docs/wiki/Graphics-Backends-and-Compatibility.md) · [Licensing](docs/wiki/Licensing.md)
- Offline tools (never bundled in JARs): [ParticleCue Studio](https://github.com/kltyton/ParticleCue-Studio) · [Unity UPM Plugin](tools/unity/README.md) · [UE5 Exporter](tools/unreal/LumenFxExporter/README.md) · [Niagara CLI Compiler](tools/compiler/README.md)

---

## Building from Source

```powershell
# Default target (neoforge-26.2)
.\gradlew.bat --no-daemon --console=plain build

# Specific target (e.g. fabric-26.2, neoforge-1.21.1, forge-1.20.1)
cd targets\fabric-26.2
.\gradlew.bat --no-daemon --console=plain build
```

---

## Project History, Apology & Independence Statement

LumenFX originally began as a fork of **[Photon](https://github.com/Low-Drag-MC/Photon)** (by KilaBash / Low-Drag-MC), and earlier versions directly modified, referenced, and redistributed parts of Photon's source code and assets. During that early stage, we made serious mistakes regarding open-source compliance and respect for upstream authorship, which we publicly acknowledge and take full responsibility for:

1. **Forking and modifying without prior communication or consent:** Earlier versions forked Photon's codebase and built derivative modifications without reaching out to or obtaining permission from the Photon author.
2. **Missing repository fork attribution:** The repository was created without GitHub's fork linkage or clear upstream attribution.
3. **Improper package relocation:** Modified classes originating from Photon were placed directly under LumenFX's own package namespace (`com.kltyton.lumenfx`).
4. **Conflicting license change:** The entire repository was relicensed to MIT while Photon-derived code was still present, conflicting with Photon's original license terms.

Following the Photon author's warning and reminder, we immediately confronted these issues and carried out a complete separation: every Photon, LDLib2, and KilaGraph source file, shader, test, and showcase asset was removed from the codebase and release artifacts, and all affected subsystems (world block caching, particle contacts, spawn scheduling, frame pipelines, GPU texture pooling, and `.fx` NBT archive parsing) were replaced with independent LumenFX implementations.

**We deliberately preserve the full Git commit history without squashing or erasing it.** Leaving that record publicly visible serves both as an honest acknowledgement and warning to future developers to respect open-source licenses and original authors, and as a permanent reminder to ourselves never to repeat these mistakes. We sincerely apologize to the Photon author and community, and thank the author for holding us accountable.

**Current Release Status:** From the current standalone release onward, **LumenFX is published as a completely independent mod with no code, shader, asset, or affiliation relationship with the Photon mod** (support for loading `.fx` NBT archive files is implemented solely through LumenFX's own standalone archive reader and effect mapper).
