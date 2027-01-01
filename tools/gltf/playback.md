# GPU pose caches and animated glTF properties

The [offline converter](README.md) uses the same sampled pose for the GPU
joint cache, LFMesh sequence, root motion, lights and camera report. Keep
the input files and [layer timeline](timeline.md) outside the game.

## Choose a playback path

These examples assume clip 0 animates skinned mesh node 0. Pass additional
`--skin-node` arguments for other skinned nodes. Each output folder must be new.

```sh
python -m tools.gltf rig.glb rig-preview --id demo:arm --clip 0 --fps 12 --skin-node 0 --skin-playback poses
python -m tools.gltf rig.glb rig-compact --id demo:arm --clip 0 --fps 12 --skin-node 0 --skin-playback compact
python -m unittest tools.gltf.test_pose_cache tools.gltf.test_pointers -v
```

| Mode | Standard JSON effect with `--fps` | Extra resources for each selected skin |
| --- | --- | --- |
| `single` (default) | Full stepped LFMesh animation | LFSK with the starting pose |
| `poses` | Full stepped LFMesh animation | LFSK, bind LFMesh and LFP1 joint cache |
| `compact` | First mesh sample only, with timed lights and flash events | Same as `poses` |

Use `poses` when the pack must also play on a client without a custom host.
Use `compact` when a mod will drive the skeleton and can supply its own draw or
particle binding. The compact preview holds every object and material at the
first sample. Both cache modes require a nonempty animation, `--fps` and a
selected skin. LFSK fixes morph weights to the starting sample. The report
flags changes under `skins["demo:arm/node_0"].playback.animated_morphs`.
The full stepped mesh sequence includes sampled morphs.

## Reuse the Java host

Read these files from `assets/demo/lumenfx/` for the example above.

* `skins/arm/node_0.lfskin` contains the bind geometry, weights and initial pose.
* `meshes/arm/node_0.lfmesh` contains matching bind triangles, UVs and vertex colors.
* `skins/arm/node_0.lfpose` contains scene-space joint matrices in skin order.

The [BlenderPoseClip example](../blender/examples/BlenderPoseClip.java) works
with both converters. Include the example in your client integration. During
resource preparation, bound the two byte arrays, open the cache stream, call
`BlenderPoseClip.read(stream, skinBytes, bindMeshBytes)` and close the stream.
This checks both asset digests, the joint count and the initial pose.

On the render thread, check `GpuSkinning.supported()`, open a session and
create one instance per animated object with `session.upload(clip.asset())`.
Choose one update path outside render passes.

* Stream the sampled matrices with `clip.update(instance, seconds)`.
* For repeated playback, retain the result of `clip.upload()` and call
  `resident.update(instance, seconds)`. Share the resident buffer among
  instances of the same asset. Use streaming if the aligned cache exceeds
  device storage limits.

Both methods return a borrowed `GpuSkinning.Surface`. Consume it before the
next update. Apply the effect's world placement once. The sample clock is
relative to the trimmed start and holds at either end. For a loop use
`elapsedSeconds % clip.durationSeconds()` with nonnegative elapsed time.
Close the resident buffer, instances and session on the render thread before
resource or device teardown. The built-in mesh emitter uses the LFMesh preview.
It does not read joint clips automatically.

The converter divides the trimmed duration equally over
`ceil(duration * fps)` samples, excluding the end. LFP1 stores up to 256
samples and 64 MiB of joint matrices per clip. The report records the actual
step, duration, joint node IDs and payload size. Compare `frames` with
`mesh_frames` to check whether the full fallback sequence was generated.

## Animate morph targets

```sh
python -m tools.gltf rig.glb rig-shapes --id demo:arm --clip 0 --fps 12 --skin-node 0 --skin-playback compact --morph-targets
```

Use `poses` for the full LFMesh fallback. For each selected mesh with shape
keys, the exporter also writes `skins/arm/node_0.lfmorph` in the example
namespace. Check `playback.morph` in the skin report. Skinned nodes without
targets have no companion.

