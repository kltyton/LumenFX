# glTF 2.0 → LumenFX

Run from the repository root with Python 3.10+, NumPy and Pillow. The converter uses the
[glTF 2.0 specification](https://registry.khronos.org/glTF/specs/2.0/glTF-2.0.html) and
the portable LFMesh v3 and light encoders in `tools/blender/lumenfx_blender/`.
Both `lfmesh.py` and `punctual.py` work without bpy. Inputs and dependencies stay on disk.

```sh
python -m tools.gltf model.glb hero-pack --id studio:hero --scene 0
python -m tools.gltf model.gltf pose-pack --id studio:pose --clip 0 --time 0.75
python -m tools.gltf model.glb rig-pack --id studio:hero --skin-node 0 --clip 0 --time 0.5
python -m tools.gltf model.glb poses-pack --id studio:hero --skin-node 0 --clip 0 --fps 12 --skin-playback poses
python -m tools.gltf model.glb loop-pack --id studio:loop --clip 0 --fps 12 --root-motion 1
python -m tools.gltf beacon.glb beacon-pack --id studio:beacon --clip 0 --fps 8 --spot-lights
python -m tools.gltf.sequence spray.json spray-pack --id studio:spray --gpu-mib 64
python -m tools.gltf prop.glb prop-pack --id studio:prop --blender /path/to/blender --material-mode studio
python -m unittest tools.gltf.test_gltf tools.gltf.test_timeline tools.gltf.test_pointers tools.gltf.test_pose_cache tools.gltf.test_codecs tools.gltf.test_studio_gpu tools.gltf.test_anisotropy -v
python -m unittest tools.gltf.test_gpu_batch tools.gltf.test_iridescence tools.gltf.test_dispersion -v
python -m unittest tools.gltf.test_sequence tools.gltf.test_spots tools.gltf.test_sun -v
```

Each command writes a **new** resource pack folder. Select the pack and use the effect
by the same identifier as any native LumenFX effect. Save stdout separately for the
JSON report with source material records, warnings, light tracks, preview cameras
(world position, forward, up, projection) and optional absolute root translations.
Root motion stays in the geometry. Camera tracks do not control the player's view.
All indices are zero based. Times are in seconds. glTF metres map to blocks, Y up.

* Read GLB, relative files inside the source directory, data URIs, strided, sparse,
  normalized and padded matrix accessors. No network resolution. Select a material
  variant with `--variant N`.
* Triangles, strips and fans are combined into named sections. Includes morph deltas,
  vertex color, multiple UV channels, base color UV transforms, quantized attributes
  and expanded EXT_mesh_gpu_instancing. Input PNG/JPEG/WebP textures become PNGs.
* Sample STEP, LINEAR (shortest arc quaternion interpolation) and CUBICSPLINE.
  Combine two clips with `--clip 0 --overlay 1 --mix 0.5 --mask 3 4`.
  For offline layers, subtree masks, time warping, fades and attached flashes, see
  [timeline and event examples](timeline.md).
  Poses reuse joint palettes across primitives, with up to 16 joint/weight sets.
  Without `--fps` only one pose is sampled. Otherwise a short loop uses an evenly
  spaced stepped mesh sequence, one timed burst per pose. This costs memory in
  proportion to vertex count times frame count. Playback depends on simulation
  cadence. The default effect bakes skinning and instancing offline.
  For liquid meshes, fracture or other snapshots with changing triangle indices,
  export a [variable-topology LFQ1 sequence](sequence.md).
* The default `--material-mode core` includes base tint, alpha modes, culling, sampler address/filter,
  constant emission with KHR_materials_emissive_strength and unlit color. Metalness
  and roughness populate material parameters. Core color rendering does not evaluate
  the full glTF BRDF. Secondary maps, textured emission, coat, volume, transmission,
  anisotropy and other advanced lobes need a custom shader. KHR_lights_punctual
  point lights become timed light emitters with approximate intensity.
  Use [`--spot-lights`](timeline.md#spot-lights) for unshadowed scene cones.
  Select a [Studio sun](#studio-sun) to light the exported meshes with a directional light.
* Unsupported required extensions fail before files are written. See
  [pose caches and animated properties](playback.md) for supported
  `KHR_animation_pointer` paths, including morph weights, materials, UV transforms,
  cameras and punctual lights. The importer does not execute arbitrary asset code.

## Dynamic GPU skinning for Java clients

Use `--skin-node N` for each skinned or instanced mesh node. The pack includes the usual
LFMesh effect plus `assets/studio/lumenfx/skins/hero/node_0.lfskin` in the
example above. The report lists these additional IDs under `skins`. The selected
time determines both the example pose and the initial morph weights. Animation
controllers may supply different joint matrices every frame. No rig framework
is required.

With `--fps`, add `--skin-playback poses` to export a matching bind LFMesh and
LFP1 joint clip for the [shared Java pose reader](playback.md#reuse-the-java-host).
Choose `compact` to keep only the first mesh preview when the host drives the
animation. Add `--morph-targets` to either cache mode to export an optional
[LFM1/2 weight track and shape planes](playback.md#animate-morph-targets) for the Java host.
With this flag, `--skin-node` can also select a mesh with shape keys but no skeleton.
For a selected EXT_mesh_gpu_instancing node, the converter writes
[local placements and custom attributes](playback.md#gpu-instance-placements).
Skinned and rigid groups work in all three playback modes. Animated
shape weights need `--morph-targets` and a pose cache.
For copies on the same clock, [batch deformation](playback.md#shared-animation-and-particle-emission)
shares the joint palette and supports per-copy tint on particle surfaces.
The standard JSON emitter plays the baked LFMesh samples.

The client API lives in `com.kltyton.lumenfx.client.render.gpu.skinning`.
Load the asset during resource preparation. Precompilation can run on a worker.

```java
var id = Identifier.fromNamespaceAndPath("studio", "hero/node_0");
var asset = GltfSkinAsset.load(resources, id);
GpuSkinning.precompile();
```

On the render thread, outside any render pass, call `GpuSkinning.supported()`.
On unsupported devices use the baked effect. Otherwise create the session and
instance once, then keep them across frames.

```java
var session = GpuSkinning.open();
var mesh = session.upload(asset, List.of(new GpuSkinning.Anchor(0, 0.25f, 0.25f)));
GpuSkinning.Surface firstPose = mesh.surface();
float[] worlds = asset.exampleWorldMatrices();
// In the animation loop, replace matrix j with the world transform of asset.jointNode(j).
worlds[12] += 0.25f;
GpuSkinning.Surface current = mesh.update(worlds);
var pointBuffer = mesh.attachments();
```

To make particles follow the animated mesh, use a ballistic sprite emitter.
Bind a matching triangle stream once and update the joint palette before drawing.

```java
var particles = asset.restSurface().withSkin(mesh);
handle.particleSurfaces(Map.of("surface",
    new ParticleSurface.Binding(particles, ParticleSurface.Motion.FOLLOW, 0)));
```

`surface` here is the emitter name in [the example pack](../../examples/gpu-physics-pack/README.md).
For textured samples, replace `asset.restSurface()` with your own `ParticleSurface`
in identical triangle and corner order.
The triangle count is checked, but the caller must ensure matching topology.
Rest-area weights stay fixed by default. Call
`mesh.setDynamicAreaSampling(true)` for [live redistribution](playback.md#live-area-sampling).
UVs and colors stay fixed in both modes. Supply matrices relative to the
emitter in this case. Remove the binding before closing its borrowed skin.
The [Blender extension](../blender/README.md) exports matching posed data and a
Java example for streaming or keeping a pose cache on the device.

Matrices are column-major in glTF scene coordinates, with one block per metre.
The GPU multiplies the supplied joint world transforms by the inverse binds.
An aligned external storage buffer with exactly `jointCount * 64` bytes is also
accepted by `update`. The producer must supply valid affine matrices. Place the
result in the Minecraft world once, avoiding a second mesh-node transform.

`current.vertices()` and `pointBuffer` are borrowed storage/vertex buffers with
32 bytes per element, a vec4 position followed by a vec4 normal. The unsigned
32-bit triangle list is in `current.indices()`. The optional attachment kernel
samples the deformed surface at triangle 0 with barycentric weights 0.25, 0.25,
0.5 in this example. A GPU emitter, trail or lighting integration can read
the result directly. Use `session.upload(asset)` to skip the attachment pass.
Consume the buffers before the next update. Close each instance when retired
and close the session before device teardown. Session closure also retires
all live instances through the host fence queue.

The built-in JSON mesh sequence continues to use LFMesh. The Java path exposes
dynamic geometry and attachment points separately. Standalone LFSK v1 freezes morphs at
the initial sample. LFM1 adds runtime position and normal deformation.
LFM2 includes authored tangents and their morph deltas. The host controls
UVs, materials, per-instance attribute semantics and animation playback.
The little-endian LFSK file begins with
`LFSK` and five uint32 fields (version 1, vertices, joints, influences, indices).
It contains joint node IDs, inverse bind mat4s, example world mat4s, 32-byte
vertices (float3 position, uint first weight, float3 normal, uint count),
8-byte joint/weight pairs and uint indices. Each vertex uses 1–64 nonzero
normalized influences. The file budget is 8,000,000 influences and 65,536 joints.

The standalone Java test in `tests/SkinningProbe.java` accepts the LFSK generated
from `test_gltf.fixture()` at clip 0, time 0.5, node 0 and a writable directory
for compiled shader binaries. Run with the LumenFX client classes, the DirectGL
adapter, LWJGL and its native libraries on the test classpath. This test reads
back GPU values in an isolated OpenGL context. It does not launch the game.

## Studio mesh shading

`--material-mode studio` creates a mesh-specific fragment shader with a fixed directional
light, independent of the world's weather. Adjust `--light-direction X Y Z` (surface
to light), `--ambient 0.2` and `--exposure 1`. The shader reads the mesh UV sets,
normal and vertex color. It samples base color, normal, occlusion, metallic/roughness
and emission maps, including per-map KHR_texture_transform. It supports up to 12
distinct texture indices and UV sets 0–7 per material. Material parameters Y, Z, W
are exposure, roughness and metalness.

Studio uses a GGX highlight with IOR, specular and a separate clearcoat layer. Sheen
is a view-dependent approximation. Ordinary transmission and volume default to alpha
and thickness attenuation. Clear glass can opt into a scene read. A dispersive volume
reads scene color automatically as described below. The preview lacks environment probes and path tracing.
An extension required by the source must have a supported conversion path
or import fails.

### Studio sun

Select a directional **node** in the chosen scene, using its glTF node index.
The following example uses node 7 and animation 0. It scales an authored
10,000 lux to a unit direct-light multiplier.

```shell
python -m tools.gltf daylight.glb daylight-pack --id studio:daylight --material-mode studio --studio-sun 7 --sun-scale 0.0001 --clip 0 --fps 12
```

This replaces the fixed Studio direction for lit meshes. Direct diffuse,
specular, coat and sheen use the lamp's sampled transform, linear RGB and
intensity. Ambient and emission stay independent of the source. Use
`--sun-scale` to adjust direct light per lux (default 1). The node can
inherit rotation or animate its light via KHR_animation_pointer. Identical
samples reuse a shader slot. See `lights["7"].sampled_states` in the report.

The generated materials affect these meshes only, without casting shadows
or changing the world's sun. Other directional lights stay in the report.
Compact skin playback keeps only the first preview material. For a moving
light on baked meshes, use ordinary frame export or `--skin-playback poses`.

### Thin films and dispersive glass

To tint a thin pane or refract the scene through a clear volume, use:

```shell
python -m tools.gltf window.glb window-pack --id studio:window --material-mode studio --scene-transmission
```

With `KHR_materials_transmission` above zero this uses one scene-color
sample per fragment. A thin surface tints the scene at the current pixel.
A volume offsets the lookup according to its thickness and IOR, then
applies attenuation color and distance. A zero transmission factor or
perfectly reflecting IOR of zero suppresses the capture request. The
optics use the view angle, so rotating the Studio sun leaves background
transmission unchanged. Rough refraction and multiple scattering are
outside this preview. Positive dispersion still takes the three-sample
path below.

[KHR_materials_iridescence](https://github.com/KhronosGroup/glTF/blob/main/extensions/2.0/Khronos/KHR_materials_iridescence/README.md)
controls the strength and optical thickness of a thin film over the base
highlight. Studio evaluates a two-interface Airy approximation in three
bands. Bandwidth attenuates interference as path length grows. Metallic
substrates use real indices inferred from base reflectance. This is a
preview approximation for conductors. Strength uses the red channel of the
factor texture. Thickness uses the green channel, in nanometres, with either
ordering of the range. With no thickness map the maximum applies. A zero
factor or zero thickness retains ordinary Studio shading.

[KHR_materials_dispersion](https://github.com/KhronosGroup/glTF/blob/main/extensions/2.0/Khronos/KHR_materials_dispersion/README.md)
works with `KHR_materials_transmission` and `KHR_materials_volume`. For
example, use transmission 1, thickness 0.15, IOR 1.5 and dispersion 0.4.
Increasing dispersion separates the red and blue refracted offsets while
keeping the central index fixed. A positive dispersion, thickness and
transmission with IOR above one produce a translucent material with
`scene_color` enabled and a shader in `assets/<namespace>/shaders/core/gltf/`.
Keep the generated shader alongside the effect. At runtime it imports the
library's scene color and view helpers, so each affected pixel can sample
the copied scene three times. Inactive layers avoid this capture request.

The refracted direction uses an approximate projection from screen
derivatives with a per-axis offset limit of 20% of the viewport. The effect
needs visible geometry behind the surface. It cannot reconstruct off-screen
objects or internal reflections. A shader compiled without the scene sampler
uses the alpha fallback. For animated inputs, use the [property tracks](playback.md#property-tracks).

### Brushed surfaces

Use [KHR_materials_anisotropy](https://github.com/KhronosGroup/glTF/blob/main/extensions/2.0/Khronos/KHR_materials_anisotropy/README.md)
with Studio for a directional base highlight. For example, set `anisotropyStrength`
to 0.85 and `anisotropyRotation` to 0.785398 for a 45° rotation from the tangent.
A linear `anisotropyTexture` controls direction in RG and scales strength with B.
The clearcoat retains its separate isotropic highlight. Strength zero uses the
ordinary Studio highlight. The core material mode does not evaluate this extension.

Supply `NORMAL` and `TANGENT` per primitive, preferably with the same UV set for
normal and direction maps. Without the authored basis, a base normal texture is
required. Its UV derivatives provide an approximate frame, which can differ
at UV seams. A material used with both basis types gets two shader variants.
Unlit and specular-glossiness combinations are rejected. The converter also
samples strength, rotation and texture transform tracks at the selected times.

## Optional local compression codecs

`--blender` takes the path to a trusted local Blender executable. For compressed
payloads the converter starts one isolated background process with factory settings
and automatic scripts disabled. Only staged buffers and validated job descriptors
are passed to the worker. It uses the installed
[glTF-Blender-IO](https://github.com/KhronosGroup/glTF-Blender-IO) (Apache-2.0) codec
interfaces for [Draco](https://github.com/google/draco) (Apache-2.0, indexed triangles),
[meshoptimizer](https://github.com/zeux/meshoptimizer) (MIT, attributes and indices)
and [KTX-Software](https://github.com/KhronosGroup/KTX-Software) (2D BasisU/KTX2 to RGBA).
No Blender add-on, native decoder or third-party source is redistributed in the pack.
WebP decoding uses Pillow. This adapter targets Blender 5.3's bundled interfaces,
which may differ in other releases. The report identifies versions and decoded counts.

Without the executable, optional compressed extensions use core fallback data.
`--prefer-core` selects fallback even with Blender configured, while mandatory
extensions still decode. Unsupported meshopt filter combinations, including COLOR,
fail explicitly. The optional integration test runs when the `LUMENFX_BLENDER`
environment variable points to Blender. It generates a two-color UV cube and
checks geometry, texture orientation and asset IDs across five encodings.
The optional ModernGL test checks alpha discard, transparency, finite output and
exposure on a standalone OpenGL context with simulated vertex inputs.

Limits include 256 MiB for buffers and decoded accessors combined, 32 megapixels of
decoded images, 500,000 vertices and 3,000,000 indices per pose, 256 MiB of LFMesh
payloads, 256 combined mesh and light emitters. Lower the sampling rate or split
long clips before import. The tests synthesize their own assets locally.

## 导出可编辑的精灵材质图

从仓库根目录选择一个从零开始的材质编号。指定一个尚不存在的工程目录，父目录须存在。

```sh
python -m tools.gltf.graph model.glb alloy --material 0 --id demo:alloy
node tools/graph/cli.mjs bundle-local alloy/surface.lfxgraph alloy.zip
```

也可输入 `.gltf`。在[外部图工具](../graph/README.md)打开 `surface.lfxgraph`，调节灯光、法线和粗糙度。工程中的 `assets` 保存 PNG，`report.json` 列出节点数、纹理、采样开销与近似项。需要原网格、切线、透射、清漆或薄膜时使用 Studio 网格导出。

遵循 [glTF 2.0](https://registry.khronos.org/glTF/specs/2.0/glTF-2.0.html) 和 [KHR_texture_transform](https://github.com/KhronosGroup/glTF/tree/main/extensions/2.0/Khronos/KHR_texture_transform)。基础色与自发光按 sRGB 解码，透明度及数据贴图保留线性值。粗糙度取 G，金属度取 B，环境遮蔽取 R 并只影响环境分量。支持法线强度、发光强度、无光照、UV0/UV1 和逐纹理变换。宿主需提供对应 UV。精灵使用面向相机的切线基与可编辑的预览光，MASK 转二值透明度，不写入网格深度。

纹理节点只用零级和放大滤镜。`wrapS` 与 `wrapT` 可独立选择重复、钳制或镜像。导出时 `wrap` 控制横轴，纵轴不同时另写 `wrap_y`。超出 16 槽、32 次纹理读取或 PNG 总计 32 MiB 时拒绝输出。遇到不支持的材质扩展应先烘焙或改用 Studio。
