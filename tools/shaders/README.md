# Runtime GPU checks

Run from the repository root with Python, NumPy, ModernGL, a working native context provider and an OpenGL 4.3 compute device. Assertions must be enabled. The scripts read the GLSL string constants directly from the Java sources.

```sh
python -B tools/shaders/test_json_physics.py
python -B tools/shaders/test_json_mesh.py
python -B tools/shaders/test_json_medium.py
python -B tools/shaders/test_skin_contacts.py
python -B tools/shaders/test_json_pipeline.py
python -B tools/shaders/test_json_stability.py
python -B tools/shaders/test_json_events.py
python -B tools/shaders/test_json_lattice.py
```

The first command tests numerical cases and reports 40 fenced host-to-device batches for each flock size. `test_json_pipeline.py` checks state reset, active ranges, indirect command boundaries and a framebuffer using a small test draw program. `test_json_stability.py` runs the production simulation and solver with varying time steps for 600 frames per case. It also probes iteration sensitivity at the kernel level. Normal Java scheduling uses one force sweep for boids and liquid.

The event probe tests birth and death, impact thresholds, fan-out, queue saturation and full pools. The lattice probe compares bending and volume to small numerical references, including inactive cells, rigid transforms, endpoint pins and self-contact.

For SPIR-V, compile `ValidateJsonKernels.java` and `SkinProbePrograms.java` together against the built 26.2 or 26.3 client classpath including Shaderc and LWJGL natives. Run `com.kltyton.lumenfx.client.render.gpu.json.ValidateJsonKernels` with an output directory. Check each `.gl.spv` with `spirv-val --target-env opengl4.5` and each `.vk.spv` with `spirv-val --target-env vulkan1.2`. Use the separate skinning and lighting checks for those pipelines.

The probes create no game assets. An offscreen numerical result cannot establish game frame time, shader-pack compatibility or visual quality.

## Offline SDK generation

`ValidateJsonKernels` also emits `runtime-catalog.json` and `runtime-api.md`. Run against a single target's built classpath, in a new output directory for that target. The catalog reads the selected public Java API, enum values, physics presets, and the actual compute programs' group sizes and bindings. It does not start the game. Keep generated files alongside the matching build metadata, outside the runtime pack.

Format 1 contains `solvers` (resource keys to kernel IDs), `triggers`, `fields`, `volumes`, `motion`, `sampling`, `policies`, `parameter_components_storage` (component count followed by storage code), `array_parameters`, `slots_windows_routes`, `scratch_bytes` per solver slot, `programs` and `api`. Each binding includes its access, Vulkan set and binding, and OpenGL index. The catalog documents internal compute metadata for diagnostics. Only public authoring methods should be used by mods. Pair this with the [physics parameter schema](../../skills/lumenfx-vfx/references/gpu-physics.schema.json) and [graph registry](../graph/README.md) for authoring.

## Cross-backend numerical probe

Build the trusted local kernel output described above into `OUT`. The optional Python Vulkan binding (`vulkan==1.3.275.1` and CFFI), NumPy, ModernGL and a Vulkan 1.2 device with a host-visible coherent memory type are required. Select a second adapter only if the Vulkan loader enumerates one. OpenGL uses the default device selected by the context provider.

```sh
python -B tools/shaders/test_backend_parity.py OUT --adapter 0
python -B tools/shaders/test_backend_parity.py OUT --adapter 1
```

The probe uses the exported descriptor layouts and SPIR-V. It checks both indirect sprite commands, pool offsets and guards, Vulkan event invariants and 12 solver cases spanning all 11 modes. It creates the ribbon pipeline without dispatching it. Particle words 12–15 have type-specific packing. Compare integer fields exactly, floating-point state with relative tolerance 2e-5 and absolute tolerance 2e-6, and nonnegative packed grid halves within one representable value. Repeated grid sweeps exercise heat and fuel feedback. A passed sample does not imply deterministic atomic order or equivalent rendering. The host waits for each completion to inspect buffers. Do not use this probe for timing or as evidence of a Minecraft frame.

## Baked vector field

From the repository root, compile the unchanged [whorl graph](../graph/examples/whorl.lfxgraph) to a new archive. Run the first probe with the OpenGL environment above. For Vulkan, use your local compiled kernel directory and a device index from your own machine.

