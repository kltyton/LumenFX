# LumenFX Java API, Animation Keyframes & Cross-Engine Pipelines

> Source-verified against `VfxEffects.java`, `EffectHandle.java`, `LumenFxKeyframeBridge.java`, and LumenFX offline tooling (`tools/unity/`, `tools/unreal/`, `tools/compiler/`, `ParticleCue Studio`).

---

## 1. Client Java API (`VfxEffects`, `EffekseerEffects` & `EffectHandle`)

All effect formats (LumenFX JSON v1, Effekseer `.efkefc` / `.efk`, Unity exports, and UE5 Niagara compilations & `.uasset`) share one uniform entry point on the client. For Effekseer effects using dynamic inputs (`0..3`) or triggers (`0..3`), `com.kltyton.lumenfx.api.client.effekseer.EffekseerEffects` provides `spawn(ClientLevel, EffekseerEmitterInfo)`, `setDynamicInput(handle, index, value)`, and `sendTrigger(handle, index)`.

> **Version Import Note**: On Minecraft `26.1.2 / 26.2 / 26.3`, use `net.minecraft.resources.Identifier`; on `1.20.1 / 1.21.1`, use `net.minecraft.resources.ResourceLocation`.

### 1.1 Spawning & Lifecycle Control

```java
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.VfxEffects;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

Identifier id = Identifier.parse("my_mod:combat/arcane_impact_burst");
if (VfxEffects.hasEffect(id)) {
    EffectHandle handle = VfxEffects.spawn(clientLevel, id, worldPos, seed);

    // Optional: call once if pose updates come from a render-thread locator/bone pass
    // handle.trackRenderSamples();

    // Update world position or full 3D pose (position, quaternion, scale)
    handle.moveTo(nextPos);
    // For a rotating socket, replace moveTo with a current-frame pose:
    // handle.setPose(new EffectHandle.Pose(nextPos, q.x, q.y, q.z, q.w, 1.0f));

    // Optional: multiply RGBA tint at runtime
    // handle.setColor(0.5f, 0.9f, 1.0f, 1.0f);

    // Optional: set beam endpoint for "beam" renderers
    // handle.setBeamEnd(targetPos);

    // Check liveness (false when finished, closed & drained, level changed, or resources reloaded)
    if (!handle.isAlive()) {
        // release reference
    }

    // Smoothly stop emitting new particles and let living particles finish naturally
    handle.close();
}
```

### 1.2 Dynamic Niagara User Parameters

For UE5 Niagara effects exposing `User.*` parameters, push values lock-free via `EffectHandle.ParameterValue`:
- `ParameterValue.ofFloat(float)` / `ofFloats(float...)` (1–4 components)
- `ParameterValue.ofInts(int...)` / `ofBooleans(boolean...)`
- `ParameterValue.ofSourcePosition(double x, double y, double z)` (in Unreal cm; converted per frame)

### 1.3 Ambient / Entity-Attached Effect Hygiene

