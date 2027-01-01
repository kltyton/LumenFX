# AssetKit · local resource assembly

AssetKit combines native resource directories, exported ZIP packs and external particle graphs into one runtime resource pack. Use it after the DCC exporters. It consumes exported data and never opens an engine project. A folder input must contain `assets/`. Pass individual raw effect documents through `Project.add_effect` with their explicit namespace.

From the project root, use Python 3.10+ and, for graph inputs only, the Node version documented by [the compiler](../graph/README.md).

```sh
python -B -m tools.assetkit examples/gpu-physics-pack examples/gpu-lighting-pack tools/graph/examples/boids.lfxgraph --cache out/cache --report out/audit.json --metadata examples/gpu-physics-pack/pack.mcmeta --output out/lab.zip
python -B -m unittest tools.assetkit.test_project
```

Omit `--output` for analysis. The CLI uses the metadata file you supply and does not infer compatibility from directory names. `--stored` disables deflate. `--external mymod` declares another namespace provided by the installed environment. The report retains unresolved external paths so you can check the actual installed providers.

```python
from tools.assetkit import Project
project = Project("out/cache").include("examples/gpu-physics-pack")
report = project.inspect()
assert not report["errors"] and not report["missing"]
```

- Include [whorl](../graph/examples/whorl.lfxgraph) as a graph input to compile its particle effect and LFVF grid together. The cache entry covers both the JSON and the binary payload. Verify the referenced grid in the output archive before distributing the effect.
- Graph source and compiler content determine cache keys. A changed graph, compiler, or corrupt record forces recompilation. A compute-only graph requires an explicit host consumer.
- The assembler preserves declaration order, compares duplicate definitions by content, checks meshes, explicit texture references, shaders and vector fields, and records SHA-256 per asset. It runs the same native effect validator used by the authoring skill. It rejects conflicting definitions, unresolved local references and invalid documents before replacing an output archive.
- Effects are validated individually. Supply a scene for simultaneous native physics capacity estimates. Surface profiles, custom binary formats, implicit source-engine bindings and other companion assets are preserved but need their own loaders. Only ingest reviewed exports. The assembler has a 512 MiB and 32,768-entry limit and is intended for local, trusted work.
- The optional [CheckPack](CheckPack.java) probe loads the export with Minecraft's resource manager and the matching LumenFX parser. It checks native effects, referenced meshes and vector fields, registered fragment sources and local shader and texture paths. It does not render or certify platform compatibility.

## Check a pack without starting Minecraft

Compile the probe outside the mod with **one** resource adapter. Use a named client classpath for that target, including dependencies and the matching named LumenFX classes. For remapped targets use the development classes on the compiler and JVM classpath. The runtime JAR passed as the second argument is read as a resource archive.

|Minecraft|Adapter|
|---|---|
|1.20.1|[legacy](compat/legacy/PackRoots.java)|
|1.21.1, 26.1.2, 26.2|[primary](compat/primary/PackRoots.java)|
|26.3|[metadata](compat/metadata/PackRoots.java)|

```powershell
$adapter = "primary"
javac -proc:none -cp "$env:LFX_NAMED_CP" -d out/check tools/assetkit/CheckPack.java "tools/assetkit/compat/$adapter/PackRoots.java"
java -cp "out/check;$env:LFX_NAMED_CP" CheckPack out/lab.zip "$env:LFX_RUNTIME_JAR"
```

Use the same JDK as the target. The second argument can also be `common/src/main/resources` on hosts with directory support. Use a ZIP and a JAR with NeoForge 26.x to avoid the directory scanner's dependency on a running loader. The probe reads base resources, with the assembled pack taking priority. It does not evaluate conditional overlays. Verify the reported IDs and emitter counts against the input manifest. A missing dependency should identify the effect and its failing path.

## Format 1 report

`effects` maps each effect id to its dependencies, diagnostics and per-effect estimates. `resources` maps archive asset paths to content hashes. `errors` and `missing` block output. `external` lists declared dependencies, `bytes` counts uncompressed input assets, `cache_hits` counts reused graph results, and `pack_sha256` identifies a completed output. Reports, caches and authoring files stay outside the gameplay pack.

## Simultaneous physics and direct model input

```sh
python -B -m tools.assetkit examples/gpu-physics-pack --scene tools/assetkit/mixed.scene.json --report build/scene.json
python -B -m tools.assetkit examples/gpu-physics-pack --gltf lab:hero scene.glb --metadata examples/gpu-physics-pack/pack.mcmeta --output build/showcase.zip --report build/showcase.json
```

See [scene format 1](scene.schema.json) and [a mixed scenario](mixed.scene.json). One entry represents `count` simultaneous instances of an effect. All instances in that entry share `at` in block coordinates when supplied. Omit the anchor to get a range of possible world window counts. The compiler groups equal floored anchors, entity flags and radii. The static report counts declared capacities, including each event target, and assumes every selected emitter is eligible. Include still-live tails in your scenario. A definite overrun prevents replacing the archive. `depends_on_positions` allows a build and requires a placement check. `within` covers only the modeled physics limits. Neither CPU time, actual GPU occupancy, parameter and vertex storage, non-physics work nor the effects of other mods are predicted. To model `GpuPhysicsBudget.custom(4096, 4, 8, Map.of(Solver.BOIDS, 512))`, omit `quality` and use the following input. Overrides apply to the total across that solver. A zero override disables the solver and is reported as an overrun if requested. Limits in a report document the host settings assumed for planning. The tool never changes game settings.

