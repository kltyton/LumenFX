---
name: lumenfx-vfx
description: >-
  Create, edit, validate and optimize LumenFX particle VFX and entity materials for Minecraft 1.20.1–26.3.
  Covers JSON v1/v2, GPU physics, external graphs and compute kernels, Blender geometry bakes, glTF skinning,
  GLSL 330, Effekseer .efkefc/.efk, .fx NBT, Unity Shuriken UPM, Shader Graph and custom HLSL, UE5 Niagara compilations and .uasset,
  Blockbench ParticleCue Studio, Java VfxEffects, EffekseerEffects, EffectHandle and LumenFxKeyframeBridge.
  Use for flat portals, camera-facing rings, world and socket orientation, jittery attachments, animation
  keyframes, beam endpoints, impact placement, schema and shader reload failures, additive whiteout,
  timing, budgets and multi-instance performance. Includes entity PBR profiles, UE material bakes,
  continuous garment normals, weather wetness and animated runoff outlets.
---

# LumenFX VFX Skill

Dedicated authoring, validation, and optimization workflow for **LumenFX** across all 10 supported targets (**Minecraft 1.20.1, 1.21.1, 26.1.2, 26.2, and 26.3** on Forge, NeoForge, and Fabric).

> **Core Doctrine**: Great LumenFX effects combine **100% strict cross-version schema compliance** (zero reload crashes on 26.2/26.3 Vulkan/OpenGL and 1.20.1–26.1.2 OpenGL), **commercial VFX contrast & timing** (dark Alpha-Blend backing + small incandescent core + non-linear burst-and-drag), and **multi-instance batching discipline** (bounded particle counts, shared materials, and deterministic pre-flight validation).

---