See [attachment and gameplay](spatial-authoring.md#attachment-and-gameplay) for same-frame socket axes, shadow-pass isolation, ray endpoints and separate impact lifetimes. `trackRenderSamples()` gates emission when samples are absent. The host still has to supply interpolated transforms.

- **Check `handle != null && handle.isAlive()`** before updating; re-spawn only when needed so you never leak duplicate stacked handles on the same entity!
- **Always call `handle.close()`** when the entity dies, dismounts, leaves render distance, or transitions state.
- **Avoid spawning a new handle every tick** for continuous trails: spawn **one** looping handle with `local_space: false` + `rate_over_distance` (or `distance_spacing`) and update it via `handle.moveTo(pos)` / `handle.setPose(...)`.

---

## 2. Animation Particle Keyframes (`LumenFxKeyframeBridge`)

LumenFX provides zero-hard-dependency soft integration with **GeckoLib (4.x / 5.x)**, **KBR / KBR-Lite**, **PAL / PALMore**, and **AnimCue (`interactive_animation` 0.1.2+)**:

### 2.1 Keyframe Effect ID Resolution (`LumenFxKeyframeBridge.parseEffectId`)
- Explicit prefix `lumenfx:<ns>:<path>` or `lumenfx/<ns>:<path>` → forces LumenFX dispatch.
- Standard `<ns>:<path>` → plays via LumenFX when loaded (on KBR / AnimCue, priority is Vanilla → KBR → LumenFX).
- Bare `<path>` → resolves against `lumenfx:<path>`.

### 2.2 Manual Trigger Inside GeckoLib / PAL / PALMore Callbacks
Standalone GeckoLib and PAL/PALMore preserve their native callback-only model. Call `LumenFxKeyframeBridge.trigger(...)` inside your particle keyframe handler to gain automatic 3D locator/bone/bend pose tracking and stop/reset cleanup:

```java
LumenFxKeyframeBridge.trigger(
        clientLevel,
        animatableHost,
        entity,          // nullable
        controllerKey,   // nullable
        controllerName,
        rawEffectId,     // e.g. "lumenfx:my_mod:combat/slash"
        locatorName,     // nullable Blockbench locator name
        preEffectScript, // nullable
        bindToActor,     // nullable Boolean
        x, y, z
);
```

Lifecycle cleanup helpers:
- `LumenFxKeyframeBridge.stopForHost(host)`
- `LumenFxKeyframeBridge.stopForController(host, controllerKey)`
- `LumenFxKeyframeBridge.stopEffect(host, effectId, locator)`
- Global hooks: `addFilter(...)`, `addSpawnListener(...)`, `setAutoInterceptEnabled(boolean)`.

---

## 3. Cross-Engine Offline Authoring Pipelines

| Pipeline | Tool Location | Coordinate / Scale Rule | Key Constraints |
| --- | --- | --- | --- |
| **Blockbench (`ParticleCue Studio 1.1.0+`)** | `https://github.com/kltyton/ParticleCue-Studio` | Right-handed, `1 unit = 1 block` | Direct LumenFX JSON v1, Effekseer `.efkefc`/`.efk`, UE5 `.uasset`, Vibrant Visuals `.texture_set.json`, custom GLSL shaders, Live MC Resourcepack Sync, and lossless overrides (`EngineOverride.applyOverridesLossless`) for Unity/UE5 exports. |
| **Effekseer (`.efkefc` / `.efk`)** | `assets/<ns>/effeks/<path>.efkefc` or `assets/<ns>/lumenfx/effects/<path>.efkefc` | Right-handed (auto-mapped to LumenFX coordinates) | Pure-Java runtime & single-JAR `EffekseerConverterCli`; auto-resolves relative `.png`, `.efkmodel` (v0–6), `.efkcurve`, `.efkmat`. |
| **Unity Shuriken (UPM)** | `tools/unity/` (`com.kltyton.lumenfx.exporter`) | `1 Unity unit = 1 block`; left→right handed `(x, y, -z)` (Cone Volume rotates `(x, z, -y)` to align `+Z` → `+Y`) | Zero silent skip on Validate/Export. Rejects 3D Start Rotation X/Y, `_DISTORTION_ON`, `_NORMALMAP`, `_REQUIRE_UV2`, non-readable meshes. Supports URP Shader Graph & `"LumenFxFragment"` tag. |
| **UE5 Niagara** | `tools/unreal/LumenFxExporter` + `tools/compiler/` (.NET 10) + `UAssetConverterCli` | **`100 Unreal cm = 1 block`** (1.8-block player = 180 cm) | GPU emitters MUST have **Fixed Bounds** enabled in Niagara to prevent frustum pop-out. `GPUComputeSim` requires `UnrealSourceRoot` configured in Project Settings. Direct UE 4.26–5.8 `.uasset` conversion is also available via `UAssetConverterCli`. |

### Lossless Override Rule for Exported Unity / UE5 Assets
Exported Unity/Niagara JSONs contain compiled binary/bytecode payloads (`niagara`, `spawn_program`, `update_program`, `gpu_program`, `sim_cache`, `.lfvf`, `.lfmesh`, and strict `MeshRendererJson` entries). When tweaking visual parameters (scale, speed, color tint, blend, HDR, sort order), **patch only the targeted fields in place** — never regenerate or rewrite the whole file from scratch, or you will silently strip compiled simulation programs!

## Baked sequences and runtime emitters

Inspect the emitter and renderer inventory first. A package with no mapped renderers cannot establish successful playback. Report the unsupported renderer or missing dependency, keep the original asset, and avoid substituting stock sprites. When the job requires native simulation parity, keep a sequence preview separate from that acceptance check.

For a permitted baked look, see [Riverlight](../../../examples/riverlight-pack/README.md). Capture the licensed material in its source renderer, preserve linear alpha and edge detail, and pack frames with a known duration and grid. Its shader interpolates adjacent frames in an 8 × 8 atlas. Compare the first, mid-transition and wrap frames over bright and dark backgrounds in game. Keep attribution and license text with the pack. Describe the result as an offline sequence with real-time composition in LumenFX. State which parts still use native emitters.
