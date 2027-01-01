# GPU simulation for resource authors

This guide describes the local development branch. See the [Chinese technical guide](GPU-Runtime-zh.md) for individual modules and the [physics lab](../../examples/gpu-physics-pack/README.md) for Java calls and asset ids.

## Authoring and migration

Keep existing effect JSON. To use the new solvers, start from `colliding_orbs.json` in the lab, preserve the material, emitter, and shape, then edit `gpu_physics`. Use blocks and seconds. `simulation_policy` accepts `auto` (existing adaptive routing), `cpu_compatible`, `gpu_preferred`, or `gpu_required`. Physics requires actual compute. Combining physics and CPU compatibility fails validation. An unsupported required emitter is skipped with diagnostics. Check custom vertex logic, scene reads, special views, and sorting before requiring GPU execution.

The existing Java constructor remains available. Revisit record reflection or positional serialization. Use `EmitterDefinition.withSimulation` with `GpuPhysics.defaults` for a programmatic definition. Pass immutable snapshots through `EffectHandle.particleFields` and `particleSurfaces`. The host owns their timing. The core library installs no showcase effect.

- [Schema](../../skills/lumenfx-vfx/references/gpu-physics.schema.json) and [authoring skill](../../skills/lumenfx-vfx/SKILL.md) cover parameter ranges and cross-field checks.
- [External graph](../../tools/graph/README.md) compiles supported nodes to runtime assets. Keep editor metadata and independent kernels outside your runtime pack unless a consumer is provided.
- [Blender](../../tools/blender/README.md) bakes evaluated geometry and fracture caches. [glTF](../../tools/gltf/README.md) exports geometry, animation and skin data. Bind `asset.restSurface().withSkin(instance)` via `ParticleSurface.Binding` to stream emitter-relative joint deformation directly into the particle surface. The caller owns the skin. Area weights use the rest mesh. A zero-duration render step refreshes following positions without spawning particles. Pausing freezes updates.
- [Lighting lab](../../examples/gpu-lighting-pack/README.md) exercises color, spot lights, fog and shadows through existing rendering interfaces.
- [Network integration](../../examples/gpu-physics-pack/sync.md) uses a bounded event codec and audience tracker. Register the ordered transport in the host mod.
- [GPU impact spray](../../examples/gpu-physics-pack/assets/lfx_lab/lumenfx/effects/impact_spray.json) uses `gpu_physics.on_event` to spawn child sprites from spawn, death or world contact in the same instance. Budget 1–256 per route and step, with a maximum of 4,096 target slots. Occupied slots are preserved. No chaining or automatic Java readback.
- `EffectLinks` queues events for explicit draining on the owner thread. `EffectTimeline` stores a fixed-step clock. Restoring time also requires a simulation cache or an input replay to reconstruct particle state.

## Simulation and budgets

CPU code owns emission clocks, world queries and handles. GPU code integrates the live particle slots, resolves optional physics, builds sprite or ribbon output and writes indirect draws. Geometry, shader and host requirements still determine eligibility. Fabric targets 1.20.1, 1.21.1, 26.1.2, 26.2 and 26.3. Other targets use Forge on 1.20.1 and NeoForge on later versions. The earlier versions use direct OpenGL. The 26.2 and 26.3 backends include OpenGL and Vulkan.

|Family|Use|Limits|
|---|---|---|
|`ballistic`|Wind, impulses, surface samples, swept world contact|Surface bindings require a sprite. Custom models provide triangles.|
|`contact`, `granular`|Sphere separation, friction and cohesion|Local spatial hash, bounded neighbor chains. No persistent snow layer.|
|`boids`, `liquid`|Separation, alignment, cohesion or kernel density, pressure and viscosity|One neighborhood force update per frame. Liquid optionally reconstructs a local isosurface.|
|`rope`, `cloth`, `soft_body`|Compliant segments, optional point self-contact, rope/cloth bending and end pins, soft-body cell volume recovery|Preserve lattice dimensions. No tearing or complete volumetric FEM.|
|`shallow_water`|Height and momentum transport, wave forcing and foam|Local grid with a water sample at its center.|
|`smoke`, `fire`|Transport, buoyancy, fuel, vorticity and pressure projection|Local closed grid, two pressure sweeps per iteration. Sprite output.|

A particle slot uses 64 bytes of persistent state and an active solver slot uses 96 bytes of scratch, excluding parameters and output. The default batch budget permits 65,536 solver slots and 16 distinct world windows. Windows sample loaded collision shapes within 1–4 blocks, up to 512 merged block boxes and 32 optional entity boxes. Start with smaller bursts and bounded neighbors, then adjust iterations or rebuild a whole grid at lower resolution. Compare frame percentiles separately from warm-up and fenced kernel timings. See the [GPU diagnostics guide](../../tools/shaders/README.md).

## Native physics quality

Set [GpuPhysicsBudget](../../common/src/main/java/com/kltyton/lumenfx/api/client/physics/GpuPhysicsBudget.java) from the host client settings. `HIGH` is the default. The limits below apply to one native JSON batch. Other engines retain their own settings.

|Profile|Physics slots|Distinct world windows|GPU event routes|
|---|---:|---:|---:|
|OFF|0|0|0|
|LOW|8,192|4|64|
|MEDIUM|32,768|8|256|
|HIGH|65,536|16|1,024|
|ULTRA|262,144|64|1,024|

Use `GpuPhysicsBudget.configure(GpuPhysicsBudget.custom(65536, 16, 128, Map.of(GpuPhysics.Solver.SMOKE, 4096)).adaptive(true))` to cap smoke across emitters. Use zero to disable a solver. A batch snapshots its limits. Exceeding a hard cap can interrupt effects. Closing a handle stops future emission and leaves the live tail subject to the budget.

Adaptive mode optionally limits new non-grid bursts after sustained pressure. It reduces the ceiling by 12.5 percentage points per half second above 1.10, down to 25%. Recovery requires two seconds below 0.75 per step. This ceiling and existing global spawn limits both apply. World collision lists are shared per block center, radius and entity setting. Identical surface objects share geometry storage.

## Optional host integrations

- [Surface and volume examples](../../examples/gpu-medium-pack/README.md) keep particle rendering at `resolution=0`. Use 8–48 for a liquid isosurface or 8–128 for projected smoke and fire. Two-phase surfaces carry local concentration in `vUv.x`. Budget 236 bytes per quad, up to `3r³` for liquid and `r²` for gas. Use `Medium.maxOutputQuads(solver, capacity)` and round up to a multiple of four. The bound reduces allocation for sparse liquids without changing the number of samples. See [AssetKit](../../tools/assetkit/README.md) to analyze the optional host trace.
- Bind `fields.withCollider(mesh)` to a handle for two-pose triangle contacts. Use `SweptMesh.prepare` with a bounded executor or `SweptMesh.fromSkin` with a matching pair of live LFSK instances. Submit equal poses at rest. Supply a simplified proxy of at most 2,048 triangles.
- [Convex fracture](../../examples/gpu-fragment-pack/README.md) supplies asynchronous cuts and GPU rigid fragment motion. The host owns the render pass.
- `GpuPhysicsTrace.start(capacity)` opens a bounded window of JSON submission counters until `close()`. CPU recording time and tracked allocations do not measure device execution time or residency.