With `--morph-targets`, `--skin-node` also accepts an unskinned mesh with
shape keys. Its report includes `"binding": "rigid_node"`. Each vertex has
one full influence from the selected node, with an identity inverse bind.
Its animated world matrix already includes all parents. Apply no additional
node transform. Instanced meshes can also use the placement table below
without shape keys or a skeleton.

Read the companion on a worker after opening the matching LFP1 clip. Supply
the skin ID `demo:arm/node_0` to `GltfMorphAsset.load(resources, id, clip.asset())`
or close your own input stream after `GltfMorphAsset.read(input, clip.asset())`.
Call `GpuSkinning.precompileMorph()` during preparation. Keep one instance per
independently animated object. The following calls run on the render thread
outside a render pass.

```java
// Once, using the open session and the companion from resource preparation
var instance = session.uploadMorphed(morph, List.of());

// Each frame, using the same time in seconds relative to the trimmed start
instance.sampleMorph(seconds);
var surface = clip.update(instance, seconds);
```

With a resident joint cache use `resident.update(instance, seconds)` instead.
Both tracks hold a sample until the next one and clamp at the ends. To drive
a shape from code, call `instance.setMorphWeights(weights)` with one finite
float per target, then call `instance.surface()` to reuse the last joint palette
or update the joints as usual. Weights are absolute, can be negative and
must have magnitude at most 1,000,000. Unchanged weights skip the shape passes.
Positions and normals change before skinning. Attachments, a surface bound by
`restSurface().withSkin(instance)` and swept collision proxies can consume the
same result. Retain separate instances for two simultaneous poses. Buffers are
borrowed until the next update or close.

Within one open `GpuSkinning` session, pass the **same** `GltfMorphAsset`
object to each `uploadMorphed` call. Instances share the immutable target
planes and normal adjacency. All weights, writable vertices, world matrices,
palettes, attachment points and output surfaces remain independent. Reopening
the file creates a different object, even at the same path. There is no
path-based cache across resource reloads, sessions or devices.

```java
try (var previous = session.uploadMorphed(morph, List.of());
     var current = session.uploadMorphed(morph, List.of())) {
    previous.sampleMorph(previousSeconds);
    current.sampleMorph(seconds);
    var before = previous.surface();
    var after = current.surface();
    var usage = session.morphStorage();
    // Consume both surfaces here, before changing either pose.
}
```

`morphStorage()` reports active clip and instance counts, the shared allocation
and the bytes avoided compared to separate copies. Query it on demand on the
render thread. The last close drops the reference and queues destruction
behind a GPU fence. These logical counts exclude pending frees and per-instance
allocations. Use the [pack report](../assetkit/README.md) for sizing.

### GPU instance placements

