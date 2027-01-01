# Facing, attachment and depth

Before choosing a renderer, freeze the action and walk around it in imagination. Which details should turn to stay readable? Which should become foreshortened? Which should hide behind the actor? Write down **centre, orientation, silhouette and lifetime** per layer. The same spell often needs several answers.

## Decide per layer

| Purpose | Position and history | Orientation and shape | Check from the side |
| --- | --- | --- | --- |
| Pin glint, diffuse smoke, small bloom accent | Emit on a socket or let it drift | A sprite with `view` stays parallel to the screen. `facing` points towards the camera position. | Stays legible. It should not carry the outline of a gate, weapon or flower. |
| Tilted crown, muzzle flash, shield rim | Follow a socket each displayed frame | Use `local` alignment with an oriented pose. Author the principal plane perpendicular to the socket normal. | The ring becomes an ellipse and raised details separate. The normal follows pitch and roll. |
| Fixed portal, standing rune | Freeze the placement transform at creation. For a travelling gate, update its centre. | Use world axes with an authored yaw or a frozen oriented anchor. Share that frame across the aperture, shadow, highlights and rim. | See the near rail, throat and far rail. The opening never turns to greet a spectator. |
| Floor telegraph, landing or hit | Anchor to the actual contact, independent of subsequent owner motion | A horizontal quad is appropriate on flat ground. For sloped or wall marks use the hit normal and a stable tangent. | A thin mark can disappear edge-on. Keep the gameplay footprint accurate. |
| Petal, seed or flying shard | Follow its trajectory | Give asymmetric silhouettes a mesh with thickness and spin. Use `velocity` only while the direction is reliable. | See a changing edge. Near zero speed the renderer may fall back to view direction. Hold a stable pose when needed. |
| Trail, lash or wake | Keep past samples in world space. Feed the live head separately. | The path conveys motion. A camera-facing strip can help readability. Use a tube, crossed sections or a mesh if the cross section matters. | Old samples stay behind. Break history across teleports. |
| Ray or tether | Use current start and end points | The centreline belongs to the world. A soft glow strip may face the camera. Place the core and helical strands along the same axis. | Both ends stay registered from oblique views. Only a qualifying contact creates an impact. |

**Camera, player and target are different inputs.** A billboard reacts to each viewer. An attack aimed at an actor uses the actor's world position, even when a spectator watches or the player is in third person. A fixed structure retains the authored frame. A rotating world object can still spin about its own axis.

## Native JSON choices

`local_space` controls simulation relative to the owner, including offsets and particle history. It does not select which way a quad faces. For an ordinary point emitter, separate these choices:

| `local_space` | Alignment | Example |
| --- | --- | --- |
| `true` | `view` | A soft glint riding on an animated muzzle |
| `true` | `local` | A crown following the socket pose, including roll |
| `true` | `world` | An upright gate whose centre follows the owner. Use a zero centre offset or supply a translation-only anchor if off-axis offsets must stay world-fixed. |
| `false` | `world` | A detached gate left at departure. Stop emitting there or hold the source still for the remaining births. |
| `false` | `view` | Smoke left behind by a travelling source |

These are **emitter fragments** for native JSON. Merge them into a complete emitter with material, timing and budget. The renderer binding name `unity_renderer` is also usable in native assets. Its presence alone does not establish an exporter's identity.

A flat floor ring can stay a quad. A `Vertical` billboard still swivels in yaw. A `Billboard` with `alignment: "world"` starts in XY, with a +Z normal and +Y up. The `Horizontal` mode sets a +Y normal regardless of the ordinary alignment field.

```json
{
  "renderer": "sprite",
  "local_space": false,
  "unity_renderer": { "billboard": { "mode": "Horizontal" } }
}
```