```sh
node tools/graph/cli.mjs bundle tools/graph/examples/whorl.lfxgraph whorl.zip
python -B tools/shaders/test_graph_field.py whorl.zip
python -B tools/shaders/test_graph_field.py whorl.zip --compiled OUT --adapter 0
```

The probe decodes the exported half-float grid, binds it at a nonzero offset and checks position and velocity after one `SimStep`. Seven queries cover centre, handedness, eight-cell interpolation, X wrapping and Y clamping. X wrapping is enabled by the probe for the boundary check. The test uses a standalone device and explicit emitter data. The Java resource loader and the game require separate checks.

## Morph deformation probes

Use the directory with the emitted `lfm1_blend` and `lfm1_normals` programs.
Run `python tools/shaders/test_morph_compute.py path/to/catalog --adapter 0`
with the Vulkan probe dependencies. The probe checks positions, explicit and
computed normals, untouched skin indices and weights metadata, and partial
workgroups against NumPy. Select another adapter by index.

For desktop GL, call `tools.gltf.test_morph.export` with a fresh temporary
directory as a `pathlib.Path`. To exercise a shape-only mesh animated by its
parent, pass `rigid=True` and a separate directory. Compile [MorphProbe](../gltf/tests/MorphProbe.java)
with the client classes, the direct GL backend, LWJGL and the external
[pose reader](../blender/examples/BlenderPoseClip.java). Pass the resulting
`pack` directory to the probe. Its readbacks are confined to the test process.

### Shared-vertex stress case

Create a fresh fixture from the repository root with `python -B -m tools.gltf.dense_probe DENSE`.
Compile [DenseMorphProbe](../gltf/tests/DenseMorphProbe.java) alongside `MorphProbe`
using the same classpath. Run its main class with `DENSE` as its sole argument.
It creates two new files, `surface.bin` and `elapsed.ns`. Allow space for a
32 MB GLB, the converted pack and the output files.

```sh
python -B -m tools.gltf.dense_probe DENSE --verify
python -B -m tools.gltf.dense_probe DENSE --compiled OUT --adapter 0
```

The 201 × 201 grid has 80,000 indexed triangles and 64 different targets.
The desktop GL device timer covers 256 surface updates after 32 warmups.
It excludes construction, drawing and the final readback. Verification uses the
last weight vector, with area-weighted normals calculated independently in NumPy.
The optional Vulkan check also compares this final state to GL, including boundary
vertices and the partial final workgroup. It checks that the influence offset and
count survive both kernels. The Vulkan probe waits for completion at each stage
and does not measure timings.

With the same fixture and classpath, run [SharedMorphProbe](../gltf/tests/SharedMorphProbe.java)
with `DENSE` as the only argument. It updates 16 simultaneous poses, reads back
a known vertex from each, checks rejected uploads, drains the deletion queue
while a survivor is active, and checks separate sessions and clip reloads.

[MorphResidencyProbe](../gltf/tests/MorphResidencyProbe.java) accepts `DENSE` and
a count from 2 to 16. Observe the Java process using device memory counters.
The probe pauses for 3.2 seconds after each device wait and prints Unix
millisecond timestamps for each interval. `empty` precedes allocation,
`first` holds one pose, `all` holds the full set, `last` retains just the last
pose, and `closed` follows session teardown. Allow enough memory when comparing
with a runtime that uploads separate copies. Use the same fixture, device and
probe in a fresh process for each variant. This test does not measure frame time.

### Compute graph replay

