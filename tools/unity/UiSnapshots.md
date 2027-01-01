# UI Toolkit draws in a Shader Graph material

The exporter compiles a saved URP **UI Toolkit** graph into a material for one draw type. One panel can render background, image, glyph runs and gradients using the same material. Export each required draw separately. Keep the source graph, the material and the file described below together. The player receives the generated shaders and their texture resources.

## Minimal image draw

1. In the graph, connect **Render Type Branch** outputs Color and Alpha to the matching Base Color and Alpha master blocks. Leave the Texture input disconnected to use **Default Texture** behavior.
2. Add a Texture2D property with reference `_PanelImage`, assign the image on the material and keep the property available to the material. Bind an extracted panel region or the source atlas. For an atlas, set the scale and offset for that region.
3. Next to `Panel.shadergraph`, save `Panel.lfxhost.json`. The filename replaces the extension. Subgraphs use their root graph's snapshot.
4. Run **Validate**, then export. When a draw uses more than one material or atlas region, save a separate graph and snapshot for each variant.

```json
{
  "version": 1,
  "ui": {
    "renderType": "texture",
    "texture": "_PanelImage",
    "tint": [1, 0.9, 0.8, 1],
    "opacity": 0.75,
    "forcedGamma": false,
    "premultiplied": false,
    "skipGammaConversion": false,
    "uv": [1, 1, 0, 0],
    "layout": [1, 1, 0, 0],
    "textureChannel": 0,
    "layoutChannel": 0
  }
}
```

The shared [host snapshot](HostInputs.md) can include other sections. Use actual material property references for each texture. Missing fields required by the selected output, a missing texture, an ambiguous property or an invalid draw type stops export. Unused draw branches can stay unbound.

## Coordinates and coverage

| Node or setting | Source |
|---|---|
| Element Layout UV | `layout` applies `input.xy * scale.xy + offset.xy` to `layoutChannel`. |
| Element Texture UV | `uv` applies the same transform to `textureChannel`. Both channels default to 0 and accept integer indices 0 through 7. |
| Element Texture Size | Width, height and reciprocal sizes come from mip 0 of the bound `texture`. A region of an atlas still reports the atlas dimensions. |
| Element Tint | `tint` is straight RGBA in the draw's working color space. Leave element opacity separate. |
| Element Opacity | `opacity` is a number in [0, 1]. With Automatic Opacity enabled, the target multiplies final alpha by this value once. Disable that target setting when graph code already handles opacity. |
| Is Forced Gamma | `forcedGamma` records the source draw flag. The exporter uses its standard linear-to-sRGB function when enabled. |
| Optional clipping | Set `clipTexture` to a Texture2D containing baked clip coverage in alpha. The shader samples layout UV and multiplies the final alpha by that value. |

The UI target is transparent and two-sided with depth writes off. The material renders in LumenFX space. UI hierarchy, layout, stencil traversal, font shaping, hit testing and live panel updates remain in Unity. Provide the layout or glyph geometry and the appropriate UV streams. Bake rounded edges, stencil masks and other unsupported panel coverage before export.

An omitted Automatic Opacity setting uses Unity's enabled default. The compiler reports broken target-data references, duplicate UIData records and non-Boolean `m_AutomaticOpacity` values. Repair the target in Shader Graph before exporting again.

## Draw selection

**Render Type** returns one true output for the selected draw. **Render Type Branch** evaluates the corresponding connected RGBA input or uses its default. Its RGB and alpha outputs are separate. A standalone Default node evaluates to white on a different draw type, as in the inactive Unity branch.

| `renderType` | Port | Default when unconnected |
|---|---:|---|
| `solid` | 0 | **Default Solid** uses straight tint. |
| `texture` | 1 | **Default Texture** samples `texture`. With `forcedGamma` it converts RGB unless `skipGammaConversion` is true. With `premultiplied` it divides RGB by alpha above 0.001, then applies tint. Both optional flags default to false. Connected UV and tint inputs override the snapshot. |
| `sdfText` | 2 | **Default SDF Text** reads distance from glyph alpha. Supply a positive `sdfScale` in atlas texels. See the style fields below. |
| `bitmapText` | 3 | **Default Bitmap Text** combines tint RGB with tint alpha times glyph alpha. Both text nodes can take a connected tint. |
| `gradient` | 4 | **Default Gradient** reads a baked RGBA image from `gradientTexture` at texture UV, applies forced gamma if requested and multiplies by tint. Bake the resolved SVG gradient without the tint. |

**Sample Element Texture** reads `texture` using its authored UV inputs. The first four UV ports are 0–3 with outputs 10–13. Additional zero-based sample indices `i` use `1000+i` for UV and `2000+i` for output. Set the sample count to 1–32. Connect **Sampler State** directly to port 5 for an override. In LOD mode, port 4 supplies the mip level. Vertex reads require that mode. Raw samples use forced gamma, without automatic tint or conversion from premultiplied alpha. To use the draw UV, connect **Element Texture UV**.

## Glyph style

Supply resolved glyph parameters, after applying text style, atlas scale and weight. `dilateTexels` offsets the reconstructed boundary. `sharpness` adjusts the derivative-based smoothing width and must be greater than −1. Both default to zero. A positive `outlineWidth` specifies half the stroke width in texels and requires `outlineColor`. To enable a shadow, specify `underlayColor` and `underlayOffset` in texels, with optional nonnegative `underlaySoftness`. Colors use straight RGBA. The shader composites in premultiplied space and returns straight RGBA. The edge filter approximates Unity's resolved glyph appearance. It cannot recover a TextCore style table from an atlas.

## Offline verification

Run `python Tests/check_ui.py <Unity-Editor-Data> <new-output-directory>` with the prerequisites in [Shader Graph verification](ShaderGraph.md). Select cases with `--only ui-automatic ui-manual ui-mask`. The probe uses exported fragment shaders and known GPU textures, checks floating-point pixel values and verifies failures for missing bindings, unsupported targets and invalid ports. It bypasses Unity's native AssetDatabase. Compare source panel captures separately before relying on visual parity.
