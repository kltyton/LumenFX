<p align="right">
  <strong>English</strong> | <a href="Entity-Dynamic-PBR-Surface-zh">简体中文</a>
</p>

# Entity Dynamic PBR & Multi-Material Surface Layering

> **Library Scope:** **LumenFX `0.4.7`** provides the entity dynamic PBR shading pipeline and client extension interfaces (`EntitySurfaceOverlays`, `EntitySurfaceStateProvider`, `WorldSurfaceOverlay`) across Minecraft `1.20.1`, `1.21.1`, `26.1.2`, `26.2`, and `26.3`. It ships no gameplay features or weather simulation of its own; client mods implement those hooks to drive dynamic environmental states or render custom world overlays.

## Requirements & Shader Pack Settings

- **Entity Materials & Garment Dripping:** Requires **Iris (or Oculus on Forge `1.20.1`)** and an entity-material-capable shader pack. On its own, LumenFX activates only authored resource-pack/mod profiles; players can enable the optional built-in **LumenFX · Vanilla Entity Materials** pack or customize `config/lumenfx/entity-surfaces.json`.
- **Recommended Shader Settings** (reload the shader pack after changing):
  - **Complementary Reimagined:** Set **Resource Pack Support → labPBR** (`RP_MODE=3`);
  - **Photon:** Enable both **Normal Mapping** and **Specular Mapping**;
  - **BSL:** Enable **Advanced Materials** and choose **labPBR 1.3** (`MATERIAL_FORMAT=1`);
  - **iterationRP:** Works directly with entity PBR maps enabled.
