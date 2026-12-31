<p align="right">
  <strong>English</strong> | <a href="Niagara-and-Unity-Workflow-zh">简体中文</a>
</p>

# Niagara, Unity, Effekseer & `.fx` Workflow

LumenFX separates **offline authoring/conversion** from the **lightweight runtime JAR**, while providing built-in pure-Java runtime loaders for **Effekseer (`.efkefc` / `.efk`)**, **UE4–UE5.9 `.uasset`**, and **`.fx` NBT archives**. None of the Unity, Unreal Editor, or .NET compiler binaries are shipped inside the Minecraft mod JAR.

---

## 1. Unity ParticleSystem (Shuriken) — UPM Editor Plugin

The Unity Editor exporter is packaged as a standard Unity Package Manager (UPM) package in `tools/unity/` (`com.kltyton.lumenfx.exporter`) and supports **Unity 2020.3 LTS and newer**.

### Installing & Exporting Steps

1. In Unity, open **Window → Package Manager → + → Add package from disk...** and choose `tools/unity/package.json` (or **Add package from git URL...**: `https://github.com/kltyton/LumenFX.git?path=/tools/unity`).
2. Optional creator tools:
   - Create Minecraft-scaled starter hierarchies via **GameObject → LumenFX** (`Sprite Burst Preset`, `Ribbon Trail Preset`, `Mesh Spark Preset`).
   - Toggle the Scene View **Minecraft 1-Block Grid & Player Height Guide** via **Tools → LumenFX → Toggle Minecraft 1-Block Grid**.
3. Select one or more root `GameObject`s in the Hierarchy window and open **Tools → LumenFX → Particle Exporter...**.
4. Configure your resource namespace, effect ID (or enable **Batch Export**), output directory, and optional `pack.mcmeta` output, then click **Validate** (clickable inline diagnostics) or **Export**.

### Supported Unity Features

- **Main & Emission**: Duration, looping, prewarm, simulation speed, start delay, curves & two-curve ranges (with weighted tangents & wrap modes), rate over time, rate over distance, bursts with probability and cycles, ring buffer modes.
- **Shapes**: Point, Sphere, Hemisphere, Circle, Box, Rectangle, Donut, Cone, Single Sided Edge, Mesh, and Sprite emission shapes (with shape textures).
- **Motion & Physics**: Velocity over Lifetime (including orbital/radial), Force over Lifetime, Inherit Velocity, Limit Velocity, Size/Color/Rotation over Lifetime & by Speed, Curl Noise, External Force Fields, World & Plane Collisions, Triggers, and Sub-Emitters.
- **Renderers & Materials**: Billboard (including Stretched, Horizontal, Vertical, Align to Direction, Min/Max Viewport Size, Flip), Mesh renderers, Particle & Ribbon Trails, Texture Sheet Animation (Grid & Sprite List), Built-in & URP Particle shaders, plus **URP Shader Graph** (Unlit, Metallic Lit, Specular Lit, Complex Lit) and custom `LumenFxFragment` shader tags.