For glass, folding props or rain on a moving surface, use [Contact, shade and animation](references/entity-surfaces.md#contact-shade-and-animation). For Niagara material sequences, follow [Baked sequences and runtime emitters](references/java-api-and-authoring-pipelines.md#baked-sequences-and-runtime-emitters).

## External creation and analysis

For a material, read [Graph inputs and offline checks](references/external-creation.md#graph-inputs-and-offline-checks). For animated parts, moving structures or export clocks, consult [optional integrations](../../docs/development/gpu-runtime-upgrade/interop.md) before binding. Distinguish an existing host pose from an inferred one.

For new work, read [GPU authoring and offline checks](references/external-creation.md) and the [machine-readable physics fields](references/gpu-physics.schema.json). Keep source projects and editor state outside resource packs. Check execution support separately from schema validity. Never start a Minecraft screenshot/evaluation/regeneration loop or upload local assets to a model service.

For a liquid surface, two phases, smoke volume, animated collider, or fracture, start with [Local media and host ownership](references/external-creation.md#local-media-and-host-ownership). Budget indirect geometry separately from live particles. Verify the loaded JAR, physical device, renderer, and active solver before drawing performance conclusions.

## 0. Pre-Flight Decisions (Lock Before Writing Any File)

For an entity skin, material, or garment, start with [Entity surface authoring](references/entity-surfaces.md) and the [texture-targeted profile](examples/entity_surface.json). These use the entity profile loader and its own JSON format. Dynamic environmental surface states or custom world overlays are supplied via `EntitySurfaceStateProvider` or `WorldSurfaceOverlay`. Use the particle workflow below for emitted effects.

1. **Choose the Authoring Route**:
   - **Hand-authored / AI-authored Native JSON + Custom GLSL**: Fast, lightweight, version-control friendly. Put JSON at `assets/<ns>/lumenfx/effects/<path>.json` and custom shaders at `assets/<ns>/shaders/vfx/<name>.fsh`.
   - **Blockbench Visual Authoring (`ParticleCue Studio`)**: Interactive curves/gradients, procedural GLSL material composer, node shader editor, and animation `Locator` preview.
   - **Effekseer `.efkefc` / `.efk`**: Pure-Java runtime loading from `assets/<ns>/effeks/<path>.efkefc` or `assets/<ns>/lumenfx/effects/<path>.efkefc` (plus standalone `EffekseerConverterCli`).
   - **Unity Shuriken (`tools/unity/`) / UE5 Niagara (`tools/unreal/` + `tools/compiler/` + `.uasset` CLI)**: For complex simulations, GPU compute, SimCaches (`.lfsc`), or 3D vector fields (`.lfvf`).
2. **Lock the Target Compatibility Profile**:
   - Use `--target all` for shared JSON and portable file shaders. Both graphics families use `EffectJson`, `VfxSchemaVersion` and `EffectEmitterJson`.
   - `--target 26.2` and `--target opengl_direct` select historical shader validation profiles. Check generated material wrappers on actual targets separately.
3. **Lock the Concurrency Budget Tier**:
   - `ambient` (mounts, mob trails, 50–150+ concurrent instances): `<= 4` emitters, `<= 120` total `max_particles`, `0` dynamic lights, low overdraw.
   - `combat` (skills, hits, 10–20 concurrent instances): `<= 8` emitters, `<= 600` total `max_particles`, `<= 1` light.
   - `boss` (ultimates, 1–3 concurrent instances): `<= 16` emitters, `<= 1200` total `max_particles`, `<= 3` lights.
   - `showcase` (cinematic/gallery single instance): `<= 32` emitters, `<= 4000` total `max_particles`.
4. **Plan Visual Layers Before Emitters**: Split the effect into single-purpose layers from the 6-layer stack (L1 Incandescent Core, L2 Hero Shape, L3 Directional Sparks, L4 Dark Alpha-Blend Contrast Backing, L5 Ambient Embers, L6 Ground Anchoring) with a distinct silhouette and lifetime for each layer.
5. **Choose facing separately from simulation space**. For every large ring, portal, trail or beam, read [Facing, attachment and depth](references/spatial-authoring.md). Use camera-facing sprites for small glints and diffuse accents. Give gates a placement frame, tilted crowns a socket frame and floor marks a contact normal. Build thickness where an edge must stay visible. A `Vertical` billboard still turns in yaw. `local_space` alone cannot lock a normal.

---

## 1. Ten Non-Negotiable LumenFX Engineering Red Lines

| ID | Rule | Failure Mode If Violated | Reference |
| --- | --- | --- | --- |
| **L01** | Author RGBA channels, a components object or a stops array inside the color object. | Each gradient stop requires a numeric RGB or RGBA array. A bare channel array still requires four channels. | [Schema](references/effect-json-schema.md) |
| **L02** | **Use only valid `MaterialDefinition.Blend` values**: `alpha`, `additive`, `add`, `soft_additive`, `premultiplied`, `opaque`, `holdout`, `modulate`, `colored_transmittance`. **NEVER write `"multiply"`** (use `"modulate"`). | `IllegalArgumentException: No enum constant Blend.MULTIPLY` on 26.2/26.3 reload. | [effect-json-schema.md](references/effect-json-schema.md) |
| **L03** | **For native authored assets include `"format_version": 2`, `"materials": {...}`, and `"emitters": [...]`** at JSON root; every emitter needs `"name"`, `"renderer"`, and a `"material"` key present in `"materials"` (except `light`/`component`/`simulation`/`splat`). | `NullPointerException` / missing material binding during `EffectJson.read`. | [effect-json-schema.md](references/effect-json-schema.md) |
| **L04** | **Custom `.fsh` shaders MUST be full `#version 330` shaders** using `effectUV`, `effectColor`, `effectParticle`, `effectCustom`, `EffectFrame` UBO (`EffectClock`, `MaterialParameters`), `Sampler0`, and `out vec4 fragColor`. Do NOT write headerless `vUv`/`uTime` snippets for 26.2/26.3. | Shader compilation failure on 26.2/26.3 Vulkan & OpenGL (works automatically on 1.20.1–26.1.2 too because `DirectGlCustomMaterialCompiler` emits all `effect*` varyings and binds `EffectFrame`). | [custom-glsl-shaders.md](references/custom-glsl-shaders.md) |
| **L05** | **Enable HDR via `"render": { "hdr": true }`** (root or per-material) for 26.2/26.3; optional `emissive_scale`/`bloom_intensity` only affect 1.20.1–26.1.2 `opengl_direct`. | HDR bloom never activates on 26.2/26.3 if only `emissive_scale` is set. | [effect-json-schema.md](references/effect-json-schema.md) |
| **L06** | **Respect strict parser invariants**: `bursts` cannot mix `count` with `min`/`max` (and `cycles == 0 && interval == 0` throws); `noise.mode == "vector_field"` requires `noise.field` while `"displacement"` forbids it; `shape.type == "donut"/"mesh"` requires `shape.unity`. | Hard reload exception in `EffectEmitterJson`. | [effect-json-schema.md](references/effect-json-schema.md) |
| **L07** | **Prevent All-Additive Whiteout**: Multi-emitter combat bursts (`>= 3` emitters) must include at least one dark `alpha` / `premultiplied` / `modulate` backing layer (L4), keeping the pure-white L1 core to 3%–8% of screen area. | Overexposed flat white blob with zero silhouette depth. | [aesthetics-timing-and-performance.md](references/aesthetics-timing-and-performance.md) |
| **L08** | **Ban Lifeless Linear Drift**: Use non-linear 3-phase timing — slow anticipation → 2–6 frame high-speed burst braked by `drag` (`2.0–3.5`) or cubic ease-out `size_over_life` → bright core dies first (`0.15–0.3s`), dark smoke & embers linger. | Floaty, weightless particles that obscure combat readability. | [aesthetics-timing-and-performance.md](references/aesthetics-timing-and-performance.md) |
| **L09** | **Batch & Budget for Multi-Instance Stress**: Share materials across emitters when possible, cap `max_particles` tightly (never leave default `4096`), keep ribbon `subdivisions <= 6`, and use `local_space: false` + `distance_spacing`/`rate_over_distance` for movement trails. | Severe vertex upload & draw-call stalls when 50–150+ entities spawn the effect simultaneously. | [aesthetics-timing-and-performance.md](references/aesthetics-timing-and-performance.md) |
| **L10** | **Never Destroy Compiled Engine Payloads**: When tuning Unity/UE5-exported LumenFX JSONs, patch non-destructively (preserving `niagara`, `spawn_program`, `update_program`, `gpu_program`, `sim_cache`, `.lfvf`, `.lfmesh`, and full `MeshRendererJson` fields). | Silently breaks compiled VectorVM/SPIR-V/SimCache behavior or crashes `MeshRendererJson`. | [java-api-and-authoring-pipelines.md](references/java-api-and-authoring-pipelines.md) |

---

## 2. Six-Stage LumenFX Production Workflow

1. **Stage 1 · Scope & Layer Blueprint**: Lock target version (`all` vs `26.2`), concurrency tier (`ambient` / `combat` / `boss`), and list L1–L6 emitters with blend modes and `max_particles`.
2. **Stage 2 · Silhouette & Motion Pass**: Author emitter shapes, initial speed/direction, `drag`, `force_over_life`, `size_over_life`, and `local_space`. Record each layer's centre, facing axis and owner. Inventory the file with `python scripts/review_lumenfx_orientation.py <effect.json>`. For a targeted review add `--emitter <name> --role portal`. This is advisory and does not modify exports.
3. **Stage 3 · Value Contrast & Color Curves**: Build 4-channel `[R, G, B, A]` curves implementing the blackbody value ladder (95–100% white core → 75–92% highlight → 40–70% midtone → 5–25% dark alpha backing) with bright-first / dark-slow alpha fade.
4. **Stage 4 · Materials & Custom GLSL**: Prefer built-in `lumenfx:core/effect` / `lumenfx:core/color` when textures suffice; write `#version 330` `.fsh` shaders under `assets/<ns>/shaders/vfx/` for procedural rings, Fresnel shields, scanlines, or domain-warped flames.
5. **Stage 5 · Mandatory Deterministic Validation (Zero Errors)**: Run the bundled validator before touching Minecraft:
   ```powershell
   python scripts/validate_lumenfx_effect.py <path-to-effect.json-or-dir> --target all --tier combat --assets-root <path-to-assets-dir> --strict
   ```
6. **Stage 6 · Runtime Hookup & Multi-Instance Check**: Wire via `VfxEffects.spawn(...)` + `EffectHandle` (`moveTo`/`setPose`/`trackRenderSamples`/`close`) or `LumenFxKeyframeBridge.trigger(...)` for GeckoLib/KBR/PAL/AnimCue; when authorized, check resource reload, orbit a frozen pose, move the actor independently and measure multi-instance frame time. Record any outstanding visual checks separately.

---

## 3. Progressive-Disclosure Reference Manual Index

Load only the reference needed for the current task:

| Task Need | Reference File |
| --- | --- |
| Camera vs world vs socket, a travelling upright gate, inter-tick motion, ray contacts, multi-view acceptance | [references/spatial-authoring.md](references/spatial-authoring.md) |
| Native v1/v2 fields, curves, shapes, bursts, ribbons, meshes, lights, 26.2 vs `opengl_direct` differences, and error-to-fix table | [references/effect-json-schema.md](references/effect-json-schema.md) |
| Writing cross-version `#version 330` `.fsh` shaders, vertex varyings, `EffectFrame` UBO, `#moj_import`, procedural SDF/Fresnel/noise idioms, HDR/fog | [references/custom-glsl-shaders.md](references/custom-glsl-shaders.md) |
| 6-layer VFX visual stack, blackbody value ladder, 3-phase timing, batch coalescing, and multi-instance concurrency budgets | [references/aesthetics-timing-and-performance.md](references/aesthetics-timing-and-performance.md) |
| Java `VfxEffects` / `EffectHandle` / `LumenFxKeyframeBridge` APIs, GeckoLib/KBR/PAL/AnimCue integration, Unity UPM, UE5 Niagara, Effekseer, ParticleCue Studio | [references/java-api-and-authoring-pipelines.md](references/java-api-and-authoring-pipelines.md) |

### Verified Starter Templates (`examples/`)

- [examples/arcane_impact_burst.json](examples/arcane_impact_burst.json): Cross-version (`1.20.1–26.3`) 3-layer combat impact (L4 dark alpha smoke + L1 incandescent core + L3 drag-braked sparks). Passes `--target all --tier combat --strict`.
- [examples/procedural_fresnel_ring.fsh](examples/procedural_fresnel_ring.fsh): Cross-version `#version 330` procedural Fresnel shockwave ring fragment shader compatible with 26.2/26.3 Vulkan/OpenGL and 1.20.1–26.1.2 OpenGL.

---

## 4. Bundled Deterministic Validator (`scripts/validate_lumenfx_effect.py`)

Zero external Python dependencies (Python 3.9+ stdlib only). Checks:
- Parser checks cover colour curves, blend modes, bursts, noise fields and mesh enums. Use `lod_mode: "lod_level"` for a fixed mesh LOD. The optional --full-mesh-export profile also checks for omitted fields. For a complete example, see [Frozen Heart](../../examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/aether/frozen_heart.json). Confirm the effect loads and is visible in the target client after validation.
- Asset existence & shader compatibility when `--assets-root <assets-dir>` is provided (verifies referenced `.fsh` & textures exist, flags headerless `vUv`/`uTime` shaders when targeting `26.2` or `all`).
- Visual contrast & performance budgets (`--tier ambient | combat | boss | showcase`): particle cap, emitter cap, overdraw score, dynamic light cap, ribbon tessellation, and All-Additive Whiteout detection.

```powershell
# Single file strict cross-version check
python scripts/validate_lumenfx_effect.py assets/my_mod/lumenfx/effects/slash.json --target all --tier combat --assets-root assets --strict

# Audit an entire mod's effects folder as JSON
python scripts/validate_lumenfx_effect.py assets/my_mod/lumenfx/effects --target 26.2 --tier ambient --assets-root assets --json
```
