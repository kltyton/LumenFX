# Custom Function nodes in the Unity exporter

The exporter can translate pure HLSL functions from Shader Graph into LumenFX GLSL 330 material shaders. Use the regular **Validate** and **Export** commands. Material users only need the resulting pack and the normal LumenFX runtime.

## Editor requirements

The Custom Function path needs a Windows x64 host with Unity's installed `MonoBleedingEdge` compiler, `Tools/dxcompiler.dll` with SPIR-V support and `Tools/spirv-cross-c-shared.dll`. Keep all of the exporter’s `Editor/*.cs` files together. Other graph nodes do not start this toolchain. Editors missing the tools report which component is unavailable.

On first use, the exporter builds its own small C# worker in a private temporary directory. Each conversion runs in a separate process. DXC compiles a typed wrapper and the function to SPIR-V. The worker checks the optimized program and uses SPIRV-Cross to generate GLSL. The exporter maps the result back to graph ports and the existing material samplers. Unity binaries, HLSL files, include paths and compiler executables stay on the authoring machine.

## String mode

Create a Custom Function named `Shade`. Add the numeric inputs `RGB` (Vector 3) and `Gain` (Float), then the outputs `Tint` (Vector 3) and `A` (Float). Paste the following into **Body**.

```hlsl
$precision3 baseColor = lerp(RGB, RGB.zyx, Gain);
Tint = saturate(baseColor);
A = dot(Tint, 0.3333333);
```

Connect `Tint` to Base Color and `A` to Alpha. Input and output names must be unique HLSL identifiers. The exporter resolves `$precision` using the node, its incoming edges and the graph default. A Boolean port carries a numeric zero or one, consistent with the Shader Graph port declaration.

## File mode

Keep the same ports, change the source to **File**, and select a project HLSL asset. Enter the name `Shade` without a precision suffix. Define the selected entry point in the file. Place helpers in the file or in a nested, quoted include.

```hlsl
#ifndef MY_SHADE_INCLUDED
#define MY_SHADE_INCLUDED
#include "Common/Color.cginc"

void Shade_float(float3 c, float gain, out float3 tint, out float alpha)
{
    tint = Tinted(c, gain);
    alpha = tint.b;
}

void Shade_half(half3 c, half gain, out half3 tint, out half alpha)
{
    tint = Tinted(c, gain);
    alpha = tint.g;
}
#endif
```

For this example, create `Common/Color.cginc` alongside the selected file.

```hlsl
#pragma once
float3 Tinted(float3 color, float gain)
{
    return saturate(color * abs(gain));
}
```

The two example entry points use different alpha channels to make precision selection visible. Use the same channel in both functions if switching precision should leave alpha unchanged. Desktop GLSL 330 arithmetic uses 32-bit floats even when the source entry point is `_half`. There is no guarantee of native FP16 rounding.

Unity file GUIDs and legacy project paths are accepted. Resolve includes relative to the containing file, or use an explicit `Assets/` or installed `Packages/<name>/` path. Source files must use UTF-8 and the `.hlsl`, `.cginc` or `.cg` extension. Absolute paths, link traversal, escapes above the asset or package root, include cycles and dynamically constructed include names are rejected. Only file mode can include other files. Prefer conventional `#ifndef` guards with a valueless `#define`, or `#pragma once`. All literal includes are resolved before DXC runs, including those inside conditional branches. Treat the function as self-contained. The selected target defines `UNIVERSAL_PIPELINE_CORE_INCLUDED`, `BUILTIN_PIPELINE_CORE_INCLUDED` or `UNITY_HEADER_HD_INCLUDED`. If an HDRP function reads `SHADEROPTIONS_PRE_EXPOSITION`, the exporter reads the literal 0 or 1 from that project's HDRP configuration package. Missing or ambiguous values stop conversion. These symbols identify the chosen branch. They do not import Unity pipeline libraries or compile every keyword variant.

