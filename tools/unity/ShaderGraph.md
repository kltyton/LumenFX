# Shader Graph authoring and verification

Use **Validate** on a material that references a saved Shader Graph, resolve the reported ports and dependencies, then export the effect. A connected master-stack block selects the required outputs. The Unity editor resolves local asset GUIDs, material values and sampler settings. Minecraft receives material JSON, texture data and generated shaders. Shader Graph, the editor and compiler tools stay on the authoring machine.

## Graph authoring

* Use the [node inventory](ShaderGraphCoverage.md) for port IDs and filters. The compiler evaluates connected expressions in the required stage. A diagnostic identifies the asset, stage, node type, graph position and slot. For migrated graphs, re-save affected nodes and refresh subgraph instances before retrying.
* Connect numeric, normal and color inputs to subgraphs by their published properties. Keep the `.shadersubgraph` and its `.meta` together. Two instances can supply independent values. Use **Branch On Input Connection** for optional inputs. Sample resources inside the child and expose numeric outputs. Split matrices into vectors across a subgraph boundary.
* Blackboard **Keyword** and **Dropdown** choices resolve at export time. Export separate material variants for different selections. Switch supports up to 26 saved cases. Use [Custom Function](CustomFunctions.md) for supported pure HLSL.
* For vertex-to-fragment data, add a named **Custom Interpolator** block to the vertex stack. Read it from a matching node in the fragment graph. Float through Vector 4 use ordinary perspective interpolation. Repeated uses of one block share a varying. Up to eight such blocks are available, subject to the GPU's total varying limit. Vertex ID and Instance ID refer to the current draw. They can change across draws.
* Compilation rejects feedback edges, a dependency chain deeper than 256 slots, or a single expanded expression over 256 KiB of ASCII GLSL. Subgraphs have separate limits of 24 nested calls, 256 unique files, 64 MiB of source and 100,000 expanded objects. Split an over-budget graph into smaller materials or bake a lookup texture.

## Surface, scene and texture inputs

**Frames and transforms.** Matrix construction, split, transpose, determinant and multiplication use the authored row or column order. Transformation Matrix accepts the current eight enum values, including inverses. Model and View use the particle's camera-relative surface frame and the host view. Projection uses the Minecraft projection matrix. Use Absolute World Position when the world origin matters. Object supplies position and scale. A billboard uses its particle frame. Renderer world bounds are unavailable. Camera width and height are orthographic extents and return zero in perspective.

**Screen reads.** Scene Color requires a transparent material and the host scene copy. Scene Depth supports raw, eye and linear 01 outputs. Scene Depth Difference also consumes a position. Derivatives and framebuffer access require fragment outputs. Fog reads the active material fog at the surface. An explicit object-position input samples the host scene fog at the transformed point, before volume and aerial composition. Density is one minus transmission. The color alpha is density. Disabling host fog gives zero color and density. The normal output fog pass still applies, so avoid mixing the same fog into the color twice.

**Height and noise.** Parallax Occlusion Mapping traces 1–128 steps, interpolates the first crossing and fades with LOD. Supply a height channel, tangent frame, amplitude in centimeters and positive primitive dimensions. Its UV and pixel depth offset are numeric outputs. The node alone does not write fragment depth. Triplanar currently projects color. Gather Texture 2D reads the red channel of four base-level texels. Noise Sine Wave uses a deterministic per-component hash. Procedural noise patterns and blackbody temperature approximations may differ from source renders.

**Textures.** See [static texture atlases](TextureAtlases.md) for 2D arrays, 3D textures and cubemaps, including non-readable uncompressed RGBA8 sources on supported editor devices. These routes require RGBA8-compatible data and at most 16,777,216 texels per atlas including mip levels. Bake HDR or signed values explicitly before using those routes.

## Coverage boundaries

The Shader Graph 17.6.0 inventory separates 141 direct library routes, 36 bounded routes and 27 routes requiring a host snapshot. The five contextual classes and one hidden reflection probe form separate groups. Counts describe export paths. A graph can still depend on an unsupported master block, unavailable resource or incompatible render stage.

For UI Toolkit, export [one UI draw](UiSnapshots.md) per material variant. For Terrain, Custom Render Texture (CRT), source lighting, XR eye index, mesh deformation and resident virtual textures, prepare [host inputs](HostInputs.md). The exporter accepts the URP UI Toolkit target and the CRT Base Color / Alpha pass. CRT feedback uses an explicitly supplied previous texture. A scene or particle renderer does not acquire a live UI panel, a Terrain renderer or an automatic feedback loop. Pipeline-specific master stacks remain subject to the active target checks in the [exporter guide](README.md).

Terrain nodes can supply data to a compatible surface graph. URP and HDRP Terrain Lit master stacks are unsupported. The exporter rejects unresolved active targets and sub-targets. Terrain texture kind, virtual texture LOD and address mode must use the serialized integer choices when present.

## Offline checks

Run from this package directory with Python 3.10+, ModernGL, a desktop GL 3.3 context and the Unity 6 Windows editor files. The Aurora probe also uses NumPy, Pillow and the [HLSL tools](CustomFunctions.md). Choose a new output directory outside the Unity project. The numerical fixtures use synthetic slot values and read the installed HalfAngle subgraph from Shader Graph 17.6.0.