```json
{
  "version": 1,
  "budget": {"slots": 4096, "world_windows": 4, "event_routes": 8, "solver_slots": {"boids": 512}},
  "instances": [{"effect": "lfx_lab:shoal", "count": 2}]
}
```

`--gltf` can be repeated. The CLI bakes a default pose with the [glTF exporter](../gltf/README.md). Use `Project().add_gltf("scene.glb", "lab:hero", clip=0, fps=24, skin_node=[2])` for explicit options. This requires the exporter dependencies and a valid source clip and skin. Temporary pack files are removed after import. The conversion reports go under `conversions` outside the game pack. glTF bakes always read the source and sidecars again. The graph compiler has a separate incremental cache.

The scene estimate counts `external_event_routes` inside `event_routes` and `return_routes` inside `vapor_routes`. With all declared pools admitted in one batch, `transfer_workgroups` covers two passes over all physics tiles for evaporation, or three if any grid also condenses. This estimate excludes the regular simulation steps. The single-dispatch limit still applies to `workgroups`.

## Checking a built runtime

Pass `--runtime-catalog out/runtime-catalog.json` to the CLI or call `check_catalog(path)` before constructing a project. Generate the catalog with [ValidateJsonKernels](../shaders/README.md). The check compares solver codes, triggers, memory stride, built-in admission limits and group sizes. It rejects missing programs, malformed bindings and duplicate Vulkan or OpenGL slots within a binding space. It checks planner assumptions and metadata consistency. It does not reflect SPIR-V or certify ABI compatibility of arbitrary shaders. The CLI records the original catalog hash in the report and excludes the catalog itself from the ZIP.

```sh
python -B -m tools.assetkit examples/gpu-physics-pack --runtime-catalog out/runtime-catalog.json --scene tools/assetkit/mixed.scene.json --report out/preflight.json
python -B -m unittest tools.assetkit.test_project tools.assetkit.test_scene tools.assetkit.test_catalog
```

## Recording submissions

The host can opt into `GpuPhysicsTrace.start(4096)`. Keep the capture open only for the interval of interest. Between render submissions call [ExportPhysicsTrace.finish](ExportPhysicsTrace.java) with the capture, a new file in an existing directory, and a host-owned I/O executor. Handle errors on the returned future. Closing the capture stops sampling before the writer starts. Neither the example nor the analyzer is a game dependency.

```sh
python -B -m tools.assetkit.trace --strict first.trace.tsv second.trace.tsv
```

For an interactive chart, open the [external submission viewer](../graph/README.md#实机调度记录). Each input describes one ring with at most 65,536 samples. The JSON report shows overwritten or missing sequence numbers, rejected submissions, truncated world windows, reduced birth rates, buffer accounting and host time distributions. An empty capture has no timing distribution. Strict mode returns 1 on missing samples, rejections, truncation or inconsistent accounting. Invalid input returns 2. Inspect startup and effect transitions too. A recording that begins after admission can miss a rejected effect.

`recordingNanos` includes world sampling. Do not add `worldScanNanos` again. These are CPU submission costs. Measure device time and process residency separately. `jsonBufferBytes` covers a subset of engine allocations and may include spare capacity held for reuse.

## Package animated skins

```python
from tools.assetkit import Project

project = Project().add_gltf("rig.glb", "demo:arm", clip=0, fps=12,
                             skin_node=[0], skin_playback="compact", morph_targets=True)
```

The `rigs` section of the validation report groups LFP1, LFM1 and LFI1 companions by
skin ID. Check `linked` and `dependencies` when referencing an external pack.
A local pose clip must match its LFSK and bind LFMesh digests. A shape track must
match its LFSK digest. The checker compares clocks when both tracks are present,
bounds payloads and rejects invalid weights, vertex values, normal flags, triangle indices and
more than 4,096 incident corners per generated normal.
External declarations cannot prove that the installed companion matches.
For a linked shape track, `rigs[id].lfmorph.gpu` reports the logical buffer
sizes and the largest single allocation. `instance_bytes` covers the first
instance without anchors. For N simultaneous poses using the same clip object
in one session, budget `shared_bytes + N * additional_instance_bytes` and add
`bytes_per_anchor` for each attachment across all poses. Count retained
collision poses. Budget each separately loaded clip or session as another
group. A clip without generated normals shares only its target planes. An external skin
with unknown topology reports `null`. This estimate excludes driver alignment,
CPU staging, optional resident clips, particle storage and render targets.
When a rigid node has a [placement table](../gltf/playback.md#rigid-instance-placements),
`lfinstances.all_morph_bytes` estimates all copies under the same assumptions.
`composed_pose_bytes` counts the unaligned CPU pose data if every placement is prepared.
`local_bytes` counts the static transforms. The checker validates the bind digest,
count, affine matrices and links to both animation tracks.
See [runtime playback](../gltf/playback.md#animate-morph-targets).
