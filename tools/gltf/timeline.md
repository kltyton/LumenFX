# Animation layers, socket events and light tracks

The offline baker can mix several glTF clips into one mesh sequence. It samples
the same local pose for mesh deformation, joint palettes, root translation,
camera and light transforms. Timeline JSON stays with the authoring files.
A compatible client consumes the usual effect JSON and LFMesh resources.

## Example

Save the following as `swing.json`. This example expects clips 0 and 1,
an arm node named `arm`, and a child named `marker`. Replace those names
with your own unique names or integer node indices.

```json
{
  "version": 1,
  "duration": 1,
  "layers": [
    { "clip": 0, "loop": true },
    {
      "clip": 1,
      "branches": ["arm"],
      "curve": "smooth",
      "fade_in": 0.25,
      "fade_out": 0.25
    }
  ],
  "events": [
    { "time": 0.125, "name": "prepare", "node": "marker" },
    {
      "time": 0.375,
      "name": "impact",
      "node": "marker",
      "offset": [0, 0, 0.5],
      "flash": { "color": [3, 0.5, 0.2], "radius": 5, "lifetime": 0.1 }
    }
  ]
}
```

```sh
python -m tools.gltf rig.glb swing-pack --id studio:swing --timeline swing.json --fps 12
python -m tools.gltf rig.glb pose-pack --id studio:pose --timeline swing.json --time 0.375 --skin-node 0
python -m unittest tools.gltf.test_timeline -v
```

The second example assumes node 0 is skinned. It exports a single mixed pose
and a GPU skin with that initial pose. No event light is spawned for stills.
Use a new output directory for every bake. Save stdout for the marker report.

## Timing and masks

- Use `--timeline` in place of `--clip`, `--overlay`, `--mask` and
  `--mix`. In Python, `bake(..., timeline=...)` accepts a path or dict.
- All times are seconds. Layers run over `[start,end)` within the timeline.
  Omitted bounds cover the whole timeline. A still exactly at timeline end
  samples the final layers at their end. A loop wraps at the last source key.
  The local source clock starts at `offset` (default 0), then advances at
  `speed` (default 1, range 0–64). Without `loop`, sampling past the last
  key holds its value. Speed zero holds the pose at the chosen offset.
- Layers are applied in array order. Each animated channel blends from its
  current local value, starting with the authored node defaults. Rotations
  use shortest-arc quaternion interpolation. Translations, scales and morph
  weights interpolate componentwise. Unmentioned channels retain the lower
  layers. This is an override stack with no additive transform mode.
- `weight` defaults to 1 and ranges from 0 to 1. Optional `fade_in` and
  `fade_out` ramp between zero and that weight, with `curve` set to
  `linear` (default) or `smooth` (cubic smoothstep). The ramps must fit
  inside the layer interval. For a crossfade, leave the lower clip at full
  strength during the upper clip's fade-in.
- `nodes` selects exact nodes. `branches` selects each root and its
  descendants. The union applies when both are present. Names must resolve
  uniquely in the selected scene. Omit both fields for an unmasked layer.
  Parent transforms still affect all children after local blending.
- `--time` trims from the front without resetting the source clocks.
  Timeline events before that instant are dropped. The remaining event
  times are shifted by the same amount in the output effect.

## Event and light behavior

Every event captures its node's transform at the exact source instant,
even between mesh samples. The optional local XYZ `offset` is transformed
with node scale and rotation. Report field `timeline.events` records
absolute `time`, relative `seconds` and scene-space `position`. A marker
without `flash` only appears in the report. With `--fps`, a flash adds a
timed native point light anchored at that sampled position in effect space.
It repeats with the whole effect. Neither event form executes a script,
registers a gameplay callback or follows a moving node after emission.

The [glTF object model](https://github.com/KhronosGroup/glTF/blob/main/specification/2.0/ObjectModel.adoc)
defines [animation pointer](https://github.com/KhronosGroup/glTF/blob/main/extensions/2.0/Khronos/KHR_animation_pointer/README.md)
paths for punctual lights. Supported targets here are
`/extensions/KHR_lights_punctual/lights/N/color` (VEC3),
`intensity` (SCALAR) and `range` (SCALAR). Range must already exist on a
point or spot light. Unmasked layers can animate those shared properties
for every node using the same light. Node masks affect transform and morph
channels only. Each sampled light key with animated properties includes
`parameters` in the report. Point lights become timed native emitters,
including changes at a fixed position. Dark samples preserve their time
slots. Intensity and radius are approximations. A selected [directional
light](README.md#studio-sun) drives Studio mesh shading. Other directional
lights stay in the report. See [pose caches and property tracks](playback.md)
for animated materials, UV transforms, camera projections and spot cones.

A sidecar file is limited to 1 MiB, 16 layers, 128 events and 3600 seconds.
Mesh frames, scene lights and flash emitters share a 256-emitter budget.
Mesh and light playback is stepped and subject to simulation cadence.
Lower the frame rate or trim the timeline if the effect exceeds the budget.
The editor timeline itself is never loaded into Minecraft.

## Spot lights

```sh
python -m tools.gltf beacon.glb beacon-pack --id studio:beacon --clip 0 --fps 8 --spot-lights
```

Use `--spot-lights` to generate unshadowed cones from `KHR_lights_punctual`.
The default keeps spot tracks in the report. Each light follows the node's
world position and transformed negative Z axis. The exporter converts the
inner and outer half angles from radians to full widths in degrees for the
existing scene light profile. The proxy accepts outer widths of 1–179 degrees.
The report flags clamping. A missing range uses four blocks. Color, intensity,
range and both cone angles can be animated with `KHR_animation_pointer`.

The converter writes a simulation emitter with a `unity_renderer.lights`
profile for each lit sample. A constant track uses a single emitter. The
runtime applies the effect owner's pose and its own scene lighting and
exposure. No Unity installation is required. The result approximates glTF
photometry. It does not add shadows or change a shader pack's lighting.
The asset checker counts the peak number of these overlapping one-burst
lamp windows, including point lights with the same playback period.
Independent periods and general particle light budgets add conservatively.
To verify the CPU submissions, generate the two-key fixture in
[`test_spots.py`](test_spots.py) with `moving()`, export it with
`--clip 1 --fps 2 --id qa:spot --spot-lights`, then run
[`SpotProbe.java`](tests/SpotProbe.java) against the output folder.
