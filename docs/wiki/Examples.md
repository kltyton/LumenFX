<p align="right">
  <strong>English</strong> | <a href="Examples-zh">简体中文</a>
</p>

# Example Effects & Showcase Resource Pack

LumenFX ships an official, ready-to-load developer example resource pack in the repository under **[`examples/showcase-pack/`](https://github.com/kltyton/LumenFX/tree/main/examples/showcase-pack)**.

> **Clean Runtime Separation:** All example effects, `.lfmesh` models, procedural textures, and custom GLSL fragment shaders live strictly under `examples/` and in this Wiki. They are **never included** in the core library source tree (`common/`, `targets/`) and **never packaged** into any released LumenFX `.jar` file.

---

## Resource Pack Layout

```text
examples/showcase-pack/
├── pack.mcmeta
├── README.md
└── assets/lumenfx_showcase/
    ├── lumenfx/
    │   ├── effects/
    │   │   ├── aether/           # 8 original Aether showcase scenes with companion GLSL shaders
    │   │   ├── cinema/           # 4 cinematic world-space + camera-field scenes
    │   │   ├── classic/          # 5 focused single-feature starter effects
    │   │   ├── core/             # 5 core architectural, lighting, shader & mesh scenes
    │   │   └── bonus/            # 5 advanced multi-layer next-gen showcase scenes
    │   └── meshes/               # 6 custom 3D .lfmesh models (quads, discs, beam, fan, prism sentinel, crystal)
    ├── shaders/vfx/              # 28 GLSL 330 Core custom fragment shaders (.fsh)
    └── textures/vfx/             # 6 procedural PNG textures (glow, sparkle, pentagram, frost, scorch, petal)
```

> See also the standalone MIT **[`examples/riverlight-pack/`](https://github.com/kltyton/LumenFX/tree/main/examples/riverlight-pack)** resource pack (`riverlight:celestial_tide` and `riverlight:ink_moon`), demonstrating how LumenFX composites 64-frame flipbooks baked from Kurie's UE5 Niagara assets with real-time GLSL shaders.

---

## Complete Example Catalog (27 Effects)

### 0A. Aether Originals (`lumenfx_showcase:aether/*` · 8 Effects)
Native JSON particle definitions paired with custom GLSL materials:

| Effect ID | In-Game Composition | Source File |
| :--- | :--- | :--- |
| `lumenfx_showcase:aether/ember_wings` | Paired banks of glowing feathers opening and folding around a bright core | [`ember_wings.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/aether/ember_wings.json) |
| `lumenfx_showcase:aether/binary_horizon` | Warm and cool accretion disc curving around a dark center | [`binary_horizon.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/aether/binary_horizon.json) |
| `lumenfx_showcase:aether/frozen_heart` | Faceted ice crystal rotating inside a rippling blue halo | [`frozen_heart.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/aether/frozen_heart.json) |
| `lumenfx_showcase:aether/crystal_lotus` | Translucent pink crystal petals opening in layers around a gold core | [`crystal_lotus.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/aether/crystal_lotus.json) |
| `lumenfx_showcase:aether/celestial_engine` | Three colored stellar orbits crossing at different inclinations | [`celestial_engine.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/aether/celestial_engine.json) |
| `lumenfx_showcase:aether/woven_light` | Spectral filaments weaving through one another in traveling waves | [`woven_light.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/aether/woven_light.json) |
| `lumenfx_showcase:aether/tidal_column` | Twisting blue light column meeting an expanding ground ring | [`tidal_column.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/aether/tidal_column.json) |
| `lumenfx_showcase:aether/sky_festival` | Staggered fans of red, green, and gold sparks arcing across the night sky | [`sky_festival.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/aether/sky_festival.json) |

### 0B. Cinematic Scenes (`lumenfx_showcase:cinema/*` · 4 Effects)
Best viewed 8–10 blocks from the camera with at least 5 blocks of vertical clearance:

| Effect ID | In-Game Composition | Source File |
| :--- | :--- | :--- |
| `lumenfx_showcase:cinema/solar_eclipse` | Dark solar disc edged with turbulent plasma and rising embers | [`solar_eclipse.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/cinema/solar_eclipse.json) |
| `lumenfx_showcase:cinema/polar_veil` | Three independently flowing aurora curtains, vertical light rays, and floating glints | [`polar_veil.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/cinema/polar_veil.json) |
| `lumenfx_showcase:cinema/tempest_gate` | Paired arcing discharges encircled by a rippling ionized ring | [`tempest_gate.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/cinema/tempest_gate.json) |
| `lumenfx_showcase:cinema/sidereal_clock` | Five rotating elliptical tracks, path-following stars, and a graduated dial | [`sidereal_clock.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/cinema/sidereal_clock.json) |

### 1. Focused Starter Examples (`lumenfx_showcase:classic/*`)
Minimal, easy-to-read JSON templates ideal for copying into your own mod or resource pack:

| Effect ID | Primary Techniques Demonstrated | Source File |
| :--- | :--- | :--- |
| `lumenfx_showcase:classic/rune_ribbon_stream` | Ground mesh sigil + `ribbon` renderer with `orbital_velocity` and color-gradient stops | [`rune_ribbon_stream.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/classic/rune_ribbon_stream.json) |
| `lumenfx_showcase:classic/astral_vortex_portal` | Polar-swirl GLSL shader + `volumes` fog box + inward `radial_velocity` + `orbital_velocity` | [`astral_vortex_portal.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/classic/astral_vortex_portal.json) |
| `lumenfx_showcase:classic/blazing_ember_fireball` | Native HDR bloom (`hdr`, `emissive_scale`, `bloom_intensity`), flame shader, and curl-noise rising embers | [`blazing_ember_fireball.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/classic/blazing_ember_fireball.json) |
| `lumenfx_showcase:classic/emerald_plasma_comet` | Cellular dissolve shader core paired with noise-modulated emerald `ribbon` trail | [`emerald_plasma_comet.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/classic/emerald_plasma_comet.json) |
| `lumenfx_showcase:classic/luminous_physics_fountain` | Cone emitter with `gravity`, `drag`, and real-time block `collision` (`bounce`, `dampen`, `lifetime_loss`) | [`luminous_physics_fountain.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/classic/luminous_physics_fountain.json) |

### 2. Core Rendering Showcase (`lumenfx_showcase:core/*`)
Full original LumenFX scenes demonstrating dynamic lights, volumetric fog volumes, procedural GLSL materials, real-time block collision, and 3D `.lfmesh` sentinel swarms:

| Effect ID | Highlights | Source File |
| :--- | :--- | :--- |
| `lumenfx_showcase:core/beacon_light_sanctum` | Multi-color `lights` (`point`), localized `volumes` mist, helical beacon spire column, geodesic shield orbs, and rotating arcane seal | [`beacon_light_sanctum.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/core/beacon_light_sanctum.json) |
| `lumenfx_showcase:core/sunwell_volumetric_atrium` | Raymarched `volumes` fog, zenith `spot` + `point` lights, depth-soft (`soft_particles`) sunwell shafts, and floating dust motes | [`sunwell_volumetric_atrium.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/core/sunwell_volumetric_atrium.json) |
| `lumenfx_showcase:core/glsl_shader_observatory` | Orbital observatory showcasing 7 original GLSL shaders (`cel_ember_bloom`, `shockwave_halo`, `tesla_corona_arc`, `aether_shield_shell`, `nebula_vortex`, `chromatic_shatter`, `solar_corona_plume`) | [`glsl_shader_observatory.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/core/glsl_shader_observatory.json) |
| `lumenfx_showcase:core/cascade_collision_foundry` | Molten spark waterfall with real-time world block collision (`bounce`, `dampen`, `lifetime_loss`) and warm foundry point lights | [`cascade_collision_foundry.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/core/cascade_collision_foundry.json) |
| `lumenfx_showcase:core/prism_sentinel_swarm` | Original 3D `.lfmesh` faceted prism sentinels rendered with `prism_lattice_scan.fsh`, orbital ribbons, and cyan ground illumination | [`prism_sentinel_swarm.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/core/prism_sentinel_swarm.json) |

### 3. Next-Gen Multi-Layer Showcase (`lumenfx_showcase:bonus/*`)
Production-scale composite VFX combining multiple renderers, shaders, decals, fog volumes, and dynamic lighting:

| Effect ID | Highlights | Source File |
| :--- | :--- | :--- |
| `lumenfx_showcase:bonus/supernova_black_hole` | Opaque pitch-black event horizon (`blend: "alpha"`), Einstein photon ring, tilted swirling accretion disk mesh, polar jets, and orbiting stardust | [`supernova_black_hole.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/bonus/supernova_black_hole.json) |
| `lumenfx_showcase:bonus/arcane_prism_ribbons` | Double-layered counter-rotating golden-cyan arcane mandala with intertwined tri-color helical ribbon trails | [`arcane_prism_ribbons.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/bonus/arcane_prism_ribbons.json) |
| `lumenfx_showcase:bonus/orbital_plasma_beam` | Sky-to-ground HDR plasma column, rising charge rings, expanding ground shockwaves, deferred ground scorch `decals`, volumetric mist, and bouncing sparks | [`orbital_plasma_beam.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/bonus/orbital_plasma_beam.json) |
| `lumenfx_showcase:bonus/frost_nova_shatter` | Faceted 3D hexagonal `ice_crystal.lfmesh` spires with glacial Fresnel shader, glowing frost mandala, cryogenic fog volume, and drifting snowflakes | [`frost_nova_shatter.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/bonus/frost_nova_shatter.json) |
| `lumenfx_showcase:bonus/celestial_sakura_sanctuary` | Curl-noise drifting cherry blossom petals, HDR golden fireflies, multi-color point lighting, and moonlit volumetric mist | [`celestial_sakura_sanctuary.json`](https://github.com/kltyton/LumenFX/blob/main/examples/showcase-pack/assets/lumenfx_showcase/lumenfx/effects/bonus/celestial_sakura_sanctuary.json) |

---

## Quick Developer Recipes

### 1. Load & Spawn an Example Effect in Java

Copy the desired JSON, shader, texture, and `.lfmesh` files into your own mod's `src/main/resources/assets/<your_mod_id>/` (or drop `examples/showcase-pack/` into `.minecraft/resourcepacks/`), then spawn on the client:

```java
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.VfxEffects;
import net.minecraft.resources.ResourceLocation; // Identifier on 26.x
import net.minecraft.world.phys.Vec3;

ResourceLocation effectId = ResourceLocation.parse("lumenfx_showcase:bonus/supernova_black_hole");
if (VfxEffects.hasEffect(effectId)) {
    EffectHandle handle = VfxEffects.spawn(clientLevel, effectId, new Vec3(x, y, z), 2026L);
    // Optional: update position/scale every tick, or call handle.close() to stop early
}
```

### 2. Trigger from a GeckoLib / KBR Blockbench Animation Keyframe

In Blockbench's `particle_effects` timeline track:
- **Effect:** `lumenfx_showcase:bonus/frost_nova_shatter`
- **Locator:** `cast_origin` (optional 3D bone locator)
- **Pre-Effect Script:** `scale=1.2; offset=0,0.1,0`

See **[[GeckoLib & KBR Particle Keyframes|GeckoLib-and-KBR-Keyframes]]** for full keyframe bridge options.

### 3. Authoring Best Practices Learned from the Showcase Pack

- **Single Static Visuals (Sigils, Orbs, Beams):** Use a one-shot burst (`"rate": 0.0`, `"bursts": [{"time": 0.0, "min": 1, "max": 1, "cycles": 1}]`, `"max_particles": 1`, `"lifetime": 20.0`) instead of continuous emission so additive shaders never stack and blow out to white.
- **Color Over Lifetime (Cross-Version Safe):** Always author 4-channel `[R, G, B, A]` arrays where each channel is a constant, `{min, max}`, or `{keys: [{"time": 0.0, "value": ...}, ...]}` (never use `{"stops": [...]}` on `26.2 / 26.3`; validate with the bundled script in [[AI Agent Skill\|AI-Agent-Skill]]).
- **HDR & Bloom Calibration:** Enable `"render": { "hdr": true }` for `26.2 / 26.3`; keep solid cores (like black hole horizons or toon fire) on `"blend": "alpha"` so they retain crisp silhouettes against bright additive glow.
- **Custom GLSL Fragment Shaders:** Place full `#version 330` `.fsh` files under `assets/<namespace>/shaders/vfx/<name>.fsh` using the cross-version `effectUV`, `effectColor`, `effectParticle`, `EffectFrame`, and `Sampler0` contract so one shader runs cleanly on both `26.2 / 26.3` and `1.20.1–26.1.2`.