See [`tools/unity/README.md`](https://github.com/kltyton/LumenFX/blob/main/tools/unity/README.md) for the complete exporter specification.

---

## 2. Unreal Engine Niagara — UE5 Editor Plugin & Offline Compiler

The offline Niagara compiler lives in `tools/compiler/` (.NET 10) alongside the **UE5 Editor Plugin** (`tools/unreal/LumenFxExporter/LumenFxExporter.uplugin`) and export scripts in `tools/unreal/`.

### Option A — UE5 Editor Plugin (Recommended for Creators)

1. Copy `tools/unreal/LumenFxExporter` into `<YourUE5Project>/Plugins/LumenFxExporter` and enable **LumenFX Niagara Exporter** in **Edit → Plugins**.
2. Configure the `LumenFX` repository path and default output directory in **Project Settings → Plugins → LumenFX Exporter**.
3. Right-click any `UNiagaraSystem` asset in the Content Browser and choose **LumenFX → Export to Minecraft LumenFX...** to run pre-export validation and async compilation with live progress logs. See [`tools/unreal/LumenFxExporter/README.md`](https://github.com/kltyton/LumenFX/blob/main/tools/unreal/LumenFxExporter/README.md).

### Option B — CLI Workflow Overview

1. Export the target Niagara System, Emitters, Materials, Functions, and Texture2D descriptions using `tools/unreal/Export-UnrealAssets.ps1` (UAssetAPI JSON) plus full-resolution source PNGs.
2. Run the offline compiler:
   ```powershell
   dotnet build tools/compiler/LumenFx.Compiler.csproj -o compiler-out
   dotnet compiler-out/LumenFx.Compiler.dll niagara <json-root> /Game/Path/To/NS_MyEffect.NS_MyEffect my_mod:effects/my_effect <png-root> <resources-root> <aliases.json> <render-profile.json> <vector-fields-root> <unreal-source-root>
   ```
3. Check `mip_data` in each `.lftex.json`. Every referenced `.lftx` must exist. The `niagara` command exports PNG files and metadata but leaves mip generation for editor textures to a separate step. For `build_backend` set to `unreal_native`, build the native tool with `tools/unreal/texture_build/Build-TextureBuild.ps1` and a matching Unreal source tree. Include the compiled `tools/textures` classes, LumenFX and their dependencies on `<tools-classpath>`.
   ```powershell
   java -cp "<tools-classpath>" com.kltyton.lumenfx.tools.texture.TextureBaker --native <texture-directory> <native-executable> <source.uproject> <target-platform> <mounts.json> <work-directory> <cache-directory>
   ```
4. Package the entire generated `assets/<namespace>/` tree, including textures, shaders and vector fields. Each `.lftx` checks the SHA-256 digest of its `.lftex.json`. Bake again after changing the settings.

If UE5.9 editor export fails in `ReadLocMetadataObject`, check the UAssetAPI reader for `FTextSourceSiteContext`. In UE5.9’s `GatherableTextData.cpp`, `DevNotes` precedes `InfoMetaData` and `KeyMetaData` when editor data is retained and `FortniteMainBranchObjectVersion` is at least 260. Guessing from the editor version alone can misalign the read.

### Option C — Direct `.uasset` conversion

The Java converter reads versioned Niagara and Cascade packages with tagged properties. Keep any matching `.uexp` beside the `.uasset`. Put the game’s Gson and LumenFX JARs on the classpath. This Windows example uses both files in the current directory.

```powershell
java -cp "lumenfx-neoforge-26.2-0.4.9.jar;gson.jar" com.kltyton.lumenfx.effect.asset.unreal.UAssetConverterCli input.uasset effect.json
```

The optional third argument maps mesh paths to exported LumenFX IDs, e.g. `{"/Game/FX/SM_Leaf.SM_Leaf":"demo:fx/leaf"}`. Missing geometry produces a warning and skips that renderer. The fourth argument maps full Unreal material object paths to LumenFX `materials` entries. Append `- material-map.json` to supply only a material map.

```json
{
  "/Game/FX/M_Flame.M_Flame": {
    "fragment_shader": "lumenfx:core/effect",
    "textures": { "Sampler0": "demo:textures/fx/flame.png" },
    "blend": "additive",
    "depth_test": true,
    "depth_write": false,
    "cull": false
  }
}
```

Ship the referenced shaders, textures and meshes. An unmapped external material retains its source path and produces a warning. The converter uses untextured `lumenfx:core/color` with an inferred blend mode. Dynamic render targets still need their live inputs.

#### Package versions and conversion scope

[Epic’s migration guide](https://dev.epicgames.com/documentation/en-us/unreal-engine/unreal-engine-5-migration-guide) covers UE4.0–4.27 projects. Layouts follow UE5.9’s `ObjectVersion.h`, `PackageFileSummary.cpp` and `ObjectResource.cpp`. The reader accepts `LegacyFileVersion` −1 through −9, `FileVersionUE4` 214–522 and `FileVersionUE5` 0 for legacy packages or 1000–1018. These are file object versions, distinct from editor releases. Packages without version information and cooked data without property tags require export with the matching engine or a schema-aware tool.

- **Cascade** follows `ParticleSystem.Emitters` in order and reads enabled LOD 0 modules. It handles constants, ranges, curves and baked lookup tables for supported fields including spawn rates, bursts, lifetime, size, rotation, velocity, acceleration, color and atlas frames. Socket-driven AnimTrail renderers, unbounded lifetimes and unsupported modules produce diagnostics.
- **Niagara** direct conversion uses tagged properties and defaults for sprites, ribbons and mapped meshes. `unreal_uasset_metadata` records sources, script names and warnings. Lights and other renderers that depend on compiled programs appear in `compiler_renderers`. Loading this JSON does not execute those renderers. A package containing only such renderers leaves any existing output untouched.
- **For working lights or original Niagara scripts**, use option A or B with the original system and its dependencies. The offline compiler reads current system and particle `CachedScriptVM` data, attribute layouts and data interface bindings. Editor assets use `ScriptRuntimeCompiledDataForEditor` and cooked assets use `ScriptRuntimeCookedDataMap`. Recompile and save in the matching Unreal project if cached programs are missing or stale. Direct-conversion JSON cannot replace the source package.

### Supported Niagara & Offline Compiler Capabilities

- **CPU VectorVM**: Executes compiled system/emitter Spawn & Update bytecode with persistent ID tables, LUT/curve sampling, curl noise & 3D vector fields (`.lfvf`), and Niagara integration.
- **GPU Simulation (SPIR-V Compute & GPU Ribbon)**: Compiles Niagara GPU compute stages and executes them natively on the active GPU backend (Vulkan or OpenGL compute) with SSBO state persistence, GPU ribbon aggregation/sorting, and proper instance draining/reclamation.
- **Cooked DXIL Materials & Skeletal Meshes**: Reconstructs cooked DXIL pixel shaders using authoritative `!dx.entryPoints` `sigId` input signatures (preserving `SV_IsFrontFace`, `View.TwoSidedSign`, and multi-channel `BufferLoad`) alongside cooked skeletal mesh compilation (`CookedSkeletalMeshCompiler`) and smooth normal export.
- **SimCache Playback (`.lfsc`)**: Loads offline-recorded or runtime-recorded Niagara SimCaches (both CPU and GPU frames), supports seamless handoff back to live GPU simulation with full attribute restoration (`Float`, `Int`, `Half`, persistent IDs, and `AcquireTag`), and enforces per-device allocation limits safely.
- **Renderers & Components**: Sprite (including cutout geometry & automatic pixel coverage), Ribbon (GPU & CPU paths, custom profiles, Hermite adaptive tessellation, dual UVs), Mesh (multi-LOD slots), Light, Decal, Volume, fullscreen post-processing (`PostProcessEffectComponent`), and Perlin-noise camera shakes (`CameraShakeSourceEffectComponent`).

See [`tools/compiler/README.md`](https://github.com/kltyton/LumenFX/blob/main/tools/compiler/README.md) for CLI arguments and advanced options.

---

## 3. Effekseer (`.efkefc` / `.efk`) — Pure-Java Runtime & Single-JAR CLI

LumenFX includes a built-in **pure-Java Effekseer runtime** (no native JNI/OpenGL-only libraries required) supporting both **`.efkefc`** package containers and legacy **`.efk`** binary effects across Vulkan and OpenGL on all 10 targets:

- **Resource Pack Layout**: Place `.efkefc` or `.efk` files under either `assets/<namespace>/effeks/<path>.efkefc` (AAA Particles-compatible layout) or `assets/<namespace>/lumenfx/effects/<path>.efkefc`.
- **Automatic Dependency Resolution**: Relative `.png` textures, `.efkmodel` binary meshes (versions 0–6), `.efkcurve` curves, and `.efkmat` material binaries are automatically resolved alongside the effect (parent directory, `effeks/<effectId>/`, `lumenfx/effects/<effectId>/`, lowercase MC-safe paths, and case-insensitive fallback).
- **Java API (`EffekseerEffects`)**: Play through `VfxEffects.spawn(...)` or `com.kltyton.lumenfx.api.client.effekseer.EffekseerEffects.spawn(clientLevel, info)` with `setDynamicInput(handle, 0..3, value)` and `sendTrigger(handle, 0..3)`.
- **Standalone Offline Converter CLI (Zero Extra Dependencies)**: Convert `.efkefc` / `.efk` files or directories into LumenFX JSON v1 directly with any LumenFX release JAR:
  ```powershell
  java -cp lumenfx-neoforge-26.2-0.4.7.jar com.kltyton.lumenfx.effect.asset.effekseer.EffekseerConverterCli <input.efkefc|dir> <output.json|dir>
  ```

---

## 4. Standalone `.fx` NBT Archive Loader

LumenFX includes a standalone pure-Java `.fx` NBT archive reader and native IR compiler (`com.kltyton.lumenfx.effect.asset.fx.*`) across all 10 targets with zero external dependencies:

- Place `.fx` files under `assets/<namespace>/lumenfx/effects/<path>.fx` (or `assets/<namespace>/fx/<path>.fx`) and spawn them through the unified `VfxEffects.spawn(...)` API.
- Translates archive emitters, curves, emission shapes, beams, trails, lights, and materials into LumenFX's native runtime IR with full lifecycle cleanup on natural end, manual `close()`, level changes, and `F3+T` reloads.

---

## 5. Blockbench Authoring — ParticleCue Studio (`1.1.0+`)

For creators who want to author, tweak, live-sync, or preview LumenFX assets directly alongside Minecraft models and animations without opening Unity or Unreal Engine, install **[ParticleCue Studio](https://github.com/kltyton/ParticleCue-Studio)** (Blockbench Desktop `5.0.0+`):

- **Direct LumenFX JSON v1 Authoring**: Build and preview `sprite`, `ribbon`, `beam`, and `.lfmesh` `mesh` emitters with interactive SVG Curve & RGBA Gradient editors, dynamic lights, volumes, decals, and collision.
- **Visual GLSL Shader Authoring**: Compose procedural materials or wire custom GLSL shaders visually with live WebGL2 compilation diagnostics (`GLSL OK`) and native `.fsh` export.
- **Cross-Format Import & Non-Destructive Overrides**: Import and convert Effekseer (`.efkefc` / `.efk`), inspect UE5 Niagara `.uasset` and Vibrant Visuals `.texture_set.json`, and apply non-destructive overrides to exported Unity Shuriken / UE Niagara assets while preserving compiled programs and `.lfsc` / `.lfvf` references.
- **Live MC Resourcepack Sync & Portable Sharing**: Sync authored effects directly to a target Minecraft resource pack (`F3+T` instant reload), preview `pre_effect_script` directives on Blockbench keyframes (with optional AnimCue Studio & PAL Bend Player Tools integration), and share projects via Portable ZIP or Self-Contained `.bbmodel`.