- **Luminous Accessories:** Emissive model parts (such as YSM `ysmGlow` groups) continue routing through the model renderer's native emissive pass, with bloom and exposure controlled by the active shader pack ([YSM Authoring](https://ysm.cfpa.team/wiki/tph2yetr/) · [Iris PBR Standards](https://shaders.properties/current/how-to/pbr_standards/)).
- **Minecraft `26.3` Shader Note:** Entity-material shader integration targets **Iris `1.11.x`**'s OpenGL path; Iris `1.12.3`'s rewritten Vulkan backend requires separate integration ([Iris 1.12.3 Notes](https://modrinth.com/mod/iris/version/fvZhQOqk) · [NeoForge PR #3619](https://github.com/neoforged/NeoForge/pull/3619)).

---

## Key Capabilities

1. **Native-Resolution Pixel Preservation + Per-Fragment Precision (`per_fragment_4k`)**
   - Keeps original albedo textures (`64×64`, `128×128`, `256×256`, `512×512+`) crisp with `GL_NEAREST` (`crisp_pixel_albedo: true`) and eliminates unpremultiplied mipmap edge bleeding, while evaluating micro-droplets, rivulets, and specular BxDFs at full screen fragment resolution.
2. **Ten material zones**
   - The alpha channel of `surface_zones` (`zones.a * 255`) selects a material. LumenFX uses per-fragment normals in its GLSL shaders to shade hair, skin, eyes, fabric and coated surfaces. The bridge reads supported Unreal parameters and baked maps. Bake arbitrary material graphs before importing them.
3. **Open Dynamic Surface State Pipeline (Wetness, Droplets, Wading, Frost & Sheen)**
   - Shaders consume continuous per-entity `wetness`, `rainExposure`, `submersion`, `dropletActivity`, `soakedHeight`, `rainWetness`, `sheenBoost`, and `frostLevel` values from external providers, `MaterialSlotParameters`, or `/lumenfx surface debug`.
4. **Cross-Bone Connected Surface Welding (`block_merge`)**
   - Allows resource-pack and mod authors to group touching cubes across separate bones and UV islands (`block_merge.surface_groups`), baking smooth continuous curvature normals in bind pose and anchoring droplets/weave in entity space across sleeves, boots and armor. Painted bands, geometric ridges and independent bone animation are preserved.
5. **Runtime Auto-Baked Gravity Flow Maps (Bedrock Cubes & Triangle Meshes)**
   - Supports pre-baked `flow_map` PNGs, automatic bind-pose `-Y` gravity and upward-exposure baking from Bedrock `.geo.json` (`textures.bedrock_geo`) on reload, and programmatic triangle-mesh flow baking (`EntityGravityFlowBaker.bakeTriangleMesh` + `RuntimeFlowMapRegistry.registerApiBaked`).
6. **Unreal material parameters and baked maps**
   - Use a JSON `"ue5_material"` block or extract supported scalar and vector parameters from `.uasset` and companion `.uexp` files using `UnrealMaterialProfileBridge`. For authored Material Graph expressions, bake the resulting textures in Unreal Editor and import the glTF material maps. [Unreal baking workflow](UE-Entity-Material-Baking.md)

---

## Surface State Layering, Outlets & Client Extension APIs

### 1. Surface State Precedence
- LumenFX evaluates every entity starting from a dry baseline (`0`), layering in order: `WorldSurfaceOverlay.sampleBaseEntityState(...)` (optional environmental baseline) → client debug overrides (`/lumenfx surface debug`) → `MaterialSlotParameters` scalar overrides (`SurfaceWetness`, `SurfaceRainExposure`, `SurfaceDropletActivity`, `SurfaceSheenBoost`, `SurfaceFrost`) → registered `EntitySurfaceStateProvider` plugins.
- Concrete weather tracking, rainfall physics, eave drips, and drying simulations live outside LumenFX in client mods built on these hooks.

### 2. Garment Runoff Outlets (`wetness.runoff_outlets`)
Authors can declare up to four explicit outlets inside `wetness` for client surface overlays that emit drops from cuffs, hems, or equipment edges:
- Lateral `x` and forward `z` are in bounding-box widths/depths (`-2..2`, rotated with entity yaw); `y` measures height above feet in bounding-box heights (`0..2`).
- Providing an optional `socket` resolves the live animated world position from `VfxBoneSocketRegistry` first, falling back to `x/y/z` if absent.
- Set `wetness.droplet_strength` to `0` to keep a smooth wet film while suppressing beads and drips.

```json
{
  "wetness": {
    "runoff_outlets": [
      {"x": -0.55, "y": 0.47, "z": 0.08, "socket": "left_cuff"},
      {"x": 0.55, "y": 0.47, "z": 0.08, "socket": "right_cuff"}
    ]
  }
}
```

### 3. Client Extension Java API (`EntitySurfaceStateProvider` / `WorldSurfaceOverlay`)
- **Entity State Only:** Register an `EntitySurfaceStateProvider` via `EntitySurfaceOverlays.registerStateProvider(...)` to drive wetness, frost, or sheen from abilities, potions, or custom weather logic.
- **Custom World Overlays & Environmental Tracking:** Client mods that render world-space surface overlays on `LumenGpu` (with automatic Iris post-composite ordering and refraction scene-color snapshots) or supply environmental baselines implement `WorldSurfaceOverlay` and register it with `EntitySurfaceOverlays.registerWorldOverlay(...)`:

```java
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceOverlays;
import com.kltyton.lumenfx.api.client.surface.WorldSurfaceOverlay;

WorldSurfaceOverlay overlay = new WorldSurfaceOverlay() {
    @Override
    public void onClientTick(Minecraft client, boolean entitySurfacesEnabled) {
        // Advance mod-owned client simulation
    }

    @Override
    public void onRenderWorld(WorldRenderContext context) {
        // Submit custom draws on LumenGpu using context.modelView(), projection(),
        // target(), and copySceneColor(encoder)
    }
};
EntitySurfaceOverlays.registerWorldOverlay(overlay);
// Unregister on teardown: EntitySurfaceOverlays.unregisterWorldOverlay(overlay);
```

- Override `includeUnprofiledEntities()` (calling `EntitySurfaceOverlays.refreshWorldOverlayFallback()` on change) to opt unprofiled entities into generic fallback; player `OFF` and entity/UUID exclusions in `config/lumenfx/entity-surfaces.json` always take top precedence. Legacy `config/lumenfx/block-rain.json` has been removed.

---

## Resource-Pack Profile Schema

Place opt-in JSON profiles under `assets/<namespace>/lumenfx/entity_surfaces/*.json`:

```json
{
  "priority": 20,
  "resolution": 1024,
  "crisp_pixel_albedo": true,
  "droplet_style": "high_res_smooth",
  "pixel_grid_size": 256,
  "targets": {
    "entities": ["minecraft:player", "minecraft:armor_stand"],
    "textures": ["my_pack:textures/entity/character.png"],
    "texture_prefixes": ["my_pack:textures/entity/characters/"],
    "match_player_skins": false,
    "match_custom_player_models": false
  },
  "textures": {
    "normal": "my_pack:textures/entity/character_n.png",
    "specular": "my_pack:textures/entity/character_s.png",
    "surface_zones": "my_pack:textures/entity/character_zones.png",
    "flow_map": "my_pack:textures/entity/character_flow.png",
    "bedrock_geo": "my_pack:geo/character.geo.json"
  },
  "material": {
    "preset": "waxed_canvas",
    "static_sheen_scale": 1.0,
    "normal_compensation": 1.18
  },
  "ue5_material": {
    "uasset": "my_pack:ue5/mi_character.uasset",
    "shading_model": "SubstrateSlab",
    "hair_angel_ring": 1.15,
    "face_sss": 1.10,
    "stocking_sheer": 1.05,
    "satin_reflect": 1.15,
    "fuzz_amount": 1.05,
    "roughness": 0.62,
    "clear_coat": 0.25,
    "clear_coat_roughness": 0.12,
    "anisotropy": 0.35,
    "specular": 0.5,
    "subsurface_tint": [1.0, 0.76, 0.68]
  },
  "wetness": {
    "enabled": true,
    "max_darkening": 0.44,
    "saturation_boost": 0.28,
    "wet_smoothness_target": 0.90,
    "wet_f0": 0.068,
    "droplet_scale": 26.0,
    "droplet_strength": 1.32,
    "droplet_speed": 0.42,
    "micro_droplet_scale": 82.0,
    "streak_strength": 0.92,
    "droplet_refraction_darken": 0.30,
    "stain_contrast": 0.56
  }
}
```

> **Automatic Flow Baking:** When `textures.flow_map` is omitted and `textures.bedrock_geo` is provided, LumenFX automatically bakes a bind-pose gravity flow and upward-exposure map during resource reload.

### Optional material presets and UE scalar inputs

Set `material.preset` to `velvet`, `waxed_canvas`, or `glazed_ceramic` when no native LabPBR specular map is available. Each preset has its own shader response, even when no `surface_zones` texture exists: velvet adds a soft grazing pile sheen and fine pile normal; waxed canvas adds warp/weft relief and a broken, water-shedding film; glazed ceramic combines a smooth dielectric body with a separate tight clear-coat lobe. An explicit `clear_coat_roughness` tunes both the clear-coat lobe and its texture-space smoothness approximation. Native/authored LabPBR maps keep precedence over these preset fallbacks.

The included [`llama_decor_waxed_canvas.json`](../../examples/vanilla-entity-surfaces/assets/lumenfx/lumenfx/entity_surfaces/vanilla/fabric/llama_decor_waxed_canvas.json) demonstrates a scoped, visible vanilla use. It matches only llama-decor textures under the pre-1.21.2 `textures/entity/llama/decor/` path and the newer `textures/entity/equipment/llama_body/` path; it does not assign a fabric preset to the llama's fur. Use velvet and glazed ceramic on small local material-preview swatches or matching authored surfaces, rather than applying either to an entire animal. Item-atlas sprite IDs are not entity-texture targets.

In `ue5_material`, `roughness` / `base_roughness` controls dry base roughness and leaves the independent `wetness.wet_smoothness_target` unchanged. `clear_coat`, `clear_coat_roughness`, `anisotropy`, and `specular` each drive their own shading input. The texture-space LabPBR bake folds the clear coat into effective smoothness; LabPBR has no view-direction field for anisotropy or cloth fuzz, so directional anisotropic sheen and fibre highlights are available only in the per-fragment path. Omitted UE inputs preserve the selected preset's base response. Existing UE scalar names (`satin_reflect`, `fuzz_amount`, `hair_angel_ring`, and others) keep their previous meanings.

---

## `surface_zones` Channel Layout & 10 Material Classes

| Channel | Meaning |
| :---: | :--- |
| **R** | Absorbency / wet darkening weight (`0..1`) |
| **G** | Hydrophobic bead/droplet formation weight (`0..1`) |
| **B** | Fabric / surface micro-roughness normal intensity (`0..1`) |
| **A** | **Material Class ID** (`0..255`, matched to nearest bucket below) |

| `zones.a` | Material Class | Optical Shading Model & Wet Response |
| :---: | :--- | :--- |
| `10` | **Face skin and eyes** | `baseSpec.r >= 0.55` selects the iris caustic and a sharp corneal highlight. Lower values use Burley diffuse shading with warm subsurface scattering. Both exclude droplets. |
| `36` | **Exposed Skin** | Warm peach rim SSS + dewy micro-droplets, zero wet darkening |
| `62` | **Hair** | The hair shader approximates the Marschner reflection, transmission and secondary reflection lobes (`R`, `TT`, `TRT`). |
| `88` | **Cotton / Knit Cloth** | Matte porous absorption (strong wet darkening & saturation boost) + soft Charlie fuzz |
| `114` | **Satin and waterproof nylon** | A clear coat and anisotropic GGX highlights follow the weave. Water forms distinct beads. |
| `140` | **Sheer nylon / hosiery** | Keeps the active skin’s colour, painted shading and alpha. Fibres add directional sheen and slightly more coverage at grazing angles. Wet film and beads produce local highlights. Raising `stocking_sheer` reduces fibre coverage. |
| `166` | **Iridescent Film** | Thin-film interference color shift + high specular gloss |
| `182` | **Glossy PVC / Patent Vinyl** | Clean dual-lobe ClearCoat specular highlight with strong grazing Fresnel |
| `200` | **Supple Leather** | Soft macro creases + warm semi-matte oil sheen |
| `222` | **Forged / Brushed Metal** | Directional brushed roughness, zero wet darkening, broken water film emphasizing bright beads |

---

## Connected Surface Welding & Cross-Bone Reflections (`block_merge`)

In Minecraft cube and Bedrock models, garments such as sleeves, over-the-knee boots, or segmented armor plates are frequently split into multiple cubes across adjacent bones and separate UV islands. Without surface welding, each cube reflects according to its own face normals, which can break highlights across the garment.

LumenFX's opt-in **`block_merge`** system (disabled by default) lets authors group visually continuous panels via `surface_groups`. The baker fits smooth curvature normals across touching blocks in bind pose—extending slopes beyond UV island margins—and optionally maps droplets and micro-weave into entity-local space, keeping highlights continuous while bones continue animating independently.

### Profile Example (Over-the-Knee Patent Boots)

```json
{
  "textures": {
    "normal": "example:textures/entity/boots_n.png",
    "connected_normal": "example:textures/entity/boots_connected_n.png",
    "surface_zones": "example:textures/entity/boots_zones.png",
    "bedrock_geo": "example:models/entity/boots.geo.json"
  },
  "block_merge": {
    "enabled": true,
    "scope": "bone_chain",
    "smooth_connected_normals": true,
    "continuous_droplets_and_weave": true,
    "respect_material_zones": true,
    "surface_groups": [
      {"bones": ["right_boot_shaft", "right_ankle", "right_foot"], "material_ids": [188, 182]},
      {"bones": ["left_boot_shaft", "left_ankle", "left_foot"], "material_ids": [188, 182]}
    ],
    "bake_merged_normal": true,
    "surface_curvature": 0.707,
    "world_surface_scale": 1.0
  }
}
```

> Replace the illustrative bone names with those in your model. Place symmetric limbs (left vs. right sleeve or boot) in separate `surface_groups` entries even when they share a material ID, while trim, skin, and nylon remain cleanly separated by their own material IDs.

### Field Reference

- **`scope`**: `same_bone` welds touching cubes within one bone; `bone_chain` connects adjacent bones along a limb; `all_connected` groups touching cubes across the full model. Only geometrically touching cubes are joined.
- **`surface_groups` / `bone_groups`**: Each `surface_groups` entry selects the intersection of listed bones and integer alpha IDs in `surface_zones` (each bone/material pair belongs to at most one group). Use `bone_groups` for models without a zone map. For a unified finish across panels, give them matching specular and zone RGB values.
- **`textures.normal` / `textures.connected_normal`** select the separate and connected atlases. Explicitly disabling merging selects the separate atlas. The connected atlas uses the same UVs and LabPBR channel layout. `material.native_labpbr` gives the active pack's native normal map precedence.
- **`bake_merged_normal` and `surface_curvature`** control generation of the connected atlas. For authored merge profiles with `textures.bedrock_geo`, omit `textures.connected_normal` to let LumenFX generate it when `textures.normal` is absent or `bake_merged_normal` is true. The bake stores curvature in R/G and neutral parallax height in A. If a required input is unreadable, rendering falls back to the normal map for the separate parts.
- When merging is active, `continuous_droplets_and_weave` uses the body's local coordinates for the weave. Water on animated surfaces follows the texture by default. Group surfaces for continuous materials and lighting.
The merged-normal bake uses the profile’s `resolution`, up to four times the UV atlas dimensions. A 256-pixel atlas with narrow sleeve panels can use 1024-pixel normals while keeping the original albedo.

- `world_surface_scale` controls the projected weave and any explicitly enabled body-space water per unit length. Use `wetness.uv_pattern_scale` to tune the spacing of beads that follow animation.

### Advanced Surface Refinements

- **Normal map filtering** controls how highlights move. The default `material.normal_filter` value `"linear"` interpolates adjacent normals for patent leather and polished metals. Use `"nearest"` or `builder.normalFilter(NormalMapFilter.NEAREST)` for pixel-sized facets. Both filters respect `shape_normal_lighting`. Albedo, material IDs, flow maps and droplet style are independent. Dry materials work without a water source mod.
- For a normal map with LabPBR height in alpha, `material.height_scale` (`builder.heightScale(1.0f)`) scales the depth below the top surface. The default `1` keeps the map. At `0` the substrate is flat. The normal direction, albedo and shaderpack settings stay unchanged. Check the alpha channel before tuning thin coatings.
- **Shape-Normal Lighting (`material.shape_normal_lighting`)**: Set `"shape_normal_lighting": true` (Java: `EntitySurfaceProfile.Builder.shapeNormalLighting(true)`, default `false`) when a normal map represents the macro shape of a garment. Supporting shader packs (such as iterationRP) use this smooth shape normal for diffuse shading and shadow incidence while keeping weave and water droplets on the detail normal.
- **Painted-Highlight Albedo Override (`textures.albedo_override`)**: Pre-painted shading seams baked into an albedo texture remain visible even under welded normals. Authors can supply a native-resolution `textures.albedo_override` with softened painted highlights on selected regions; omitting it uses the model's original texture (`crisp_pixel_albedo` applies to both).
- **Independent Pattern Space & UV Density (`wetness.entity_space_pattern` / `wetness.uv_pattern_scale`)**:
  - Attached beads and damp patches follow interpolated triangle UVs through idle, arm swings, bending and jumps. Water can still drain along the flow map. Mirrored UVs can repeat patterns. Inspect UV seams in motion.
  - `wetness.entity_space_pattern: true` (`entitySpacePattern(true)`) projects the weave independently. For the old root-relative water projection across disjoint UV islands, enable `wetness.body_projected_water` (`bodyProjectedWater(true)`). Use that option on rigid shells. Keep the default `false` for articulated sleeves and hems.
  - `wetness.combined_parallax_height` (`combinedParallaxHeight(true)`) defaults to false. Parallax probes read substrate height. The final shaded pixel retains the water normals, refraction and highlights. Enable the option to include water relief in ray marching and check the cost during a close camera pan.
  - To emit falling drops from an animated cuff, set a `socket` in `wetness.runoff_outlets` and publish it each frame from the renderer. Without a socket the outlet follows the entity's position and orientation.
  - `wetness.uv_pattern_scale` (Java: `uvPatternScale(float)`, default `1.0`) tunes UV-mode droplet density on tightly packed texture atlases—larger values yield smaller, denser droplets.

### Java Runtime Baking & Override API

```java
var config = SurfaceBlockMergeConfig.builder()
        .enabled(true)
        .respectMaterialZones(true)
        .addSurfaceGroup(
                java.util.List.of("right_boot_shaft", "right_ankle", "right_foot"),
                java.util.List.of(188, 182))
        .build();

var normalId = EntitySurfaceOverlays.bakeMergedBedrockNormalMap(mapId, geoJson, config, zonesId, 512);
if (normalId != null) {
    var profile = EntitySurfaceProfile.builder(profileId)
            .addTexture(albedoId)
            .normalMap(normalId)
            .surfaceZonesMap(zonesId)
            .blockMerge(config)
            .build();
    EntitySurfaceOverlays.registerProfile(profile);
}
```

- `bakeMergedBedrockNormalMap` offers 4-argument (no zone map) and 5-argument (zone map resource ID) overloads, returning the registered normal map ID on success or `null` on failure. Custom triangle-mesh renderers can supply topology via `bakeMergedMeshNormalMap` using the same grouping and zone boundaries.
- Use `/lumenfx_surface merge on|off|auto` for live in-game inspection, or `EntitySurfaceOverlays.setBlockMergeOverride(profileId, config)` in Java (`null` profile ID targets the global override; `null` config clears it).

---

## Optional Built-in Vanilla Pack & LabPBR Stacking

Enable **LumenFX · Vanilla Entity Materials** from the resource-pack menu (or install the identical standalone ZIP) for metal, oxidized copper, gel, wood, skin, scales, fur, and llama decor. The 29 profiles and 6 original normal/specular maps apply to the textured entities in each supported version, covering 159 distinct entity IDs across the five versions. Area effect clouds, interactions, lightning bolts, markers and text displays use particles, procedural geometry, text or invisible helpers without a suitable entity texture. Browse all editable profiles in [`examples/vanilla-entity-surfaces`](https://github.com/kltyton/LumenFX/tree/main/examples/vanilla-entity-surfaces).

- **Seamless External LabPBR Compatibility**: Use `material.preset` as a fallback substrate and `material.native_labpbr: true` to prefer active `_n.png` / `_s.png` sidecars from the player's resource-pack stack. Dry surfaces keep the external pack's authored detail while weather dynamically layers water films and droplets on top.
- **LabPBR Metal ID Preservation**: Per the [LabPBR Material Standard](https://shaderlabs.org/wiki/LabPBR_Material_Standard), specular green-channel codes (`230` for iron, `234` for copper, etc.) are preserved intact during wet-film compositing.
- **Clean Author Precedence**: Built-in base rules use priority `-100` and texture-specific rules use `-80`; author rules with higher priority override them cleanly.

---

## Client Configuration & Mod Policy API

On first resource load, LumenFX generates `config/lumenfx/entity-surfaces.json`. **Universal fallback starts disabled** (`mode: "DEFAULT"`), so only explicitly matched authored profiles run out of the box. Edit the file and press **`F3+T`** to reload on the local client.

| `mode` | Behavior |
| :---: | :--- |
| **`DEFAULT`** *(initial)* | Applies matched authored profiles only; universal fallback can be enabled per rule or via the mod API. |
| **`ALL`** | Enables dynamic surfaces for all supported textured entities: matched authored profiles take precedence, while unmatched modded/custom entities receive a general weather wetness layer. |
| **`SELECTED`** | Enables only entity types or individual UUIDs explicitly set to `true` in this client file. |
| **`OFF`** | Master client override that disables all entity surface effects, including resource-pack profiles and mod API registrations. |

### Client Config Example

For universal coverage across all supported entities, set `{"mode": "ALL"}`. To opt in players and one specific mod while excluding a single instance:

```json
{
  "mode": "SELECTED",
  "types": {
    "examplemod:*": true,
    "minecraft:player": true
  },
  "entities": {
    "62904ffd-8332-4f33-b524-4ad1ccc41e65": false
  }
}
```

- **Rule Precedence**: `entities` matches persistent entity UUIDs; `types` accepts full registry IDs, namespace wildcards (`namespace:*`), and `*`. Within each source, precedence is **UUID > exact type > namespace wildcard > global wildcard**. Explicit client file rules always override the mod API, and client `mode: "OFF"` overrides everything.

### Mod Policy API

Renderers that allocate texture IDs at runtime can register the selected model's profile from their model-change callback. Match the player and the renderer's texture prefix or current draw texture. Replace the profile when the model or skin changes and unregister it when the renderer releases the model. A numeric texture suffix can change at the next launch.

```java
EntitySurfaceOverlays.setEnabled(true);
EntitySurfaceOverlays.setTypeRules(Map.of(
        "minecraft:creeper", false,
        "examplemod:*", true
));
EntitySurfaceOverlays.setEntityEnabled(entity.getUUID(), false);
```

- Pass `null` to `setEnabled(null)`, `setTypeEnabled(type, null)`, or `setEntityEnabled(uuid, null)` to clear an API rule, or call `setEntityRules(map)` for batch updates. API calls operate in memory without modifying the player's config file.

### Model Compatibility in Universal Mode

- **Standard `Model` / `ModelPart` Entities**: Universal mode can automatically bake shared bind-pose connected normals in the background from rest-pose geometry and UVs, while preserving native normal maps (and preserving original normals if one entity draws multiple distinct geometries with the same texture).
- **Custom Models & Third-Party Renderers**: Custom models submitted through standard textured entity draws automatically receive body-space water films, beads, and waterlines even after swapping skins. Supplying LabPBR maps, `surface_zones`, or calling `bakeMergedBedrockNormalMap` / `bakeMergedMeshNormalMap` refines material response and cross-block highlights. Pure particle, text-display, or procedural-beam draws have no model surface and are unaffected.

---

## Debug Commands & Java API Reference

- `/lumenfx_surface status` — Inspect active rendering mode (`per_fragment_4k`), loaded profiles and active slots. On 26.2 and 26.3 the slot counter counts entity/texture bindings, which can share a physical slot.
- `/lumenfx_surface wetness auto | <0.0..1.0> [rainExposure]` — Override wetness for testing or restore natural weather physics.
- `/lumenfx_surface style auto | high_res_smooth | pixel_aligned` — Switch between smooth high-precision droplets and pixel-aligned droplets.
- `/lumenfx_surface merge on | off | auto` — Toggle connected-surface merging live for side-by-side comparison.
- **Core Public APIs**: `EntitySurfaceOverlays`, `EntitySurfaceProfile`, `SurfaceBlockMergeConfig`, `UnrealSurfaceMaterial`, `EntityGravityFlowBaker`, `RuntimeFlowMapRegistry`.
