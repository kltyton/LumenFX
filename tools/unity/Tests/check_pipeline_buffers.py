"""Read back the pipeline host probe and check channel mappings on a 2x2 target."""
import argparse
from pathlib import Path
import re
import subprocess

import moderngl
import numpy as np

from check_nodes import build, FOG, PACKAGE


def run(folder, only):
    gl = moderngl.create_standalone_context(require=330)
    print(gl.info["GL_RENDERER"])
    output = gl.simple_framebuffer((2, 2), components=4, dtype="f4")
    output.use()
    common = (PACKAGE/'Editor/LumenFxShaderGraphCompiler.cs').read_text(encoding='utf8')
    screen = re.search(r'"(vec2 lfx_sg_screen_uv\(\) {[^"]+})"', common).group(1)
    attachment = (FOG.parent/'material_scene_color.glsl').read_text(encoding='utf8')
    vs = """#version 330
void main(){gl_Position=vec4(gl_VertexID==1?3:-1,gl_VertexID==2?3:-1,0,1);}"""
    a = np.arange(16, dtype='f4').reshape(2, 2, 4)/18
    b = 1-a
    normal = np.array([.8, .5, .9, 1], dtype='f4')
    motion = np.array([.625, .4, 0, 1], dtype='f4')
    for name in only:
        for inverted in (False, True):
            source = (folder / (name+'.fsh')).read_text(encoding='utf8')
            inputs = """const vec4 Geometry=vec4(.5),CameraUp=vec4(.5),MaterialCamera=vec4(.125);
const vec4 CameraRight=vec4(FLIP);
#define LFX_SCENE_COLOR 1
""".replace('FLIP','0.0' if inverted else '1.0')+screen+'\n'+attachment+'\n'
            prog = gl.program(vertex_shader=vs, fragment_shader=source.replace('out vec4 outColor;', inputs+'out vec4 outColor;'))
            bound = []
            def bind(uniform, values):
                image = np.broadcast_to(values, a.shape).copy()
                tex = gl.texture((2, 2), 4, image.tobytes(), dtype='f4')
                prog[uniform].value = len(bound)
                tex.use(len(bound))
                bound.append(tex)
            if name == 'live':
                bind('LfxSceneColor', a)
                expected = a.copy()
                expected[:, :, :3] = a[:, :, :3]**4*2.5
            else:
                for slot, values in [(0, a), (1, normal), (2, motion), (5, b), (3, b)]:
                    if 'Sampler'+str(slot) in prog:
                        bind('Sampler'+str(slot), values)
                expected = np.ones_like(a)
                expected[:, :, :3] = (.7*a[:, :, :3]+.3*b[:, :, :3])*.5+[.85, -.4, .8]
                if inverted:
                    expected = expected[::-1]
            gl.vertex_array(prog, []).render(vertices=3)
            result = np.frombuffer(output.read(components=4, dtype='f4'),dtype='f4').reshape(a.shape)
            np.testing.assert_allclose(result, expected, rtol=0, atol=2e-6)
            print('PASS', name, inverted, np.abs(result-expected).max())
            for tex in bound:
                tex.release()
            prog.release()


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('data', type=Path)
    cli.add_argument('out', type=Path)
    cli.add_argument('--readback-only', action='store_true')
    cli.add_argument('--only', nargs='+', choices=['live','screen'], default=['live','screen'])
    args = cli.parse_args()
    data, out = args.data.resolve(), args.out.resolve()
    if not args.readback_only:
        out.mkdir(parents=True)
        cmd, env = build(data, out, 'LumenFxShaderGraphHostTests.cs', ('LUMENFX_HOST_TESTS',))
        subprocess.run([*cmd, data, out, '--pipeline'], env=env, cwd=out, check=True)
    run(out, args.only)
