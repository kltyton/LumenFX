<p align="right">
  <strong>English</strong> | <a href="Niagara-and-Unity-Workflow-zh">简体中文</a>
</p>

# Niagara, Unity, Effekseer & `.fx` Workflow

LumenFX separates **offline authoring/conversion** from the **lightweight runtime JAR**, while providing built-in pure-Java runtime loaders for **Effekseer (`.efkefc` / `.efk`)**, **UE5 `.uasset`**, and clean-room **`.fx`** archives. None of the Unity, Unreal Editor, or .NET compiler binaries are shipped inside the Minecraft mod JAR.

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
3. Optional texture mip/compression baking via `./gradlew.bat bakeEffectTextures` for `.lftex.json` sidecars.
4. Package the generated `assets/<namespace>/lumenfx/...` files into your mod or resource pack.

### Option C — Direct UE5 `.uasset` Loader & Zero-Dependency CLI

For Unreal Engine 4.26–5.9 `.uasset` (with optional paired `.uexp`) Niagara packages, LumenFX includes a pure-Java parser and standalone CLI converter directly inside the mod JAR:

```powershell
java -cp lumenfx-neoforge-26.2-0.4.7.jar com.kltyton.lumenfx.effect.asset.unreal.UAssetConverterCli <input.uasset|dir> <output.json|dir>
```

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

## 4. Clean-Room `.fx` Archive Compatibility

LumenFX implements an independent clean-room `.fx` NBT archive reader and native IR compiler (`com.kltyton.lumenfx.effect.asset.fx.*`) across all 10 targets without bundling or requiring Photon or LDLib2:

- Place `.fx` files under `assets/<namespace>/lumenfx/effects/<path>.fx` (alongside their referenced textures/meshes) and spawn them through the unified `VfxEffects.spawn(...)` API.
- Automatically maps archive emitters, curves, emission shapes, collisions, beams, trails, mesh particles, and material definitions into LumenFX's native runtime IR, with full cleanup on natural completion, manual `close()`, level changes, and resource reloads (`F3+T`).

---

## 5. Blockbench Authoring — ParticleCue Studio (`1.1.0+`)

For creators who want to author, tweak, live-sync, or preview LumenFX assets directly alongside Minecraft models and animations without opening Unity or Unreal Engine, install **[ParticleCue Studio](https://github.com/kltyton/ParticleCue-Studio)** (Blockbench Desktop `5.0.0+`):

- **Direct LumenFX JSON v1 Authoring**: Build and preview `sprite`, `ribbon`, `beam`, and `.lfmesh` `mesh` emitters with interactive SVG Curve & RGBA Gradient editors, dynamic lights, volumes, decals, and collision.
- **Visual GLSL Shader Authoring**: Compose procedural materials or wire custom GLSL shaders visually with live WebGL2 compilation diagnostics (`GLSL OK`) and native `.fsh` export.
- **Cross-Format Import & Non-Destructive Overrides**: Import and convert Effekseer (`.efkefc` / `.efk`), inspect UE5 Niagara `.uasset` and Vibrant Visuals `.texture_set.json`, edit `.fx` GZIP NBT archives, and apply non-destructive overrides to exported Unity Shuriken / UE Niagara assets while preserving compiled programs and `.lfsc` / `.lfvf` references.
- **Live MC Resourcepack Sync & Portable Sharing**: Sync authored effects directly to a target Minecraft resource pack (`F3+T` instant reload), preview `pre_effect_script` directives on Blockbench keyframes (with optional AnimCue Studio & PAL Bend Player Tools integration), and share projects via Portable ZIP or Self-Contained `.bbmodel`.
