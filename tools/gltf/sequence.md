# Changing topology with LFQ1

Use a snapshot sequence when a simulation can add vertices, reconnect triangles,
split material sections or disappear between samples. Each snapshot has its own
index buffer and attributes. For a deforming mesh with a stable index buffer,
[joint and morph caches](playback.md) usually take less space.

## Bake from files

Save a manifest such as `spray.json` next to the local assets. A `.glb` or
`.gltf` frame accepts `scene`, `variant`, `clip` and `time` in seconds. A raw
LFMesh v3 snapshot from the Blender exporter already contains its pose.
All paths must resolve underneath the manifest folder.

```json
{
  "version": 1,
  "frames": [
    {"source": "start.glb", "duration": 0.10, "clip": 0, "time": 0.25},
    {"source": "breakup.lfmesh", "duration": 0.15},
    {"empty": true, "duration": 0.10},
    {"source": "breakup.lfmesh", "duration": 0.20}
  ]
}
```

```sh
python -m tools.gltf.sequence spray.json spray-pack --id studio:spray --gpu-mib 64
```

Use a **new** output directory. The glTF snapshots accept the regular
`--material-mode core|studio`, `--blender` and `--prefer-core` conversion
options. Each snapshot gets its own material names and texture paths.
LFMesh-only frames use opaque vertex color. The sequence omits scene lights
and cameras. The JSON report lists empty frames, unique meshes, section count,
mesh and GPU bytes and topology changes between adjacent keys. It compares
vertex counts and index streams, including transitions into or out of empty
frames. Identical geometry files share the same GPU allocation even when
their paths differ.

Load the generated pack and play `studio:spray` as an ordinary effect. This
route uses timed mesh emitters and follows simulation update cadence. Short
steps can be skipped. For a host-controlled clock use the Java API below.
Both routes are stepped. Neither assumes stable vertex or triangle identities
for interpolation, swept collision or attachment across a change of topology.

## Load and draw from a Java host

On a resource worker, load the sequence by its effect ID. A visible key
resolves to a mesh index. An empty key resolves to `-1`.

```java
var sequence = GltfMeshSequence.load(resources, Identifier.parse("studio:spray"));
int key = sequence.frameAt(seconds, true);
int index = sequence.meshIndex(key);
if (index >= 0) {
    var geometry = sequence.mesh(index);
    var source = sequence.particleSurface(index, slot -> true);
}
```

The raw mesh uses Y-up blocks. For particle emission, cache one surface per
distinct mesh and material filter. Each uses its own triangle areas and UVs.
The existing limit of 16,384 usable triangles per surface applies. If the
filter leaves no usable triangles, skip that source. Particle buffers are
separate from the resident geometry budget.

On the render thread, upload once outside a pass. Submit the encoder before
the first draw and keep the returned player until the resource is retired.

```java
var encoder = LumenGpu.getDevice().createCommandEncoder();
var player = sequence.upload(encoder, 64L << 20);
encoder.submit();
// In each draw, borrow the current StaticMeshBuffers.Chunk objects.
var sections = player.chunks(seconds, true);
// After the final draw, still on the render thread and before device replacement.
player.close();
```

The host supplies its pipeline and material bindings. The player exposes
section-local indexed draws, with a vertex texel buffer, 32-bit indices and
the matching layout uniform. Empty keys return an empty list. Seeking causes
no GPU upload or readback. Intervals include their start and exclude their
end. Looping wraps negative times, while non-looping clamps to the first or
last key. See [SequenceProbe](tests/SequenceProbe.java) for a complete indexed
draw and an area-sampling example using [the test fixture](test_sequence.py).

## Format and budgets

LFQ1 is a LumenFX runtime index. The source glTF documents remain unmodified.
For `studio:spray`, write `assets/studio/lumenfx/meshes/spray.lfsequence`
and place unique meshes in `assets/studio/lumenfx/meshes/spray/frame_000.lfmesh`,
`frame_001.lfmesh` and so on. All fields are little-endian.

| Record | Layout |
| --- | --- |
| Header | Four ASCII bytes `LFQ1`, then uint32 key count and uint32 unique mesh count |
| Once per unique mesh | Five uint32 fields for file bytes, vertex count, index count, stride in bytes and GPU bytes, followed by the 32-byte SHA-256 digest of the complete LFMesh |
| Once per key | Float64 cumulative exclusive end time in seconds and uint32 mesh index, with `0xffffffff` for an empty key |

Both the asset kit and the Java reader validate linked dimensions, digests,
section ranges, monotone time and GPU byte counts. The manifest is limited
to 1 MiB, 256 keys, 86,400 seconds and at least one nonempty frame. Each
mesh can use up to 64 MiB, 500,000 vertices, 3,000,000 indices and 4,096
sections. Unique meshes share an 8,192-section cap. The offline pack and
resident geometry each have a 256 MiB ceiling. Use `--gpu-mib` for a smaller
geometry budget.

For each section the resident estimate counts the distinct referenced vertices
times the uploaded stride, four bytes per index and 16 bytes of layout data.
It excludes textures, staging copies, reversed indices and driver overhead.
If a section would need more splits on the active device, upload fails before
allocation. Split the source sections or lower their resolution and rebake.
