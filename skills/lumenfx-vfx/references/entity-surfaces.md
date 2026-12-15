# Entity surface authoring

Use this route for cloth, skin, coatings, metal, wetness and highlights on adjacent model parts. Start from the rendered entity texture, its UV layout and the user's material reference.

1. Identify the textured draw and its exact resource ID. Use the model's active skin, including painted skin-through colour, local shading, dyed regions and alpha. Check whether the apparent seam is visible in the original draw. A model can paint the appearance of sheer cloth on opaque texels.
2. Copy [the surface profile](../examples/entity_surface.json) to `assets/<namespace>/lumenfx/entity_surfaces/<name>.json` and replace the example texture ID. Exact textures suit a single material layer. A profile that targets an entity type or texture prefix covers a family of renderers. Use a texture prefix only if it identifies that material across variants. An entity with a mixed atlas needs a zone map for its different surfaces. Load the real atlas and account for face rotation, mirroring and mixed materials on the same quad.
3. Pick the physical response. Sheer nylon retains the source colour and gains a fine directional highlight. Patent leather carries a broader continuous coat. Velvet has grazing fibre sheen, waxed canvas combines exposed weave with a coat, and glazed ceramic has a rough substrate underneath its smooth glaze. Set base roughness independently of the wet-film target. Start with small changes to wet darkening and check dry appearance first. Leave `textures.albedo_override` absent to follow the author's active skin. Handle LabPBR maps from the player's pack through `material.native_labpbr` where appropriate.
4. For a connected sleeve or boot, group adjacent surfaces that belong to the same physical material. Use the actual bone names from the model and split left and right limbs into separate `surface_groups`. For different UV islands or animated limbs use a Bedrock or mesh geometry provider when the model's renderer does not expose vanilla model geometry. Keep trim, fasteners and bare skin distinct through material ID masks. The guide gives the JSON fields, coordinate conventions and API. [Entity surface guide](https://github.com/kltyton/LumenFX/blob/main/docs/wiki/Entity-Dynamic-PBR-Surface.md)
5. When starting from a UE material or Material Instance, export a lit glTF material bake in Unreal Editor. Feed its UV0 maps to `tools/unreal/entity_materials/import_baked_material.py`. The converter writes LabPBR surface maps and an exact-texture profile, preserving the Minecraft base colour. A parsed Material Instance supplies supported parameters. Time, world position, lighting and gameplay-dependent graph values require an equivalent runtime input in Minecraft. [UE bake workflow](https://github.com/kltyton/LumenFX/blob/main/docs/wiki/UE-Entity-Material-Baking.md)
6. Verify at a fixed pose, camera, time and exposure with the effect off, dry, and wet. Compare the same patches of fabric away from beads and highlight peaks as well as the peak itself. Check the same material on a second model or texture variant, rotate the view across a seam, and compare at least two shader packs. Record the pack, loader, version, selected renderer and actual captures. A successful reload or a ZIP inspection provides different evidence from a rendered comparison.

The universal switch controls automatic treatment of unprofiled entities. Its default is off. For a targeted test, keep the switch at its default and load only the desired profile. Player file rules and Java API type/UUID overrides are documented in the guide. Third-party test models and reference packs belong in the private test instance. The optional built-in example ships the original vanilla entity materials.

## Reflection sampling and verification

Use `material.normal_filter` = `"linear"` (the default) for a continuous clear coat. Choose `"nearest"` for deliberately stepped, texel-sized highlights. The Java equivalent is `builder.normalFilter(NormalMapFilter.NEAREST)`. Set `material.shape_normal_lighting` independently when an authored normal field should shape lighting. Keep zone IDs discrete in both modes. Switching the normal filter must leave skin colour, transparency, roughness, emissive layers and wetness unchanged.
- For a normal map with LabPBR height in alpha, `material.height_scale` (`builder.heightScale(1.0f)`) scales the depth below the top surface. The default `1` keeps the map. At `0` the substrate is flat. The normal direction, albedo and shaderpack settings stay unchanged. Check the alpha channel before tuning thin coatings.

For a deforming mesh, keep `wetness.body_projected_water` false. Attached beads and stains then use the renderer's interpolated UVs even when `block_merge` and `wetness.entity_space_pattern` are enabled for the cloth. Inspect shared UVs and seams. Only rigid shells should use root-space water projection. Bind runoff outlets to live sockets for articulated drip points. Keep `wetness.combined_parallax_height` false unless water needs to displace the shaderpack's parallax rays. Check the GPU cost during a close pan with and without parallax. Compare a fixed material feature with a nearby bead through idle, arm swing, jump and landing before filming. Preserve the same lighting, lens and actor for native, dry and wet takes.


For custom geometry, compare an opaque model with one that reuses a translucent render type. Verify the active texture and surface binding after switching skins and after a reload. Registration alone does not prove that the renderer uses the profile. Capture the same moving camera once with only the original model and shaders, again with the dry material, and again with a real water source. Check an additional linear → nearest → linear sequence for sampler state leaking between draws.

## A mixed atlas and a connected garment

Make an RGBA zone PNG on the same UV layout as the skin. Red controls absorption, green controls droplet coverage, blue controls the surface water film, and the **alpha byte is a material ID**. Paint IDs without antialiasing or colour conversion. The skin's alpha still controls visibility. Use the exact byte for each surface.

| Surface | Alpha byte | Surface | Alpha byte |
| --- | ---: | --- | ---: |
| Face and eyes | 10 | Sheer nylon | 140 |
| Bare skin | 36 | Iridescent film | 166 |
| Hair | 62 | Patent leather or vinyl | 182 |
| Cotton or knit | 88 | Leather | 200 |
| Ripstop nylon or satin | 114 | Brushed metal | 222 |

For example, a cuff and a sleeve may touch even though they have different UV islands. Add the following fields to the texture-targeted profile if both pieces form one patent surface. Supply the garment's geometry and the real bone names. Use separate groups for each arm. Give brass buttons and exposed skin their own zone IDs. A silhouette gap, a raised seam or a painted shadow will still appear in the original model.

```json
{
  "textures": {
    "normal": "example:textures/entity/courier/separate_n.png",
    "connected_normal": "example:textures/entity/courier/connected_n.png",
    "surface_zones": "example:textures/entity/courier/zones.png",
    "bedrock_geo": "example:models/entity/courier.geo.json"
  },
  "block_merge": {
    "enabled": true,
    "scope": "bone_chain",
    "smooth_connected_normals": true,
    "continuous_droplets_and_weave": true,
    "respect_material_zones": true,
    "surface_groups": [
      {"bones": ["left_sleeve", "left_cuff"], "material_ids": [182]},
      {"bones": ["right_sleeve", "right_cuff"], "material_ids": [182]}
    ]
  }
}
```

Paint or bake the normal atlas for separate panels and record it in `textures.normal`. Put the welded result in `textures.connected_normal`. The merge switch uses the pair at runtime. To automatically bake the connected atlas, supply the Bedrock geometry and set `block_merge.bake_merged_normal` when a separate atlas is present. Keep the UVs aligned and use `continuous_droplets_and_weave` to tie entity-local patterns to the merge switch. Give both atlases the same AO, height and dimensions so the comparison isolates the normal directions. For cloth without authored parallax relief, a LabPBR height byte of 255 leaves parallax neutral. Keep real height data from the active material.

For player skins with a base layer and an outer shell, use texture-specific zones only for the skin they were authored for. A general player profile can use native LabPBR maps and a light wetness response. Verify that visible clothing and hair overlays retain their original alpha and that cutouts still expose the underlying skin.

If a resource pack already supplies the dry surface, use `"material": {"native_labpbr": true}` in the profile. When starting from a UE bake, run the importer at the LumenFX checkout root. Read its generated JSON before adding any whole-surface scalar overrides. In particular, a fixed `unreal_material.roughness` can flatten the variation in a baked roughness map.

For a visual reference, rotate a fabric swatch under one light and look for the grazing-angle highlight in the fibres. For a shader-pack comparison, check which PBR convention the pack reads before judging metal or roughness values. [NVIDIA's illustrated fabric sheen reference](https://docs.omniverse.nvidia.com/materials-and-rendering/latest/templates/parameters/OmniSurface_Sheen.html) · [Iris PBR standards](https://shaders.properties/current/how-to/pbr_standards/)

Keep velvet's grazing sheen, nylon's directional highlight and the second reflection of a glossy coating independently adjustable. The glTF references show the layered response and the role of the mesh tangent. Use them to judge the look when authoring the corresponding LumenFX preset. [Khronos sheen](https://github.com/KhronosGroup/glTF/blob/main/extensions/2.0/Khronos/KHR_materials_sheen/README.md) · [Khronos anisotropy](https://github.com/KhronosGroup/glTF/blob/main/extensions/2.0/Khronos/KHR_materials_anisotropy/README.md) · [Disney's measured-material comparisons](https://www.disneyanimation.com/publications/physically-based-shading-at-disney/)

## Authoring the rain response

For a close-up, keep the camera fixed across several releases. Follow one stationary bead, a near miss and a merger. Vary the viewing angle and check that damp tracks stay on the garment. Look for repeated paired beads, rows of parallel highlights, uphill motion when the supply falls and new trails after the surface stops draining. Use the smooth droplet style unless the pack explicitly requests a pixel grid. Check that the larger bead keeps its highlight through coalescence, any residual bead comes out of its volume, and no dark internal border flashes. Use `rain_runoff.glsl` for the shared volume and slope transition. Test both slow drainage and a hard shower without overriding the source albedo or alpha.

Keep retained moisture, deposited water and incoming rain separate. An author-supplied positive rain signal is an explicit source. Vary wetness alone with rain at zero and check for unwanted new beads. Record storm, newly placed cover, removal of cover and clear weather from the same camera. Check that an old bead stays put as it shrinks, including across the next incoming packet. Trace a near drop through a solid impact, a ripple and a moving entity in separate shots. Check the upper bounds of the entity and use sockets for authored outlets. The surface shader integrates local water supply. Only the flight pass resolves individual world impacts.

For airborne drops compare an oblique shot with an overhead shot of the same shallow pool. Check velocity alignment during ascent and descent, the radial wave, delayed central jet and weaker inner wave. The jet must share the impact budget. Keep flat water outside the wave optically stationary. Use `rain_impact.glsl` for this response and keep screen refraction within the visible depth surface. Record the loader, shader and actual frame interval separately from capture time.

Keep the authored albedo and alpha. Use the zone mask to choose where water can collect and the gravity map or connected groups to guide runoff across a garment. Start with small pinned beads at low `dropletActivity`. Rain feed and retained surface water drive merging and sliding independently from the animation clock. Reserve continuous trails for sustained heavy rainfall. Watch the existing trail fade and beads shrink after rain stops. Verify each stage against a dry frame at the same exposure.

For natural variation, keep relief in surface coordinates and vary arrival times and entry points with cumulative water supply. Reconstruct the previous strike from its own key. Its trail must stay put when the next bead forms. Check a wide shot for rows of equal spacing and a close shot for repeated pairs, sliding marks and simultaneous growth. Include a second parallel plane, repeat arrivals at a fixed camera, then cut the supply. Frame noise and camera motion can hide a regular pattern or make stationary highlights flicker.

The rain optics in `shaders/include/surface/rain_water_lens.glsl` are shared by the entity fragment shader and the block pass. Use the shared lens for new water-bearing surfaces. Give it a local contour and downhill direction, with the host renderer supplying a surface color and view frame. The entity path samples the authored texture and requires an active compatible shader pack. The block path samples the existing scene on the GPU, checking depth before using a refracted sample.

For a cuff, hem or bag, measure the lowest exposed edge in the renderer’s bind pose after model scaling. In `wetness.runoff_outlets`, use at most four objects with `x,z` as yaw-local offsets divided by box width and depth (−2 to 2) and `y` as height above the feet divided by box height (0 to 2). The optional `socket` names a registered animated world-space socket. The xyz fields remain the fallback. Omission gives two approximate outlets. Keep private model measurements in the local author pack. Check the outlet in side view during a turn and from the front with the ground in frame. Look for a growing tip, a free drop, contact with the floor or fluid and a final splash. Disable the block layer for the entity check and remove the debug wetness override before testing drying.

Record dry, light rain, sustained rain and clearing with a fixed camera and exposure. Zone alpha is a discrete ID, separate from texture opacity. The G channel controls bead coverage. Sheer nylon needs its original hue and alpha under a low-contrast broad highlight. Compare the elongated core of a patent coat against the separate roughness of a wet knit. Check a second shader and a moving close-up for seams, moiré and large opaque spots. Preserve current resource-pack pixels and emission.

Use LumenFX alone to verify dry authored materials (or test wet/frost shading with `/lumenfx surface debug` and `MaterialSlotParameters`). Dynamic environmental surface states and custom world overlays are supplied by client mods implementing `EntitySurfaceStateProvider` or `WorldSurfaceOverlay`; check active player exclusion rules in `config/lumenfx/entity-surfaces.json` before debugging a missing effect. Keep the original RGB and alpha. Avoid painting an opaque second skin over translucent fabric. Verify generic fallback on a second unrelated texture without an authored match.

For readability at a distance, compare a full figure and a close view under the same light, camera, animation and exposure. Use `stain_contrast` to separate broad saturated areas from dry fibres. Tune `max_darkening` with the red absorption mask for cloth. Keep absorption low on sheer fabric and use the blue film mask and `wet_f0` for a moving highlight. The green mask and `streak_strength` control drainage. Start with the model's UV flow map for animated meshes. Check that narrow drops integrate into the wider sheen in a moving wide shot, and that the sheen recedes before the damp cloth dries. Avoid enlarging individual drops to compensate for a weak wet front.

Measure the narrowest visible UV island before tuning bead density. For an island of width `w` texels on an atlas of width `W`, the approximate number of primary cells across it is `w / W × uv_pattern_scale × droplet_scale`. With a 3-texel panel on a 512-texel atlas, a scale of 1.5 and density of 63 give just 0.55 cells. A scale of 10.5 and density of 43 give 2.65. Scale the chart to suit the actual mesh. Keep fine detail below the shimmer threshold in motion. Check the direction of each UV island individually, including mirrored faces.

Inspect the sampled normal across the target region. A large texture can still contain a flat patch. Where the author supplies geometry, use `textures.bedrock_geo` with `block_merge.bake_merged_normal`, `smooth_connected_normals` and the relevant surface groups. Preserve the connected normal ID when adapting a loaded profile through the API. Verify the selected runtime map and the original alpha at the actual draw. Switch just the moisture source for a matched wet and dry comparison.

For a custom environment or world surface overlay, register an `EntitySurfaceStateProvider` or `WorldSurfaceOverlay` through `EntitySurfaceOverlays` and unregister on teardown. Do not set a global API override to simulate live weather. Check that the player's exclusions in `config/lumenfx/entity-surfaces.json` still win. `IrisWorldOverlayCompositeMixin` defers `WorldSurfaceOverlay.onRenderWorld(...)` until Iris finishes writing its final color attachment; keep the frame's world projection and take a fresh `context.copySceneColor(encoder)` snapshot at draw time.

### Inspect the material boundaries

Use the same camera, sun, weather and shader settings for the original, dry and forced-wet frames. Sample a midtone away from highlights to catch lost albedo or flattened alpha. Check both sides of a sleeve at grazing angles and include the foot of a joined boot. Compare a separate normal atlas and a connected one with the same height and AO. Treat actual trim and painted folds as intentional until the source view proves otherwise.

Keep LabPBR metal identifiers discrete at painted or oxidized boundaries. Inspect the plant, exposed metal and patina separately. Retain authored maps on dry materials. Check that gel retains its inner color and translucent shell. Disclose any scripted wetness, accelerated playback, static model preview or missing shader path in the comparison.

### Sockets, shade and animation

When authoring `wetness.runoff_outlets` on a rigged entity, bind cuff or hem tips to live animated sockets registered in `VfxBoneSocketRegistry` so any client overlay emitting drips follows the actual animated pose instead of an approximate bounding-box offset.

For translucent weave, record a dry OFF/ON pair in the same light before testing wet shading. Compare the original hue, bands and alpha at normal and grazing angles. Check whether cast shadows already darken the OFF shot. Keep the authored base colour in both shots. For patent coatings, move the camera across the actual seam while watching the highlight across UV islands and bone boundaries.

## Checking a finished pack

Complementary Reimagined r5.9.3 reads custom entity materials with **Resource Pack Support → labPBR** (`RP_MODE=3`). With Photon Shaderpack 1.3b, enable **Normal Mapping** and **Specular Mapping**. In BSL 10.1.9, enable **Advanced Materials** and select **labPBR 1.3** (`MATERIAL_FORMAT=1`). Reload the shader pack after changing these settings. The same model and camera can look nearly identical in dry and wet frames when the pack skips both maps.

Record dry and wet frames from the same camera with the same shader, exposure, skin and time of day. Use an untreated patch of skin or cloth in the same frame to check lighting. For sheer textiles, compare the RGB and alpha of the original texture with the pack and inspect the hue in a region away from highlights. For a grouped garment, compare enabled and disabled merging at the same close-up and viewing angle. Verify the selected atlas for each shot, then rotate the view to check whether the highlight crosses the joint. A gap, a painted stripe and a raised cuff each need a different artistic decision.

Some model loaders allocate a texture name such as `namespace:textures/15` when the model loads. That number can change on reload. Associate the selected model's authored material with its live draw texture in the renderer's model-change callback. Scope an adapter to the player and the renderer's texture prefix. Replace or unregister the old profile when the skin changes. Confirm a rendered slot for that player, the selected profile and its actual normal and zone maps before recording an authored result.

For a custom renderer, change the skin inside its own client and verify both appearances with the same UUID override. Record the actual draw texture, the resolved material profile and the active shader pack in each shot. An original-texture comparison can change the selected texture for subsequent shots. Reset and verify that state before timing or capturing the authored material. A preview using exported geometry tests the authored maps. The renderer's in-game model switch checks the integration.

Check luminous accessories in a fixed night-time view with shaders off, with shaders on and LumenFX disabled, then with both on. Preserve the source model's original emission routing and light values, including YSM's `ysmGlow` groups. Check the actual renderer with the mod disabled as an emission control. For a LabPBR material, encode emission in the specular map. Check the pack's bloom and exposure independently of material roughness or wetness. [YSM model authoring](https://ysm.cfpa.team/wiki/tph2yetr/) · [Iris PBR standards](https://shaders.properties/current/how-to/pbr_standards/)

For crowded scenes, keep a copy of the starting world and record shader settings, resolution, weather, camera and the actual visible entities. Measure frame intervals over a fixed camera path. Record approach, the closest pause, turning and departure separately, including the 95th and 99th percentiles and the number above 50 ms. Include the same route with the surface feature off. Check that the same material layers and draw bindings remain active. On Minecraft 26.2 the rule for controlling natural spawns is `/gamerule minecraft:spawn_mobs false`; verify the game's reply before taking the baseline.
