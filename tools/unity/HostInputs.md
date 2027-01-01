# Shader Graph host snapshots

Use a snapshot for inputs that belong to a Unity renderer, a specific scene, a
deformation buffer or an XR eye. The compiler reads `Cloud.lfxhost.json` beside
`Cloud.shadergraph`, once per export. Nested subgraphs share the root snapshot.
A graph without host nodes or a UI Toolkit target needs no file. The [UI Toolkit bindings](UiSnapshots.md)
use the same object and reserve the `ui` key.

The file contains one UTF-8 JSON object, at most 1 MiB and 32 nesting levels.
Set numeric `version` to `1`. Supply only the sections and fields consumed by the
graph. Texture strings are **reference names** of exposed root graph properties.
Assign those assets to the exported material. Host bindings never insert shader
source or resolve arbitrary file paths. Missing, ambiguous and mismatched
references produce diagnostics with graph, stage, node and port.

## Example

```json
{
  "version": 1,
  "eyeIndex": 0,
  "crt": {
    "size": [512, 512, 1],
    "cubeFace": 0,
    "slice": 0,
    "texture2D": "_PreviousFrame"
  },
  "terrain": {
    "maxLocalHeight": 300,
    "basemapDistance": 500,
    "layers": [
      {
        "diffuse": "_Grass",
        "normal": "_GrassNormal",
        "mask": null,
        "normalScale": 1.2,
        "metallic": 0,
        "smoothness": 0.32,
        "colorTint": [0.9, 1, 0.85],
        "opacityAsDensity": 1,
        "maskRemapOffset": [0, 0, 0, 0],
        "maskRemapScale": [1, 1, 1, 1]
      }
    ],
    "layerMasks": ["_Control"],
    "holes": "_Holes"
  },
  "lighting": {
    "sky": [0.4, 0.6, 1.1],
    "equator": [0.32, 0.27, 0.23],
    "ground": [0.12, 0.1, 0.09],
    "mainDirection": [0.5, -1, 0],
    "bakedGI": {
      "mode": "lightmap",
      "static": {"texture": "_Lightmap", "scaleOffset": [0.5, 0.5, 0, 0]}
    },
    "probe": {"texture": "_ReflectionLatLong"}
  },
  "virtualTextures": {
    "MyPVT": {"layers": ["_Grass", "_GrassNormal"], "globalMipBias": 0}
  }
}
```

## Resource and lighting contracts

- **Custom Render Texture** — Size outputs use width, height and depth. The
  current face is 0–5, and the slice must be inside the declared depth. Self
  routes output 5 to `texture2D`, 6 to `cubemap` and 7 to `volume`. These hold
  a baked previous frame. Use the matching texture sample node. Cube and volume
  sampling use the exporter's existing atlas conversion. A snapshot cannot
  advance Unity update zones or feed the rendered frame back automatically.
- **Terrain** — Max local height is the decoded height in scene units.
  Layer count comes from the `layers` array. The texture index must be constant.
  Bind diffuse, normal and mask maps on their layer, control textures in
  `layerMasks` and the shared holes map in `holes`. An explicit `null` returns
  false on Available. Sampling an absent resource fails. Control textures use
  Unity's defined neutral auxiliary outputs. Bake layer metadata for the other
  types. This only handles the node inputs inside compatible graph targets.
  It does not export terrain meshes or implement a terrain-specific master stack.
- **Ambient and Main Light Direction** — Supply RGB values in the working
  color space and the nonzero world direction returned by the Unity shader
  node. The exporter normalizes the direction. Capture the desired eye in
  `eyeIndex`, 0 for mono or left and 1 for right. Export each view separately
  when the graph branches on the eye.
- **Baked GI** — For `lightmap`, use decoded linear RGB, with optional
  `dynamic` in the same form as `static`. Connected UVs override the authored
  channels, which default to UV1 and UV2. Apply Lightmap Scaling uses each
  `scaleOffset` as `uv * xy + zw`. To evaluate one fixed probe instead, use
  `{"mode":"sh","coefficients":[...]}` containing seven float4 vectors in
  Unity packed order Ar, Ag, Ab, Br, Bg, Bb, C. The generated function evaluates
  all nine SH terms using the surface normal. Both modes assume a stationary
  host sample. Bake spatially varying or directional GI separately.
- **Legacy Reflection Probe** — Provide a prefiltered equirectangular 2D
  environment in the node's object-space basis. U wraps around Y, with +X at
  0.5 and +Z at 0.75. V is zero at +Y. The shader reflects the negative view
  direction about the normal and samples the requested LOD. The ordinary PNG
  path quantizes values and does not preserve custom authored mip chains.
- **Virtual Texture** — Supply one to four resident 2D layers under the VT
  property's reference name, including a Procedural Virtual Texture's
  `vtProperty` name. Outputs 11–14 select the layers. Automatic, level, bias,
  gradient and wrap/clamp modes use the regular material samplers. Supply
  `globalMipBias` in log2 levels when enabled, except for explicit LOD.
  Vertex sampling needs explicit LOD with automatic streaming disabled.
  Tiles, streaming feedback, cache misses and page-table quality modes do not
  survive a resident-texture bake.