```powershell
$data = Join-Path $env:UNITY_EDITOR_ROOT 'Data'
$package = Join-Path $data 'Resources/PackageManager/BuiltInPackages/com.unity.shadergraph'
$out = New-Item -ItemType Directory -Path (Join-Path $env:TEMP ('sg-' + [guid]::NewGuid()))
python Tests/node_inventory.py $package "$out/nodes.json" --markdown "$out/nodes.md"
python Tests/check_nodes.py $data "$out/numeric"
python Tests/check_atlas.py $data "$out/atlas"
python Tests/check_ui.py $data "$out/ui"
python Tests/check_bindings.py $data "$out/bindings"
python Tests/check_aurora.py $data "$out/aurora"
```

Set `UNITY_EDITOR_ROOT` to the folder containing Unity.exe. For a targeted check append, for example, `--only pomDepth varyingVertexIDNode recursive` to the numeric command. The probe compiles the package's editor sources with Unity's Roslyn and runs the guarded test entry point on Mono. Numerical checks compile the exported fragment code, supply controlled host inputs and read floating-point pixels. Interpolator cases also link the emitted vertex functions. Negative cases require the expected diagnostics. The Aurora fixture exports a material with a time-dependent Custom Function and checks additive output over two frames. It has no particle emitter.

The inventory indexes declarations and serialized instances. The numerical probes exercise selected expressions and failure paths. Neither run imports every sample into a live Unity project or verifies source-engine visual parity.

The binding probe checks target references, UI settings, node choices and skin texel arrays entirely in managed code. For an individual diagnostic, append `--only skin-zero` to its command. Native Texture2D readback requires Unity.

## Installed package examples

For an installed Unity editor, point `DATA` at its `Editor/Data` directory. Use a fresh directory for each probe.

```text
python tools/unity/Tests/check_package_graphs.py DATA OUT --only Expression
python tools/unity/Tests/check_pipeline_buffers.py DATA OTHER_OUT
```

Omit `--only Expression` to select URP Lit and Unlit NodeReference examples with at least one edge without external asset, property, keyword, sampler, gradient, subgraph or custom-function dependencies. The probe selects Gamma explicitly and links emitted fragment programs against a synthetic vertex interface. It needs the same offline HLSL tools as [custom functions](CustomFunctions.md). The pipeline probe checks diagnostics and reads back both screen origins against known buffer values. Neither test opens the source editor or compares its framebuffer. See the [additional serialized types](ShaderGraphCoverage.md#additional-serialized-types) for the distinction between menu entries and types observed in package assets.

### Project color space

Re-export when switching between Gamma and Linear. The exporter reads the active project setting, applies the sRGB transfer to ordinary picker values in Linear projects and converts modern HDR picker values to sRGB in Gamma projects. Shader Graph versions 0 and 2 of the HDR color property pass the authored value through. Legacy version 0 color nodes use the ordinary picker rule. RGB conversion preserves alpha and does not clip values above 1. This behavior applies to graph constants and color properties, including material overrides. Generic vector properties retain their numeric components.

For color textures and packed array atlases, `metadata.srgb` describes whether the receiver should decode the sampled RGB. In a Gamma project it stays false even when the source texture is marked sRGB. Linear projects request decoding for sRGB color inputs. Keep data maps such as joint indices and weights uncompressed with sRGB disabled in both project modes.

To check texture export in Unity, copy [GraphTextureChecks.cs](Tests/Fixtures~/GraphTextureChecks.cs) beside the exporter scripts in the same Editor assembly in a disposable project. Run the editor with a graphics device, `-batchmode -executeMethod LumenFx.UnityExport.GraphTextureChecks.Run -quit`. The fixture checks joint and weight maps with Read/Write toggled independently, including padding, zero weights and invalid indices. It also inspects atlas metadata. Check both color spaces in separate runs.

Use `python tools/unity/Tests/check_colors.py DATA OUT` with a fresh output directory for an offline regression check against reference values captured from URP Unlit. It does not start Unity.

### Verifying active outputs

An edge inside a preview island does not drive the material. The probe counts original Master Stack connections separately. With `--branches` it routes each disconnected terminal to Base Color in memory, testing one output at a time. For matrices it extracts the first row. These temporary wires are test inputs only. The original files and normal exporter stay unchanged.

For the installed 17.6.0 samples, save the [example light capture](HostInputs.md#urp-main-light-for-custom-functions) as `HOST.lfxhost.json` and run from the repository root. Each output path must be new. The extended and terminal probes link the generated vertex and fragment stages with the sprite wrapper. The surface probe also enables the four deferred surface outputs.

```text
python tools/unity/Tests/check_package_graphs.py DATA EXT --extended --host HOST.lfxhost.json
python tools/unity/Tests/check_package_graphs.py DATA WIRES --branches --host HOST.lfxhost.json
python tools/unity/Tests/check_package_graphs.py DATA LIT --extended --surface --only ProceduralBrick
python tools/unity/Tests/check_package_pixels.py EXT
```

To check another serialized target of a multi-pipeline sample, pass `--extended --only BranchOnRP CustomInterpolatorNdotL --target hdrp --host HOST.lfxhost.json` to the package probe and `--target hdrp` to the pixel probe. Use `builtin` for the Built-in pipeline. The pixel probe uses NumPy and ModernGL. It checks 16×16 floating-point RGBA samples, the upward light shown above and the installed HDRP pre-exposure setting of 1. The Built-in Lit check aligns the surface normal with the preview light. URP and Built-in Unlit ignore HD-only emission. HD Unlit retains the connected emission input.

Numeric expressions of at least 8,192 characters are stored once in their owning stage and reused. Single expanded expressions are limited to 256 Ki characters and each stage has a 512 Ki character budget for temporaries. Split or bake oversized branches before exporting.
