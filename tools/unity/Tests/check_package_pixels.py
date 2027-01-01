"""Read back two installed multi-target samples with an upward host mainDirection."""
import argparse
from pathlib import Path

import moderngl
import numpy as np

from check_package_graphs import expand_imports


SIZE = 16
INPUTS = """
out vec2 effectUV;
out vec2 effectUV1;
out vec3 effectPosition;
out vec4 effectColor;
out vec4 effectParticle;
out vec4 effectCustom;
void main() {
    vec2 p = vec2(gl_VertexID == 1 ? 3 : -1, gl_VertexID == 2 ? 3 : -1);
    gl_Position = vec4(p, 0, 1);
    effectPosition = vec3(0, 0, -2);
    effectUV = effectUV1 = p * 0.5 + 0.5;
    effectColor = effectParticle = effectCustom = vec4(1);
"""
NORMALS = """
    lfxVertexMaterialNormal = gl_VertexID == 0 ? vec3(0,0,-1)
        : gl_VertexID == 1 ? vec3(0,0,1) : normalize(vec3(0,1,-1));
"""
APPLY_BASIS = """
    lfxVertexMaterialTangent = vec3(1,0,0);
    lfxVertexMaterialBinormal = cross(lfxVertexMaterialNormal,lfxVertexMaterialTangent);
    lfxVertexMaterialBasisDeterminant = 1;
    lfxVertexPreSkinnedPosition = vec3(0);
    gl_Position.xyz += lfx_material_vertex_current(effectPosition, vec3(0));
"""


def sample(ctx, fbo, directory, name, target):
    interpolate = name == 'CustomInterpolatorNdotL'
    vs_file = directory / (name + '.vsh')
    vs = vs_file.read_text(encoding='utf8') if vs_file.is_file() else '#version 330\n'
    fs = (directory / (name + '.fsh')).read_text(encoding='utf8')
    normals = NORMALS + APPLY_BASIS if interpolate else ''
    if name == 'BranchOnRP' and target == 'builtin':
        # The Built-in variant is Lit. Face the probe directly towards its key light.
        normals = 'lfxVertexMaterialNormal = normalize(vec3(0.35,0.35,0.85));\n' + APPLY_BASIS
    vertex = expand_imports(vs) + INPUTS + normals + '}'
    program = ctx.program(vertex_shader=vertex, fragment_shader=expand_imports(fs))
    buffers = []
    for index, block in enumerate(['EffectFrame', 'MaterialView']):
        if block in program:
            program[block].binding = index
            buffer = ctx.buffer(bytes(program[block].size))
            buffer.bind_to_uniform_block(index)
            buffers.append(buffer)
    vao = ctx.vertex_array(program, [])
    fbo.use()
    fbo.clear(-1, -1, -1, -1)
    vao.render(vertices=3)
    actual = np.frombuffer(fbo.read(components=4, dtype='f4'), dtype='f4').reshape(SIZE, SIZE, 4)
    vao.release()
    for buffer in buffers:
        buffer.release()
    program.release()

    expected = np.ones_like(actual)
    if interpolate:
        # Facing the light, facing away, then aligned with the half-vector.
        # The three vertex intensities are 0.5 + 2^-48, 0 and saturated 1.
        y, x = (np.indices((SIZE, SIZE)) + 0.5) / (2 * SIZE)
        if target == 'builtin':
            # The sample uses an authored (0.7, 0.7, 0.7) fallback in this branch.
            expected[:, :, :3] = (0.35 * x)[:, :, None]
        else:
            expected[:, :, :3] = ((1 - x - y) * (0.5 + 2**-48) + y)[:, :, None]
            if target == 'hdrp':
                # This sample explicitly wires both Base Color and Emission in HD Unlit.
                expected[:, :, :3] *= 2
    else:
        expected[:, :, :3] = {'urp': [0, 1, 0.0681729], 'builtin': [1, 0.8361742, 0],
                              'hdrp': [0, 0.375227, 1]}[target]
    np.testing.assert_allclose(actual, expected, atol=2e-5, rtol=0)
    print(name, actual.size, float(np.abs(actual - expected).max()))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=Path, help='Output from check_package_graphs.py --extended')
    samples = ('BranchOnRP', 'CustomInterpolatorNdotL')
    parser.add_argument('--only', choices=samples, nargs='+')
    parser.add_argument('--target', choices=['urp', 'builtin', 'hdrp'], default='urp')
    args = parser.parse_args()
    context = moderngl.create_standalone_context(require=330)
    print(context.info['GL_RENDERER'])
    target = context.simple_framebuffer((SIZE, SIZE), components=4, dtype='f4')
    for item in args.only or samples:
        sample(context, target, args.directory, item, args.target)
