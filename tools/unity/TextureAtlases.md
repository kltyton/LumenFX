# Static array, volume and cube textures

A Unity export can use a static Texture2DArray, Texture3D or Cubemap via a material property, an asset node or the sample node's texture slot. Connect `Sample Texture 2D Array`, `Sample Texture 3D`, `Sample Cubemap` or `Sample Raw Cubemap` to the active material. To override the asset sampler connect a Sampler State node directly. Check that the material has the intended property assigned, including inside nested subgraphs.

## Prepare the source

1. With **Read/Write** disabled, use an editor graphics device with [asynchronous GPU readback](https://docs.unity3d.com/6000.0/Documentation/ScriptReference/Rendering.AsyncGPUReadback.Request.html) and uncompressed `R8G8B8A8_UNorm` or `R8G8B8A8_SRGB` data. For other formats or a graphics-free batch, enable **Read/Write**. Bake a procedural or render-target source to a static asset. Use values in [0,1]. For signed data, remap to this range before export and undo the remap in the graph. HDR or non-finite input is rejected.
2. Choose explicit LOD for a vertex sample. The array fragment path can use implicit derivatives, LOD, bias or gradients. A 3D sample uses implicit derivatives or LOD. Cube sampling uses the supplied LOD. Raw cube input is a direction. The reflected version takes the view vector and surface normal.
3. Export normally. Keep the PNG, texture metadata and generated shaders together. Do not rescale, compress lossily, flip, or generate a replacement mip pyramid for the atlas. The export binds one 2D sampler per distinct source, reused by other samples of that source in the same material. A scene probe or runtime-updated texture needs an explicit bake.

## Layout and accuracy

The exporter queues the mip chain for a non-readable asset together and waits for it during offline export. It checks the dimensions and byte counts before packing. It leaves the importer unchanged. GPU readback uses the original byte format to preserve the [sampling color space](ShaderGraph.md#project-color-space). A failed or incomplete readback reports the mip instead of writing a partially populated atlas.

The offline converter writes RGBA8 at each original mip, in ascending order of level, slice or face, row and column. The cube order is +X, −X, +Y, −Y, +Z, −Z. A volume shrinks in all three axes. Array depth and the six cube faces stay fixed. The total texel budget is 16,777,216 per source, including all levels, with a maximum of 16 levels. Reduce layers or resolution before exporting if the diagnostic names that budget.

The generated GLSL retrieves exact texels from level zero of the packed image. Point, linear and mip interpolation are implemented inside the original layer bounds. 3D interpolation includes the adjacent slice. Cube filtering clamps to the selected face, so seams may differ from seamless cubemap filtering. Anisotropic filtering, virtual textures and native HDR precision are unavailable on this path. A trilinear volume sample can require 16 fetches. Keep large filtered samples out of long loops.

## Compare CPU and GPU atlas exports

To compare the GPU and CPU export paths in a disposable Unity project, copy [AtlasReadbackChecks.cs](Tests/Fixtures~/AtlasReadbackChecks.cs) into the same Editor assembly as the exporter. Use `-batchmode -executeMethod LumenFx.UnityExport.AtlasReadbackChecks.Run -quit` with a graphics device. It compares PNG bytes and sampling metadata, exercises mip and layer ordering, checks sampler reuse and rejects a non-readable floating-point array.

Run `python tools/unity/Tests/check_atlas.py <Unity-Editor-Data-directory> <new-output-directory>` from the repository root in the same environment as the [compiler probes](Tests/). The fixture sends a numbered synthetic atlas through generated GLSL and checks layer isolation, cubemap axes, reflection, mip selection and filtering. It also checks over-budget rejection. It does not exercise Unity's asset database, PNG round trip, or a live material. For an editor import check, assign different corner colors per plane and compare both Y boundaries and all six faces after export.