## Vertex deformation

Add this section to the root snapshot. A normal graph needs only the selected
compute outputs or only the skin section.

```json
{
  "deformation": {
    "compute": {
      "uv": 3,
      "position": {"texture": "_P", "scale": [4, 4, 4], "bias": [-2, -2, -2]},
      "normal": {"texture": "_N", "scale": [2, 2, 2], "bias": [-1, -1, -1]},
      "tangent": {"texture": "_T", "scale": [2, 2, 2], "bias": [-1, -1, -1]}
    },
    "skin": {
      "uv": 3,
      "joints": "_Indices",
      "weights": "_Weights",
      "matrices": [
        [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0],
        [1, 0, 0, 0, 0, 1, 0, 0.25, 0, 0, 1, 0]
      ]
    }
  }
}
```

1. Reserve a UV channel (0–7) that survives mesh export. For a vertex stored at
   column x and row y in a W×H table, store `((x+0.5)/W, (y+0.5)/H)` in that
   channel, using the exported texture's texel order. Duplicated vertices must
   retain their lookup UVs. Keep maps uncompressed, disable sRGB and preserve
   all four channels. Position precision is limited by the RGBA8 export path.
2. Compute Deformation reconstructs the evaluated object-space value from
   `texel.rgb * scale + bias`. Linear Blend Skinning consumes four UNORM8
   joint indices (integer index / 255) and four nonnegative weights per vertex.
   Use matching map dimensions, positive weight sums and valid zero-based indices.
   If a map has padding at the end, set `deformation.skin.vertexCount` to the
   number of active texels in row-major order, starting at the lower left.
   Otherwise the exporter treats the entire base level as active. It rejects
   zero weight sums and out-of-range indices on nonzero influences. With
   Read/Write disabled, it checks the exported base-level PNG without changing
   the importer or reading the GPU twice. Use a graphics device to export
   non-readable maps. For a headless run without graphics, enable Read/Write
   on both maps. These checks do not validate the mesh's UV assignments.
   The shader normalizes weights and clamps lookups to the palette. The palette
   accepts 1–256 row-major 3×4 object-space transforms with inverse bind applied.
3. The generated vertex shader uses homogeneous w=1 for positions and w=0 for
   normals and tangents. Connected object-space inputs override mesh data.
   Use an interpolator if a fragment needs the result. Each snapshot describes
   one pose. Unity ECS buffers, frame scheduling and live skeleton updates
   remain with the host.

The [offline tests](Tests/LumenFxShaderGraphHostTests.cs) exercise serialization,
port routing, generated shader expressions and error cases. Their test-only
sampler dictionary isolates Unity's native material API. They do not prove
texture upload, visual agreement or scene execution.

## Pipeline buffers

A URP Blit Source or HDRP Scene Color with an unconnected, zero LOD samples the captured background in the game. The material must be transparent. The exporter maps the screen UV to the attachment origin once. Capture represents the current drawing stage and can differ from a specific Unity render pass.

For other inputs, add `screen` alongside `version` in the host JSON. This example uses signed motion vectors encoded in RG and two levels of a color pyramid.

```json
{
  "version": 1,
  "screen": {
    "normalWS": "_Normals",
    "motion": "_Velocity",
    "motionScale": [2, 2],
    "motionBias": [-1, -1],
    "currentExposure": 1.25,
    "previousExposure": 1.2,
    "colorLevels": ["_FullColor", "_HalfColor"]
  }
}
```

- URP Sample Buffer reads world normals as normalized `2 * RGB - 1`, or motion as `RG * motionScale + motionBias`. Use non-sRGB data textures for both.
- HDRP Scene Color with a connected or nonzero LOD requires one to twelve `colorLevels`, largest first. Each entry binds a separate 2D texture. Fractional levels interpolate between neighbors and out-of-range levels clamp to the ends. If Exposure is disabled the result is divided by `currentExposure`, including on the capture path.
- HDRP Exposure selects the current or previous factor or its reciprocal. Each required value must be positive and have a finite inverse. Only fields consumed by the graph are required.

These inputs use export-time bindings. A snapshot does not reconstruct moving Unity geometry, camera history or exposure adaptation.

## URP main light for custom functions

A graph calling `GetMainLight()`, `GetMainLight(float4)` or `TransformWorldToShadowCoord(float3)` can opt into a single main-light capture. Use a root `.lfxhost.json` file beside the graph. The following fixture uses an identity transform and an upward direction. Replace those values with the source scene data.

```json
{
  "version": 1,
  "eyeIndex": 0,
  "lighting": {
    "mainDirection": [0, 1, 0],
    "mainLightSnapshot": {
      "color": [0.8, 0.9, 1.0],
      "distanceAttenuation": 1.0,
      "shadowAttenuation": 0.63,
      "worldToShadow": [1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1]
    }
  }
}
```

The transform uses row-major values and multiplies a column vector `(position,1)`. The direction is normalized and must be nonzero. Distance attenuation must be nonnegative and shadow attenuation must be in [0,1]. Both overloads return the captured attenuation at every point. There is no dynamic shadow map or cascade selection. Omit the capture if the source supplies its own light helpers. Recapture and export again after a lighting change.