For each selected node using
[EXT_mesh_gpu_instancing](https://github.com/KhronosGroup/glTF/blob/main/extensions/2.0/Vendor/EXT_mesh_gpu_instancing/README.md),
the converter writes `.lfinstances` even without a pose cache. The preview
expands each copy once. The host selects visible copies in accessor order
and can evaluate a contiguous group in one vertex dispatch. Draw batching
and culling remain host decisions. No extra copy is placed at the origin.

The extension places instances in object space. The
[core skin rules](https://github.com/KhronosGroup/glTF/blob/main/specification/2.0/Specification.adoc#instantiation-skinned)
ignore the skinned mesh node's transform. The extension does not specify a
separate skeleton placement model. LumenFX composes the two by applying
`localInstance` to morphed bind coordinates **before** skinning. Each
joint contributes `weight × jointWorld × inverseBind × localInstance × vertex`.
For rigid nodes the matrix is `nodeWorld × localInstance`. If your authoring
tool places whole posed characters in world space, export independent
skeletons or place the final surface in the host instead.

```java
// Resource worker. Use the same skin object for all companions.
var skin = clip.asset();
var batch = GltfInstanceAsset.load(resources, id, skin);
var morph = GltfMorphAsset.load(resources, id, skin); // only with a .lfmorph
var ids = batch.attributes().get("_ID");
GpuSkinning.precompilePlacement();
GpuSkinning.precompileMorph();

// Render thread. Pass null for morph when there are no shape keys.
var actor = session.uploadPlaced(batch, placementIndex, morph, List.of());
if (ids != null) {
    double objectId = ids.value(placementIndex, 0);
    // Bind the ID to your application here.
}
// Per frame, use the original clip or its original resident buffer.
actor.sampleMorph(seconds); // omit without morph
var current = clip.update(actor, seconds);
if (morph.hasTangents()) {
    var tangentBuffer = actor.tangents();
    // Bind as a separate vec4 vertex stream or a storage buffer.
}
```

With no pose clip use `GltfSkinAsset.load(resources, id)` and
`actor.surface()` for the initial pose, then `actor.update(jointWorlds)`.
Keep the actor until retirement, then close it on the render thread.
The immutable placement costs 64 GPU bytes per actor. A reflected placement
reverses winding. The LFMesh preview flips triangle indices. GPU consumers
keep the original corner order for anchors, so triangle draws must adjust
culling. Local transforms can be inspected with `batch.transform(index)`.

The runtime accepts both LFI1 (legacy rigid clip) and LFI2 (skeletal or
rigid GPU placement). A rigid mesh uses one synthetic joint. Both contain a
four-byte ASCII tag, a little-endian uint32 count from 1 through 4,096, the
32-byte SHA-256 of the matching LFSK, then a local column-major float32
mat4 for each placement. LFI2 does not require an LFP1 or a morph track.
The legacy rigid pose helper below only accepts LFI1.

#### Shared animation and particle emission

Use `uploadBatch` for copies sharing joint matrices and morph weights.
Pass the original node clip, with no placement baked into it. The session
expands triangle indices once on the GPU. Per update it builds one palette,
blends changed shape weights once, reconstructs missing normals when needed,
then evaluates all copies in one deformation dispatch. The optional anchor
pass uses triangle numbers within the group, in copy-major order.

```java
// On a worker, using the same batch, skin and optional morph as above.
int count = batch.batchLimit(true);
if (count == 0) throw new IllegalArgumentException("Simplify the emitter mesh");
var rest = batch.particleSurface(0, count, bindMesh, "_COLOR");
GpuSkinning.precompileBatch(morph != null && morph.hasTangents());
GpuSkinning.precompileDynamicArea();

// Render thread, outside a render pass. Keep the actor across frames.
var group = session.uploadBatch(batch, 0, count, morph, List.of());
group.setDynamicAreaSampling(true);
var particles = rest.withSkin(group);
handle.particleSurfaces(Map.of("surface",
    new ParticleSurface.Binding(particles, ParticleSurface.Motion.FOLLOW, 0)));

// Per frame, before the effect reads the surface.
if (morph != null) group.sampleMorph(seconds);
var posed = clip.update(group, seconds);
```

The optional `bindMesh` is a `StaticMeshGeometry` for the matching bind
LFMesh. It supplies UV0 and vertex color after a corner-order check. Pass
`null` for zero UV and white. The optional tint column multiplies that
color by unit RGB or RGBA lanes per copy. Pass `null` to ignore attributes.
Use the same range for the rest stream and the actor. Rest triangles must
have nonzero area after local placement. Release the binding before closing
the group. For stable attachment during stretching, leave live area sampling off.

The snippet binds the first group. Repeat for further ranges with their own
bindings. Split at different animation clocks and winding changes for culled
draws. `batchLimit(false)` allows at most 500,000 output vertices and 3,000,000
output indices per group. `batchLimit(true)` additionally enforces the
16,384-triangle particle limit. The report under
`rigs[id].lfinstances.merged` estimates these partitions, logical GPU bytes
and optional area scratch. Anchors, resident pose caches, driver padding
and host draw resources are additional. Device limits can require smaller groups.

Run `python -m unittest tools.gltf.test_gpu_batch` for generated fixtures.
Call `tools.gltf.test_gpu_batch.export(folder)` in an empty working directory
and pass its `pack` path to [BatchProbe](tests/BatchProbe.java) with the same
desktop GL classpath as the rigid probe. Readback is confined to the test.

#### Custom attributes

An optional `.lfattributes` stores up to 64 application-defined columns.
The loader checks that the companion references the exact placement bytes.
Use `batch.attributes()` for named columns, `shape()`, `componentType()`
and `normalized()` for the glTF types, `value(index, lane)` for decoded
values and `data()` for a direct read-only buffer. The host assigns meaning
to names such as `_ID` and `_COLOR`. The converter does not silently tint
materials. Unsigned 32-bit identifiers remain exact.

LFA1 uses little-endian, unpadded records. Its header contains ASCII
`LFA1`, uint32 placement count, uint32 channel count and SHA-256 of the LFI
file. Each channel has uint16 ASCII name length, uint8 shape (1–7 for
SCALAR, VEC2, VEC3, VEC4, MAT2, MAT3, MAT4), uint8 normalized flag, uint32
glTF componentType, the name matching `_[A-Za-z0-9_]{1,127}`, then one
tightly packed row per placement. Matrices are column-major. Floats and
normalized inputs use float32 lanes. Other inputs use int32 or uint32
according to their original signedness. Use scalar indexing in SSBOs to
avoid implicit padding of vec3 and matrix columns.

### Rigid instance placements

With `--morph-targets`, a selected, unskinned shape mesh using
[EXT_mesh_gpu_instancing](https://github.com/KhronosGroup/glTF/blob/main/extensions/2.0/Vendor/EXT_mesh_gpu_instancing/README.md)
also exports `node_0.lfinstances` alongside the example clips. Read
`playback.instances` for the count and byte size. In the standard mesh
preview the converter expands the instances per frame. In a Java host,
keep one bind asset and one morph object. For each visible placement,
compose its sampled track once on a worker. Select the placement in
accessor order. Do not emit an extra copy at the node origin.

```java
// Worker, once. clip is the original BlenderPoseClip for this node.
var layout = clip.readPlacements(input);
var placed = layout.clip(placementIndex);

// Render thread, once, outside a render pass. Reuse the same morph object.
var actor = session.uploadMorphed(morph, List.of());
// Each frame
actor.sampleMorph(seconds);
var surface = placed.update(actor, seconds);
```

Close the input stream after reading. The host owns the actor and any
optional `placed.upload()` resident palette, and closes them before the
session. As with any pose clip, apply the first update before consuming
the placed surface. World matrices already include parent animation.
Reusing a placed track for a different index gives that copy the wrong
transform. Use `readPlacements` on the original clip, never on its result.
The host selects and culls copies and schedules deformation per actor.
This does not combine their draw calls. A mirrored placement reverses
winding. A host drawing triangles directly must account for that in culling.

LFI1 is little-endian. It contains the four bytes `LFI1`, a uint32 count
from 1 to 4,096, the 32-byte SHA-256 of the matching LFSK, and one
column-major local float32 affine matrix per copy. The pose reader composes
each as `nodeWorld × local` before playback. One copy costs 64 bytes per
pose sample plus Java object storage and optional GPU alignment. Startup
allocation depends on selected copies. The usual mesh preview budgets
still apply. Use the original clip with `uploadPlaced` or a precomposed
rigid track with `uploadMorphed`. Combining both applies the matrix twice.

For local verification, run `python -m unittest tools.gltf.test_instances
tools.assetkit.test_rig`. Generate a new fixture in an empty working folder
with `tools.gltf.test_instances.export(folder)`, then run
[PlacementProbe](tests/PlacementProbe.java) on its `pack` folder with
[MorphProbe](tests/MorphProbe.java) and the Java pose reader on the
26.2 desktop GL test classpath.

### LFM1 and LFM2 binary layouts

All fields are little-endian with no padding. The 56-byte header contains ASCII
`LFM1` or `LFM2`, three uint32 counts (vertices, targets, frames), float64 duration in
seconds and the 32 raw SHA-256 bytes of the matching LFSK. Next come frame-major
float32 weights, one byte per vertex (0 for authored normals, 1 to reconstruct)
and `targets + 1` planes in LFSK vertex order. Each plane stores a float32
position triple and normal triple per vertex. Plane zero is the original,
unweighted shape even when a clip starts with nonzero weights. The remaining
planes are deltas. The first plane may start at an unaligned byte offset.

If any primitive has an authored tangent, the converter chooses LFM2 and
appends a float32 tangent vec4 to each vertex of each plane. Its W lane is
the base sign (±1) or zero in delta planes. Mixed meshes use zero XYZ and
positive sign for missing base tangents. The deformation kernel accumulates
the deltas, transforms the direction by the blended linear part, removes the
normal component, normalizes and flips handedness on reflection. A missing
or collapsed direction uses a perpendicular fallback, not a UV reconstruction.
The borrowed `actor.tangents()` stream costs 16 bytes per vertex. The original
32-byte position/normal vertex ABI is unchanged. Use `morph.hasTangents()`
before requesting the stream.

Limits are 64 targets, 256 samples and 64 MiB for the planes together, subject
to device storage limits. When a primitive lacks normals, preparation builds a
triangle adjacency list with at most 4,096 incident corners per generated
vertex. A GPU pass gathers area-weighted normals after position deformation.
Both formats require fixed topology. For changing index buffers, vertex counts
or material sections, use [independent LFQ1 snapshots](sequence.md).

### Live area sampling

Use `actor.setDynamicAreaSampling(true)` before rendering a bound
`ParticleSurface`. Optional worker preparation uses
`GpuSkinning.precompileDynamicArea()`. The first GPU pass updates positions
and computes inclusive triangle areas in pages of 64. A second pass
normalizes the cumulative distribution across pages. The extra per-actor
scratch is `4 × (1 + ceil(triangles / 64))` bytes, retained until close.
The existing 16,384-triangle limit applies. Collapsed triangles receive
zero weight. If all areas vanish, the distribution becomes uniform by
triangle. The sampler still chooses a barycentric point, edge or vertex
according to the binding.

Changing the distribution can move a particle to another triangle even
with the same seed. Leave it off for persistent surface attachments or
use explicit `GpuSkinning.Anchor` points. Turning it off restores the
original sampling weights at the next full particle parameter upload.

## Property tracks

The [glTF object model](https://github.com/KhronosGroup/glTF/blob/main/specification/2.0/ObjectModel.adoc)
and [KHR_animation_pointer](https://github.com/KhronosGroup/glTF/blob/main/extensions/2.0/Khronos/KHR_animation_pointer/README.md)
define the available paths and sampler types. The converter accepts a typed
subset. An unsupported path in a sampled clip fails import.

| Pointer target | Output |
| --- | --- |
| Node translation, rotation, scale, weights or one `weights/K` | Geometry, with node masks applied. Matrix nodes support translation while keeping their linear transform. |
| Base color factor, metalness, roughness, opacity cutoff and emissive factor | Material slots and sampled mesh data. Rendering depends on the selected material mode. |
| Normal scale, occlusion strength, supported clearcoat, IOR, specular, sheen, anisotropy strength and rotation, transmission, volume and emission strength factors | Material records. Use `--material-mode studio` to evaluate the supported advanced shading terms. |
| Film strength, film IOR, minimum and maximum film thickness, dispersion | Studio thin-film interference and screen-space glass. The film IOR must be at least 1. Thickness and dispersion may be zero. |
| `KHR_texture_transform` offset, scale or rotation | UVs for the core base color map or Studio shader constants for supported maps. |
| Punctual light color, intensity and defined range | Point light emitters, optional [spot lights](timeline.md#spot-lights), a selected [Studio sun](README.md#studio-sun) and the scene report. |
| Spot inner and outer cone angles | Sampled light parameters and, with `--spot-lights`, scene light cones. |
| Perspective and orthographic projection fields | Sampled `parameters` in the camera report. The game camera stays under player control. |

For example, `/materials/0/pbrMetallicRoughness/baseColorFactor` uses a VEC4
output, while `/nodes/2/weights/0` uses a scalar. Avoid overlapping whole-array
and component channels in the same clip. Shared material, camera and light
properties change only on unmasked layers. All selected nodes referring to a
shared property receive that sample. A texture transform requires its
enclosing extension and an animated far plane requires a defined `zfar`.
See [the property table](pointers.py) for the precise paths and value domains.
Repeated material samples reuse a slot. Split clips that exceed the animated
material budget of 1,024 definitions.
