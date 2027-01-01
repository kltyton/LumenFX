# SPDX-License-Identifier: GPL-3.0-or-later
"""Background-only executable fixture for the external material compiler."""
from pathlib import Path
import sys
import json

import bpy

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import lumenfx_blender as addon
from lumenfx_blender.shader_graph import ShaderGraph

folder = Path(sys.argv[-1])
assert bpy.app.background and folder.is_dir()
addon.register()
try:
    mat = bpy.context.object.active_material
    tree = mat.node_tree
    add = tree.nodes.new
    connect = tree.links.new
    shader = tree.nodes.get("Principled BSDF")
    image = bpy.data.images.new("Generated", width=2, height=2, float_buffer=True)
    image.pixels[:] = [1,0,0,.25, 0,1,0,.5, 0,0,1,.75, 1,1,1,1]
    image.alpha_mode = 'STRAIGHT'
    tex = add("ShaderNodeTexImage")
    tex.image = image
    tex.interpolation = "Closest"
    uv = add("ShaderNodeTexCoord")
    mapping = add("ShaderNodeMapping")
    mapping.inputs["Location"].default_value[0] = .5
    connect(uv.outputs["UV"], mapping.inputs[0])
    connect(mapping.outputs[0], tex.inputs[0])
    connect(tex.outputs["Color"], shader.inputs["Base Color"])
    connect(tex.outputs["Alpha"], shader.inputs["Alpha"])
    normal = add("ShaderNodeNormalMap")
    normal.inputs["Color"].default_value = [.5,.5,1,1]
    connect(normal.outputs[0], shader.inputs["Normal"])
    shader.inputs["Metallic"].default_value = .3
    shader.inputs["Emission Strength"].default_value = .5
    shader.inputs["Emission Color"].default_value = [0,0,1,1]
    def export(key):
        path = folder/(key+".lfxgraph")
        status = bpy.ops.export_scene.lumenfx_graph(filepath=str(path), effect_id="lab:"+key)
        assert status == {"FINISHED"}
        return json.loads(path.read_bytes())
    graph = export("coated")
    ops = [n["op"] for n in graph["nodes"]]
    assert ops.count("tex2d")==1 and "unpack_normal" in ops and "surface_light" in ops
    shader.inputs["Coat Weight"].default_value = .25
    original = (folder/"coated.lfxgraph").read_bytes()
    try:
        ShaderGraph("lab:coated").save(mat,folder/"coated.lfxgraph")
    except ValueError as e:
        assert "Coat Weight" in str(e)
    else:
        raise AssertionError("Ignored coat")
    assert original == (folder/"coated.lfxgraph").read_bytes()
    out = tree.nodes.get("Material Output")
    glow = add("ShaderNodeEmission")
    connect(glow.outputs[0],out.inputs["Surface"])
    sep = add("ShaderNodeSeparateXYZ")
    connect(uv.outputs["UV"],sep.inputs[0])
    op = add("ShaderNodeMath")
    op.operation = "MULTIPLY"
    op.use_clamp = True
    op.inputs[1].default_value = 2
    connect(sep.outputs["Y"],op.inputs[0])
    ramp = add("ShaderNodeValToRGB")
    ramp.color_ramp.elements[0].color = [1,0,0,1]
    ramp.color_ramp.elements[1].color = [0,0,1,1]
    connect(op.outputs[0],ramp.inputs[0])
    connect(ramp.outputs["Color"],glow.inputs["Color"])
    glow.inputs["Strength"].default_value = 2
    export("ramp")
    blend = add("ShaderNodeMix")
    blend.data_type = "RGBA"
    live = [s for s in blend.inputs if s.enabled]
    live[0].default_value = .25
    connect(tex.outputs["Color"],live[1])
    connect(ramp.outputs["Color"],live[2])
    connect(next(s for s in blend.outputs if s.enabled),glow.inputs["Color"])
    export("mixed")
    # Each effect has its own asset namespace below textures/vfx.
    a,b = [list((folder/"assets/lab/textures/vfx"/name).glob("*.png")) for name in ("coated","mixed")]
    assert len(a)==len(b)==1 and a[0].name==b[0].name and a[0].read_bytes()==b[0].read_bytes()
    print("PASS active output / sampler reuse / normal / opacity / failure preservation / UV / math / ramp / mix")
finally:
    addon.unregister()
