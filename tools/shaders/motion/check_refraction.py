"""Standalone GPU check of the pack's fragment shaders and LumenFX scene-copy encoding."""
from pathlib import Path
import re
import struct
import moderngl as gl
import numpy as np

ROOT = Path(__file__).resolve().parents[3]
RUNTIME = ROOT / "common/src/main/resources/assets/lumenfx/shaders"
EXAMPLE = ROOT / "examples/gpu-motion-pack/assets/lfx_motion/shaders/core"
SIZE = 128
VERTEX = """#version 330
out vec2 effectUV;
out vec4 effectColor;
void main() {
    effectUV = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
    gl_Position = vec4(effectUV * 2.0 - 1.0, 0.0, 1.0);
    effectColor = vec4(1.0);
}
"""


def source(path, **defines):
    text = re.sub(r'#moj_import <lumenfx:([^>]+)>',
                  lambda m: (RUNTIME / 'include' / m[1]).read_text(encoding='utf8'),
                  path.read_text(encoding='utf8'))
    flags = ''.join(f'#define {key} {value}\n' for key, value in defines.items())
    return text.replace('#version 330\n', '#version 330\n' + flags, 1)


def block(ctx, program, name, slot, floats):
    program[name].binding = slot
    buffer = ctx.buffer(reserve=program[name].size)
    buffer.clear()
    buffer.write(struct.pack(f'={len(floats)}f', *floats))
    buffer.bind_to_uniform_block(slot)
    return buffer


def exercise(ctx, gamma, flip):
    dims = SIZE, SIZE
    yy, xx = np.mgrid[:SIZE, :SIZE]
    image = np.stack([.16 + xx / (SIZE * 1.5), .15 + yy / (SIZE * 1.5),
                      .24 + .51 * ((xx // 8 + yy // 8) % 2), np.ones_like(xx)], axis=2).astype('f4')
    original = ctx.texture(dims, 4, image.tobytes(), dtype='f4')
    original.filter = gl.NEAREST, gl.NEAREST
    encoded = ctx.texture(dims, 4, dtype='f1')
    encoded.repeat_x = encoded.repeat_y = False
    encoded.filter = gl.LINEAR, gl.LINEAR
    target = ctx.texture(dims, 4, dtype='f4')
    copy = ctx.framebuffer([encoded])
    stage = ctx.framebuffer([target])
    encode = ctx.program(vertex_shader=source(RUNTIME / 'post/fullscreen.vsh'),
                         fragment_shader=source(RUNTIME / 'post/scene_color_copy.fsh',
                                                LFX_SCENE_COLOR_SOURCE_SRGB=gamma))
    encode['SceneSampler'].value = 0
    encoder = ctx.vertex_array(encode, [])
    program = ctx.program(vertex_shader=VERTEX, fragment_shader=source(
        EXAMPLE / 'refraction.fsh', LFX_SCENE_COLOR=1, LFX_PARTICLE_GAMMA_TARGET=gamma))
    program['LfxSceneColor'].value = 0
    view = block(ctx, program, 'EffectView', 1, [1, 0, 0, flip, 0, 1, 0, 1 / SIZE, 0, 0, 0, 1 / SIZE])
    camera = block(ctx, program, 'MaterialView', 2, [0, 0, 0, 0, 0, 0, 1, 0])
    frame = block(ctx, program, 'EffectFrame', 0, [0] * 8)
    lens = ctx.vertex_array(program, [])

    def render(t, pixels):
        copy.use()
        original.use(0)
        encoder.render(vertices=3)
        stage.use()
        encoded.use(0)
        target.write(image.tobytes())
        frame.write(struct.pack('=8f', t, 0, 0, 0, pixels, 2.8, 5.7, 1))
        ctx.enable(gl.BLEND)
        ctx.blend_func = gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA
        lens.render(vertices=3)
        ctx.disable(gl.BLEND)
        return np.frombuffer(target.read(), 'f4').reshape(SIZE, SIZE, 4)[:, :, :3]

    mask = ((xx + .5) / SIZE - .5) ** 2 + ((yy + .5) / SIZE - .5) ** 2
    inside, outside = mask < .025, mask > .243
    original_rgb = image[:, :, :3]
    assert np.array_equal(render(0, 0), original_rgb), 'Disabled lens modified the scene'
    early, late = render(0, 4.5), render(.35, 4.5)
    assert np.isfinite(early).all() and np.array_equal(early[outside], original_rgb[outside])
    moved = np.mean(np.abs(early[inside] - original_rgb[inside]))
    temporal = np.mean(np.abs(early[inside] - late[inside]))
    assert moved > .035 and temporal > .035, (moved, temporal)
    # A blue-only background edit must propagate through the lens, preserving red and green.
    image[:, :, 2] = .47
    original.write(image.tobytes())
    changed = render(0, 4.5)
    assert np.array_equal(changed[:, :, :2], early[:, :, :2])
    assert np.max(np.abs(changed[:, :, 2][inside] - .47)) < .014
    print(f'PASS gamma={gamma} flip={flip} mean_delta={moved:.5f} temporal={temporal:.5f} live_scene=yes')
    # Keep a valid draw target bound while releasing the per-case framebuffers.
    ctx.detect_framebuffer(0).use()
    for resource in (encoder, lens, encode, program, view, camera, frame, stage, copy, original, encoded, target):
        resource.release()


def main():
    ctx = gl.create_standalone_context(require=430)
    print(ctx.info['GL_RENDERER'], ctx.info['GL_VERSION'])
    for shader in ('edge', 'spray', 'refraction'):
        program = ctx.program(vertex_shader=VERTEX,
                              fragment_shader=source(EXAMPLE / f'{shader}.fsh', LFX_SCENE_COLOR=0))
        program.release()
    for gamma in (0, 1):
        for flip in (0, 1):
            exercise(ctx, gamma, flip)
    assert ctx.error == 'GL_NO_ERROR'
    ctx.release()


if __name__ == '__main__':
    main()