For a tilted ring whose geometry is authored in XZ with local +Y pointing out, start with the [complete mesh block](effect-json-schema.md#62-cross-version-mesh-export), select the actual mesh and material, and set these sibling fields. Keep `mesh.facing_mode` at `default` unless the mesh itself must reorient. `camera_plane` and `camera_position` introduce a further view-dependent transform. Validate the entry rotation, locked axis and actual asset axes.

```json
{
  "renderer": "mesh",
  "local_space": true,
  "unity_renderer": { "mesh_motion": { "alignment": "local", "depth": 1.0 } }
}
```

For an upright gate authored in XY, use `"alignment": "world"` inside `mesh_motion`. Set the same authored yaw on all parts, for example `"start_rotation_xy": [0, 0.43]` in radians. Pick dimensions for the asset. `depth` scales an existing third dimension. It cannot give a flat mesh thickness. A pose at placement can also carry arbitrary orientation, using `local` alignment and keeping that pose fixed.

A normal sprite without a facing binding defaults to a camera-facing quad. An explicit `mesh_motion` block defaults to world alignment. For native analytic meshes without a Niagara root or any `unity_renderer`, `EffectJson` supplies default mesh motion. An existing partial `unity_renderer` does not get that fallback. Inspect the mesh and host transform. Also check `shape.unity.align_to_direction`, stretched modes, source-engine bindings, active shaders and nonuniform owner scale. Preserve compiled Niagara data, custom facing vectors and Unity export fields. Avoid batch-changing every sprite in a file.

## Build a silhouette that survives a camera orbit

- Give a flower burst a shallow curved surface, staggered short and long tapered rays and interleaving arcs at different heights. Use a broad soft glow sparingly behind the centre. Check that its faint outer rays also follow the flower.
- For a portal, recess the opening inside two staggered rims and bridge them with short arcs. Use one opening phase for the backing and luminous seam. Inspect front, edge and back for gaps, doubled brightness and sorting errors.
- For pixel art, quantize **object UVs** and use a few value bands. Keep curves, triangles, twisting leaf shapes and fine streaks. Screen-space quantization can swim as the camera moves. Check front/back emission, overdraw and occlusion before increasing opacity. Match the theme with identifiable shapes.
- Recheck shader inputs after a renderer change. The shared mesh vertex path sets `effectParticle.zw` to zero even when `ParticleData.z` carries atlas phase. For a fixed-duration layer, reserve a free material parameter for seconds and multiply by normalized age. For randomized lifetimes use a verified per-instance channel. Do not overwrite a parameter shared by layers of different durations.

## Attachment and gameplay

1. Take the centre and an axis point from the **same pose, entity, pass and display frame**. Normalize `axisPoint - centre`. Use a transformed transverse axis projected perpendicular to that normal to preserve roll. Handle coincident points and parallel axes without producing NaNs. Two points alone leave roll ambiguous.
2. Work in one coordinate space. Remove camera or root transforms exactly once. Avoid extracting a world rotation from a matrix still containing a view transform. Distinguish shadow and main passes. An identity-camera preview can hide a bad transform.
3. For a rigid attachment, use the interpolated render origin plus render offset and animated socket, with one persistent handle. Use `setPose` for translation, rotation and scale. `moveTo` updates position only. `trackRenderSamples` changes emission when samples stop. It cannot invent missing sub-tick motion. Check culling when a beam remains visible off-screen. Keep gameplay authority on the server.
4. For a ray, a second socket gives **direction**. Trace to the nearest eligible block collision or entity within the ability and loaded-world bounds. Derive beam end, mesh stretch and strands from the same result. A tether has a genuine second endpoint. A miss or entity hit must not generate a floor splash. If the design requires floor contact, check the hit face, relocate or clear the contact immediately and release handles on interruption or world change.

## Review

From the skill directory:

```sh
python scripts/review_lumenfx_orientation.py --role portal
python scripts/review_lumenfx_orientation.py path/to/effect.json
python scripts/review_lumenfx_orientation.py path/to/effect.json --emitter crown --role attached
```

Use `accent`, `attached`, `world`, `portal`, `ground`, `projectile`, `beam` or `trail`. A role applies to one selected emitter. Omit it for a neutral inventory. The review reads JSON only. It cannot certify geometry, runtime poses or collision. Run schema and budget checks separately.

When visual checks are authorized, compare the same seed and phase from front, side, back and above. Freeze the actor and orbit the camera, then fix the camera and translate, pitch and roll the actor. Compare pose timestamps between ticks, including at least one moving frame. Inspect anticipation, peak and release in daylight and darkness. For targeted attacks include actual target lock, an independent observer, near and far hits, a nearer obstruction, a miss and interruption. Compare main-pass output with and without active shaders. Record any checks left to the operator.

Source landmarks for the selected build: `UnityEmitterJson.renderer`, `UnityBillboardInstances.pack`, `UnityMeshInstances.pack`, `EffectMeshBuilder`, `niagara_mesh_transform.glsl`, `niagara_mesh_main.glsl` and `EffectHandle`. Check the loaded version before attributing an issue to a library.
