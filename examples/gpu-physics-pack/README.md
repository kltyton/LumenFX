# GPU physics lab

This is an optional resource pack for the development build. It adds no automatic world effects. Load the folder as a client resource pack, wait for resource reload, then call the client API with the id below. A compute-capable backend, indirect drawing and sufficient storage are required. No external engine, editor, third-party model or shader pack is required.

```java
var id = Identifier.fromNamespaceAndPath("lfx_lab", "colliding_orbs");
var handle = VfxEffects.spawn(level, id, position, 37L);
```

Use Minecraft's `ResourceLocation.fromNamespaceAndPath` on 1.21.1 or `new ResourceLocation("lfx_lab", "colliding_orbs")` on 1.20.1. Keep the handle to move or stop the effect. Test collisions over loaded solid blocks. A resource id is the filename without `.json`.

|Id|What to try|Main controls|
|---|---|---|
|`colliding_orbs`, `sand`, `snowdrift`|Bounce or settle particles in a corner. Snow remains discrete and expires.|radius, restitution, friction, neighbors|
|`water_orb`, `runoff`, `cascade`, `spray`|Compare cohesion with a falling jet and separate splashes.|rest_density, strength, cohesion, wind|
|`impact_spray`|Drop a jet onto a solid block. The secondary emitter has no timed births. Move the floor out of range to stop new splashes.|on_event, limit, min_speed, inherit_velocity|
|`ripple`, `whitecaps`|Place the center near still water. Compare a pulse with a driven wave.|columns, wave_drive, damping|
|`smoke`, `flame`, `campfire`|Move a solid block into the local volume. Watch transport, fuel and buoyancy.|columns, iterations, strength|
|`shoal`, `fireflies`|Change the number of agents and alignment independently.|range, alignment, cohesion, neighbors|
|`rope`, `curtain`, `gel`|Compare two pinned rope ends, a bending sheet and a volume-preserving cell projection.|columns, compliance, iterations, bend, pin_end, self_collision, volume|
|`gust`, `sparks`, `tornado`, `shockwave`|Use wind, ground contact and impulse fields.|environment, wind, vortex, world_radius|
|`aegis`, `homing`|Move the origin while the emitter runs.|attraction, vortex, max_speed|
|`surface`|Bind a surface at spawn as shown below. An unbound point emitter does not know the entity mesh.|sampling, motion, scatter|

### Bind animated geometry

Bind a model once, after construction. Capture on the client thread after animation and before that mutable model is reused for the next entity. Supply `argb` from an already decoded skin if available. Omit `texture` to use vertex tint alone. Positions are relative to the effect origin.

```java
var model = ModelPartCapture.bind(root);
var handle = VfxEffects.spawn(level, Identifier.fromNamespaceAndPath("lfx_lab", "surface"), position, 37L);
var b = ParticleSurface.builder().texture(width, height, argb);
if (model.appendTo(b, ModelPartCapture.upright(), 0xffffffff) > 0) {
    var binding = new ParticleSurface.Binding(b.build(), ParticleSurface.Motion.DISSOLVE, 1.4f);
    handle.particleSurfaces(Map.of("surface", binding));
}
```

Repeat the builder and publication step for animated poses. Keep the seed and triangle order stable. Use `buildLike(rest)` for a fixed sampling distribution on a deforming mesh. Select `FOLLOW` for attachment or `REASSEMBLE` for the return trip. A `MORPH` binding also needs a destination surface. The sampler accepts up to 16,384 triangles and 262,144 texels per surface. A custom renderer must supply its own triangles. This API does not hide the real entity.

### Add a field from Java

```java
var field = ParticleFields.Field.sphere(ParticleFields.Kind.VORTEX, center, new Vec3(0, 1, 0), 3, 7);
handle.particleFields(new ParticleFields(List.of(field)));
```

Use a world-space emitter and share one immutable snapshot across handles. Clear it with `ParticleFields.EMPTY`. See [transport and audience selection](sync.md) and the [runtime guide](../../docs/wiki/GPU-Runtime.md).

### Budget and validation

Start with the included settings. For free particles lower both the burst count and `max_particles`, then lower `neighbors`. On structured sheets and grids keep the topology intact, change the row width and population together, and compare one versus two iterations. For pressure, every added iteration adds two sweeps. Set `world_radius` to zero only when no world contact is wanted and disable `entity_collisions` first. Cost scales with occupied slots, passes and contacts. These examples do not define a frame-rate target.

```sh
python -B skills/lumenfx-vfx/scripts/validate_lumenfx_effect.py examples/gpu-physics-pack/assets/lfx_lab/lumenfx/effects --tier showcase --target all --strict
```

## GPU-linked emitters

Use the full [impact example](assets/lfx_lab/lumenfx/effects/impact_spray.json) or the
[editable graph](../../tools/graph/examples/impact.lfxgraph). Configure this inside
the child emitter. The child renders sprites, uses world space, has at most 4,096
slots, and has zero rate, no bursts and no distance emission.

```json
{
  "solver": "ballistic",
  "on_event": {
    "source": "cascade", "type": "collision",
    "min_speed": 1.3, "limit": 48, "inherit_velocity": 0.22
  }
}
```

The parent must belong to the same effect, simulate particles in world space and
have no event input. A collision trigger requires a positive `world_radius`.
The speed threshold uses peak normal approach speed on a world hit. The other
triggers are `spawn` and `death`. Each route processes up to 256 events per step,
uses free slots only, and drops the excess. Ordering under contention can vary.
No particle data is read by the CPU to trigger these emissions.

For a skinned source, follow [the GPU skinning example](../../tools/gltf/README.md#dynamic-gpu-skinning-for-java-clients).

### 分组、撕裂与相变

|资源|观察点|
|---|---|
|`lfx_lab:tearable`|16 × 12 个节点生成 330 个候选三角形。`tear_ratio` 为 1.5，断边和死亡节点会剔除对应面。|
|`lfx_lab:condensation`|在 `showcase` 预算下运行。保留热源，降低气体温度，观察汽化的槽从冷气格恢复液滴。删掉 `vapor.condense` 即可作单向对照。|
|`lfx_lab:vapor`|液体受热达到相 1 后，向 `steam` 网格供料。把环境温度改到相变阈值以下可以观察对照。|
|`lfx_lab:shared_plume`|颗粒和液体同组，蒸汽走独立烟雾网格。局部世界碰撞盒参与光照，顶部允许流出。|

液滴和烟雾分别使用精灵材质、体积材质。液滴的相表用 `tint` 指定颜色。体积面片需要连续透明度，不能复用圆形粒子遮罩。`vapor` 和 `shared_plume` 按 `showcase` 预算验证，超过默认战斗预算。

参见[物理接口](../../docs/development/gpu-runtime-upgrade/media-and-lifecycle.md)和[外部相变图](../../tools/graph/examples/evaporation.lfxgraph)。这些素材只供示例包和宿主选用。