Use `#if`, `#elif`, `#ifdef`, `#ifndef`, `#else` and `#endif` for bounded conditional code. Each condition accepts up to 512 characters with up to 16 nested parentheses. Directives can nest 16 levels. Use identifiers, integer literals, `defined`, comparison and logical operators. The exporter checks inactive branches too. Token pasting, dynamic includes and line continuations are rejected. For the URP main light, see [captured light inputs](HostInputs.md#urp-main-light-for-custom-functions).

## Textures and sampling

Connect a Texture2D **property** to a Texture2D input called `Tex`, a Sampler State node to `S`, and a Vector 2 to `UV`. Set a Vector 4 output called `Out`. With both resource ports in struct mode, this body uses the texture’s own sampler and an independent explicit sampler.

```hlsl
Out = SAMPLE_TEXTURE2D(Tex.tex, Tex.samplerstate, UV)
    + Tex.SampleLevel(S, Tex.GetTransformedUV(UV), 1) * Tex.texelSize.x;
```

The bridge supplies `UnityTexture2D.tex`, `samplerstate`, `texelSize`, `scaleTranslate`, `GetTransformedUV`, `Sample`, `SampleLevel`, `SampleBias` and `SampleGrad`. The corresponding `SAMPLE_TEXTURE2D`, `_LOD`, `_BIAS` and `_GRAD` macros are available. Texture dimensions and UV scale/offset come from the material at export time. A texture sampled with two different states can create two material sampler bindings to one texture resource.

For bare Texture2D and SamplerState ports, use `Out = Tex.SampleLevel(S, UV, 2);`. Vertex functions need explicit LOD. Fragment-only derivatives and implicit LOD sampling produce an error when used in a vertex function.

## Boundaries and diagnostics

- Use 1–4 component values or square 2×2, 3×3 and 4×4 matrix ports. Declare all inputs first, then all outputs, in graph order within each group. Assign every output on every path. A matrix uses one location per row within the 24 input and 8 output locations. Every other port uses one location. An unconnected matrix defaults to identity. Connect the same matrix dimension on both sides. In HLSL use `mul(M,v)` for a matrix times a column vector. The bridge reassembles rows into GLSL columns automatically. Resource outputs, texture arrays, cubemaps and additional global resources have no bridge here.
- A fragment function can use `clip(value)` to reject pixels with a negative component. Vertex functions cannot clip. The exporter rejects UAVs, storage writes, atomics, direct `discard`, unbound resources, recursive calls, dynamic loops left in SPIR-V, unsupported global declarations and required GLSL extensions. A statically unrolled loop can compile if it fits the budgets. Unity pipeline macros such as scene color access require a separate supported graph input or an offline bake.
- A file can contain up to 128 KiB. The complete source tree can contain up to 256 KiB across 32 file visits and 12 nested files. Generated HLSL, SPIR-V and individual GLSL results each have a 512 KiB limit. The converter also limits each program to 8,192 SPIR-V instructions and 16 joined image/sampler pairs. The graph budget is 32 node-stage conversions and 512 Ki characters of generated helper code.
- Worker compilation has a 15-second deadline. Each shader conversion has an 8-second deadline. The exporter monitors process private memory with a 512 MiB threshold. This is a resource guard. Only open and export projects you trust.
- The in-memory cache lives for the current editor domain and holds at most 64 entries or two million GLSL characters. Keys cover source and transitive dependency contents, port signatures and ordering, precision, stage, worker source and both native tool binaries. Editing an include invalidates dependent functions even when the parent file stays unchanged.
- Diagnostics identify the graph, node, stage and output port. Source diagnostics retain the logical file and line when DXC supplies them. If a function signature fails at `LumenFX-ports.hlsl`, check the precision suffix, input order, bare-resource flags and output types. Failed conversion adds an export error before a material shader can be written.

## Offline checks

`Tests/LumenFxShaderGraphCustomTests.cs` is an opt-in executable. Compile it alongside `Editor/*.cs` using the installed Unity managed references and the `UNITY_EDITOR` and `LUMENFX_HLSL_TESTS` symbols. Pass the installed `Editor/Data` directory and a new scratch directory. Use `--matrices` as the third argument for the dedicated matrix checks or `--pipeline` for conditional compilation, main-light capture, clip and gradient diagnostics. Supplying the repository’s `material_fog.glsl` as a third argument exercises the full unlit fragment emitter. Alternatively pass a Shader Graph file and a function name as the third and fourth arguments to exercise one installed node with its authored slot defaults.

The executable tests the offline compiler, including resource pairing through a test binder. Importing a GUID-backed package asset, resolving a live Unity material and validating rendered output still require an editor host or an appropriate downstream renderer.

## Expression providers

`ExpressionNode` resolves its serialized `m_provider.rid` to an `ExpressionProvider` in the same record. It uses the same offline HLSL compiler, precision policy and emitted helpers as a string-backed custom function. The single result is slot 0. Inputs and output must match the declared `float`, `float2`, `float3` or `float4`. Expressions accept at most 4,096 characters. Statements, braces, preprocessor directives, comments and quoted strings are rejected. Use a [custom function](ShaderGraph.md) for typed multiple outputs or a file dependency.
