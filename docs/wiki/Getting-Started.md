<p align="right">
  <strong>English</strong> | <a href="Getting-Started-zh">简体中文</a>
</p>

# Getting Started

## Installation (Players & Modpacks)

1. Download the single unified LumenFX JAR matching your Minecraft version and mod loader (NeoForge, Fabric, or Forge).
2. Place the JAR into your `.minecraft/mods` directory.
3. On Fabric, install Fabric API for the matching Minecraft version. Minimum Fabric API versions are `0.92.11` (`1.20.1`), `0.116.15` (`1.21.1`), `0.155.3` (`26.1.2`), `0.161.0` (`26.2`), and `0.164.0` (`26.3`).
4. Launch the game. Iris / Oculus, Sodium, GeckoLib, KBR, PAL, and AnimCue are all optional.

To try **Entity Dynamic PBR and wet surfaces**:
- **Entity Materials:** Install **Iris (or Oculus on Forge `1.20.1`)** with an entity-material-capable shader pack (such as iterationRP, Photon Shaderpack, Complementary Reimagined, or BSL) and enable the built-in **LumenFX · Vanilla Entity Materials** pack (and optionally **Vanilla Block Surfaces**) in the resource-pack menu. Universal fallback starts disabled; edit `config/lumenfx/entity-surfaces.json` and press `F3+T` to reload.
- **Rain, Puddles & Client Extensions:** For out-of-the-box rainfall, puddles, wet-entity droplets, and roof drips, install the companion mod **[Luoyu (落雨)](https://github.com/kltyton/Luoyu)**. Other mods can also hook into `EntitySurfaceOverlays` and `WorldSurfaceOverlay` to drive custom surface states or world overlays; see the [Entity Dynamic PBR Guide](Entity-Dynamic-PBR-Surface.md).

> On **Minecraft 26.2 & 26.3**, there is no separate "Vulkan edition" or "OpenGL edition". One unified JAR dynamically selects Vulkan when supported and falls back to OpenGL automatically when needed.

---

## Supported Targets & Maven Coordinates (`0.4.7` All Targets)

All 10 targets publish under Maven group `com.kltyton.lumenfx` on [Sighs Maven](https://maven.sighs.cc/repository/maven-public/).

| Minecraft | Loader | Artifact ID | Version | Java | Backend |
| :---: | :---: | :--- | :---: | :---: | :--- |
| **26.3** | NeoForge | `lumenfx-neoforge-26.3` | `0.4.7` | Java 25 | Dynamic Vulkan-first (Renderpearl + OIT) / OpenGL |
| **26.3** | Fabric | `lumenfx-fabric-26.3` | `0.4.7` | Java 25 | Dynamic Vulkan-first (Renderpearl + OIT) / OpenGL |
| **26.2** | NeoForge | `lumenfx-neoforge-26.2` | `0.4.7` | Java 25 | Dynamic Vulkan-first (Renderpearl + OIT) / OpenGL |
| **26.2** | Fabric | `lumenfx-fabric-26.2` | `0.4.7` | Java 25 | Dynamic Vulkan-first (Renderpearl + OIT) / OpenGL |
| **26.1.2** | NeoForge | `lumenfx-neoforge-26.1.2` | `0.4.7` | Java 25 | Unified `LumenGpu` DirectGL (Native OpenGL) |
| **26.1.2** | Fabric | `lumenfx-fabric-26.1.2` | `0.4.7` | Java 25 | Unified `LumenGpu` DirectGL (Native OpenGL) |
| **1.21.1** | NeoForge | `lumenfx-neoforge-1.21.1` | `0.4.7` | Java 21 | Unified `LumenGpu` DirectGL (Native OpenGL) |
| **1.21.1** | Fabric | `lumenfx-fabric-1.21.1` | `0.4.7` | Java 21 | Unified `LumenGpu` DirectGL (Native OpenGL) |
| **1.20.1** | Forge | `lumenfx-forge-1.20.1` | `0.4.7` | Java 17 | Unified `LumenGpu` DirectGL (Native OpenGL) |
| **1.20.1** | Fabric | `lumenfx-fabric-1.20.1` | `0.4.7` | Java 17 | Unified `LumenGpu` DirectGL (Native OpenGL) |

---

## Gradle Setup (Mod Developers)

### NeoForge / Forge (`build.gradle`)

```groovy
repositories {
    maven {
        name = 'Sighs Maven'
        url = uri('https://maven.sighs.cc/repository/maven-public/')
    }
}

dependencies {
    implementation 'com.kltyton.lumenfx:lumenfx-neoforge-26.2:0.4.7'
    // Optional: bundle inside your mod using jarJar
    // jarJar('com.kltyton.lumenfx:lumenfx-neoforge-26.2:[0.4.7,)')
}
```

### Fabric (`build.gradle`)

```groovy
repositories {
    maven {
        name = 'Sighs Maven'
        url = uri('https://maven.sighs.cc/repository/maven-public/')
    }
}

dependencies {
    modImplementation 'com.kltyton.lumenfx:lumenfx-fabric-26.2:0.4.7'
}
```

---

## Java Client API Quick Start

All effect formats (LumenFX JSON, Effekseer `.efkefc` / `.efk`, standalone `.fx` NBT archives, Unity exports, and Niagara compilations & `.uasset`) share the same client entry point: `com.kltyton.lumenfx.api.client.VfxEffects`. For Effekseer effects with dynamic inputs or triggers, use `com.kltyton.lumenfx.api.client.effekseer.EffekseerEffects` (`spawn`, `setDynamicInput`, `sendTrigger`). Dynamic entity surface controls and normal baking live in `com.kltyton.lumenfx.api.client.surface.EntitySurfaceOverlays`, while camera shakes and material slot overlays are exposed via `VfxCameraShakes` and `MaterialSlotOverlays`.

### Spawning an Effect

```java
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.VfxEffects;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.Identifier; // ResourceLocation on 1.20.1 / 1.21.1
import net.minecraft.world.phys.Vec3;

if (VfxEffects.hasEffect(Identifier.parse("my_mod:magic/rune_stream"))) {
    EffectHandle handle = VfxEffects.spawn(
            clientLevel,
            Identifier.parse("my_mod:magic/rune_stream"),
            new Vec3(x, y, z),
            seed
    );
}
```

### Updating Position, Pose, Color, and Beams

```java
// Simple world-space translation update
handle.moveTo(new Vec3(nextX, nextY, nextZ));

// Full transform: world position, normalized rotation quaternion, and uniform scale
handle.setPose(new EffectHandle.Pose(position, rotationQuat, 1.0f));

// Per-instance RGBA color tint multiplier
handle.setColor(1.0f, 0.85f, 0.4f, 1.0f);

// Beam world endpoint (for BEAM renderers)
handle.setBeamEnd(targetWorldPos);

// Dual-endpoint melee/weapon blade ribbon sweep (Catmull-Rom between blade base & tip, v=0..1)
handle.setBladeSegment(bladeBaseWorldPos, bladeTipWorldPos);
// handle.clearBladeSegment(); // return to standard pose-driven ribbon behavior

// Per-instance MaterialParameters (vec4) override for shared JSON GLSL shaders
handle.setMaterialParameters(1.0f, 0.35f, 0.9f, 0.25f);
// handle.clearMaterialParameters();

// For Niagara effects that require actor velocity in source coordinates
handle.setPoseAndActorPosition(pose, actorPos, velocity);
```

### GPU Prewarm, Moving Structures, World Environment & Cross-Mod SPIs

```java
// Optional eager prewarm of the JSON GPU compute engine (also runs automatically after reload)
VfxEffects.prewarmGpuEngine();

// Sample Minecraft world environment (sky/block light, biome tint, wind, precipitation, underwater)
var env = VfxEffects.sampleWorldEnvironment(clientLevel, worldPos);

// Attach an effect to a moving platform/vehicle with linear + angular velocity inheritance
var attachment = new com.kltyton.lumenfx.api.client.attachment.MovingStructureAttachment(handle, localOffset);
attachment.updateTransform(framePosition, frameRotation, 1.0f, 1.0f, 1.0f, worldTimeSeconds);

// Register an optional zero-hard-dependency bone/socket pose provider for animation runtimes
com.kltyton.lumenfx.api.client.attachment.VfxBoneSocketRegistry.registerProvider(
        "my_anim_runtime", 100, (entity, socketName, partialTick) -> sampleSocket(entity, socketName, partialTick));

// Render live previews into offscreen 3D UI viewports
var viewport = new com.kltyton.lumenfx.api.client.viewport.VfxViewportRenderer();
var caps = com.kltyton.lumenfx.api.client.viewport.VfxViewportRenderer.queryCapabilities();

// Query read-only runtime telemetry and capability flags
var telemetry = com.kltyton.lumenfx.api.client.LumenFxDiagnostics.snapshot();
```

### Render-Driven Attachment Tracking

If your effect is updated from an entity or block-entity renderer (rather than every client tick):

```java
handle.trackRenderSamples(); // Call once after spawn
```

While tracked, emitting pauses cleanly when the anchor stops receiving render samples (for example, when culled out of view), while already-spawned particles finish their remaining lifetime.

### Lifecycle & Cleanup

- **`handle.isAlive()`**: Returns `false` once the effect completes naturally, is explicitly closed and drained, or is invalidated by a level switch / resource reload (`F3+T`).
- **`handle.close()`**: Stops new particle emission and lets existing particles & trails finish gracefully before releasing resources.
- **Level switches & resource reloads**: LumenFX automatically clears stale world instances on level change and atomically publishes new immutable definitions on resource reload.