Build a trusted local [compute graph](../graph/README.md#二维和三维邻域) with the graph CLI and `ValidateMaterial`. Use its `-vk.spv` output after validation and the OpenGL LFKC file from `CheckKernel`. Use the same saved graph, options and output name throughout. From the repository root, with the Vulkan probe dependencies described above, run

```sh
node tools/graph/cli.mjs compare-cache tools/graph/examples/diffusion.lfxgraph diffusion.lfkc
python -B tools/shaders/test_graph_kernel.py diffusion.lfxkernel diffusion-build/diffusion-vk.spv diffusion.lfkc --adapter 0 --atol 0.00002
```

The first command compares OpenGL to the CPU reference. The second dispatches the Vulkan kernel from the same initial pulse and checks every component after each frame against OpenGL. Specify a tolerance appropriate to your graph. The recording binds the OpenGL source digest and dimensions. Supply the matching locally compiled Vulkan binary yourself. Readback waits for each dispatch and measures numerical agreement only.

### Frame diagnostics

`python tools/shaders/frame_gaps.py sample.ns --ms 16` reads the neighboring `sample.trace.tsv`. One positive frame-head delta per line and a continuous `GpuPhysicsTrace` are required. The optional `sample.cpu.tsv` has tab-separated `start_ns`, `duration_ns`, `cpu_ns` columns. Record the monotonic and current-thread CPU counters on the render thread at each frame head. A CPU value of −1 means unavailable. Windows CPU counters can be coarse. Without timestamps the tool requires a unique alignment over every interval.

For a JFR from the same process, emit `lfx.FrameAnchor` events on that thread just outside the sample interval, with a long `nanos` from `System.nanoTime()` and string `name` equal to `scene/start` or `scene/end`. Use unique scene IDs per recording. Run `java tools/shaders/FrameEvents.java client.jfr scene sample.cpu.tsv 16`. It rejects missing anchors, clock drift above one millisecond and discontinuities. Inspect thread wait events, execution samples and GC pauses overlapping each long interval. Events can overlap each other. Thresholds may suppress events, and samples do not measure duration. Command recording includes scheduling delays and driver waits. Neither it nor a frame delta measures GPU execution time.

#### Optional OpenGL queue timestamps

For a development host submitting **immediate** GL commands, compile `GpuIntervals.java` alongside the harness with LWJGL core and OpenGL on the classpath. The optional `GpuIntervalsProbe` also needs GLFW and matching natives. Its hidden context tests ring wrap, overflow and disposal. Keep the tools out of the mod jar.

Create a ring on the owning GL thread with the final context current. Provide an increasing positive sequence matching `GpuPhysicsTrace`. Place the host trace inside the same measured range.

```java
ring.poll(8, ready::add);
boolean measured = ring.begin(sequence);
try {
    submitImmediateCommands();
} finally {
    if (measured) ring.end();
}
```

Poll in later frames without waiting. Outside the measured work, save `GpuIntervals.HEADER` and each `Range.row()` to `sample.gpu.tsv`. Record dropped, invalid and still-pending counts before closing on that thread. A full ring skips timing only. The analyzer checks host brackets and IDs, returning `null` for a missing interval. The two bounding columns use host nanoseconds. Only `gpu_ns` is a GPU timestamp difference. Queue starvation and preemption may extend it. Do not add or subtract it from CPU time. For deferred commands, mark the executing backend rather than the recording call. Vulkan needs its own timestamp queries.

## Cloth vertex to face contact

Run `python tools/shaders/test_cloth_contacts.py` with a standalone GL 4.3 context or add `--vulkan DIR DEVICE` with the Physics program from ValidateJsonKernels. Use `--only back sibling` for a targeted retry. Positions and velocities are checked independently for both triangle halves, a moving face, a shared diagonal, torn or missing corners, a collapsed triangle, earlier box contact, initial overlap, a distant workgroup and the original point mode.

The fabric mode reuses the spatial hash and previous positions. Each candidate face has one owner within the search footprint. Incident and one-ring neighbors are excluded. The solver moves the swept point and does not distribute an impulse to the three face vertices. Large stretches, motion outside the capped search and exhausted neighbor budgets can miss contacts.

## Ordered OpenGL compute checks

Run `BufferSequenceProbe.java` and `JsonReloadProbe.java` as separate JVM processes on the development classpath with LWJGL natives. Both create a hidden OpenGL 4.6 context and install a process-local test backend. The first verifies dependent writes, an additional sparse storage binding, exception cleanup and restoration of generic and indexed host buffers. The second expects a JSON effect with a GPU cloth surface. It retires one resource generation before installation, links the new generation on the GL owner and rejects duplicate compilation. Neither probe ships in the mod.

The cloth contact suite also covers a stretched face without nearby corners, an inactive strip leader, a partial final strip and a large lattice using the hash path. For solver cost comparisons select the same emitter count and dispatch count. Repeated renders between ticks are cheaper and should be reported separately.
