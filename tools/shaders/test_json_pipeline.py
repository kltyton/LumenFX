"""Exercise real simulation and sprite shaders, including indirect dispatch output, on GL 4.3."""
import re
import numpy as np
import moderngl
from test_json_physics import HEADER, SOURCE, shader_source


def source(field):
    # Expand the same Java string constants used by the direct GL compiler.
    code = (SOURCE / "JsonGpuShaders.java").read_text(encoding="utf-8")
    def expand(key):
        body = code.split(f"String {key} = ", 1)[1].split('""";', 1)[0] + '"""'
        return "".join(x[3:-3] if x.startswith('"""') else expand(x)
                       for x in re.findall(r'""".*?"""|COMMON_[A-Z_]+', body, re.S))
    return HEADER + expand(field)


def main():
    ctx = moderngl.create_standalone_context(require=430)
    sim = ctx.compute_shader(source("SIM_STEP_BODY"))
    sprite = ctx.compute_shader(source("EMIT_SPRITES_BODY"))
    physics = ctx.compute_shader(shader_source())
    ctx.compute_shader(source("EMIT_RIBBONS_BODY")).release()
    try:
        check_compute(ctx, sim, sprite, physics, raster)
        assert ctx.error == "GL_NO_ERROR"
    finally:
        for obj in (sim, sprite, physics):
            obj.release()
        ctx.release()


def raster(ctx, out, command):
    draw = ctx.program(vertex_shader="""#version 430 core
        in vec4 particle;
        void main() {
            vec2 quad[6]=vec2[6](vec2(-1,-1),vec2(1,-1),vec2(1,1),vec2(-1,-1),vec2(1,1),vec2(-1,1));
            gl_Position=vec4(particle.xy+quad[gl_VertexID]*particle.w,0,1);
        }""", fragment_shader="""#version 430 core
        out vec4 frag;
        void main() {frag=vec4(0.25,0.5,1,1);}""")
    vao = ctx.vertex_array(draw, [(out, "4f 176x /i", "particle")])
    fb = ctx.simple_framebuffer((8, 8))
    fb.use()
    fb.clear(0, 0, 0, 0)
    vao.render_indirect(command, count=1)
    pixels = np.frombuffer(fb.read(components=4), "u1").reshape((-1, 4))
    assert (pixels[:, 2] == 255).all() and ctx.error == "GL_NO_ERROR"
    print(ctx.info["GL_RENDERER"], "PASS: 65-slot lease reset, birth, world force, packed sprite, indirect raster")
    for obj in (fb, vao, draw):
        obj.release()


def check_compute(ctx, sim, sprite, physics, draw=None):
    resources = []

    def buffer(value):
        obj = ctx.buffer(value)
        resources.append(obj)
        return obj

    emitter = np.zeros(32, "f4")
    emitter[[3, 7, 11, 12, 13, 14, 15, 19]] = 1.0
    emitter.view("u4")[20:28] = (0, 65, 0, 0, 1, 0, 7, 3)
    emit = buffer(emitter)
    definition = np.zeros(64, "f4")
    definition.view("u4")[44:48] = (65, 1, 1, 65537)
    definition.view("u4")[48:64] = (64, 64, 64, 0, 0, 0, 0, 64, 0, 0, 0, 0, 0, 0, 0, 128)
    defs = buffer(definition)
    curve = np.zeros((1024, 2), "f4")
    curve[64:640] = 1
    lut = buffer(curve)
    u = np.zeros(40, "f4")
    u[7] = 0.01
    u[11:32:4] = 100
    u.view("u4")[32:36] = [1, 2, 1, 0]
    ubo = buffer(u)
    ubo.bind_to_uniform_block(0)
    particles = buffer(np.full((66, 16), 42, "f4"))
    vf = buffer(bytes(16))
    simtiles = buffer(np.array([0, 0, 0, 64], "u4"))

    def dispatch(program, groups, buffers):
        for index, buf in enumerate(buffers, 1):
            buf.bind_to_storage_buffer(index)
        program.run(group_x=groups)
        ctx.memory_barrier()

    cfg = buffer(np.array([1, 0, 1, 0, .1, .4, 1, 0, 2, 1, 1, 0,
                           .1, .1, 10, 24, 0, 0, 1, 0, 0, 4, 0, 0, 0, 0, 0, 0], "f4"))
    tiles = buffer(bytes(16))
    nodes = buffer(bytes(96))
    step = buffer(bytes(160))
    def solve(index):
        control = u.copy()
        control.view("u4")[32:36] = (index, 0, 0, 0)
        step.write(control)
        step.bind_to_uniform_block(0)
        dispatch(physics, 1, [particles, emit, cfg, tiles, nodes])
        ubo.bind_to_uniform_block(0)

    solve(0)
    dispatch(sim, 2, [defs, emit, particles, lut, vf, simtiles])
    solve(1)
    solve(4)
    data = np.frombuffer(particles.read(), "f4").reshape((-1, 16))
    np.testing.assert_allclose(data[0, 5], .04, atol=1e-6)
    assert (data[1:65, 3] == -1).all() and (data[65] == 42).all()
    out = buffer(np.full((2, 48), -22, "f4"))
    command = buffer(np.array([6, 0, 0, 0, 0], "u4"))
    meta = buffer(np.array([0, 1, 0, 0], "u4"))
    pool = buffer(np.array([0, 0, 0, 1], "u4"))
    dispatch(sprite, 2, [defs, emit, particles, lut, pool, out, command, meta])
    assert np.frombuffer(command.read(), "u4").tolist()[:4] == [6, 1, 0, 0]
    data = np.frombuffer(out.read(), "f4").reshape((-1, 48))
    assert (data[1] == -22).all() and (data[0, 10:14] == 1).all()
    assert (data[0, :3] == 0).all() and data[0, 3] == 1
    if draw is not None:
        draw(ctx, out, command)
    first_record = data[0].copy()
    # A nonzero lease and pool above the former 14-bit slot limit. Only the last
    # lane is live. A byte/word offset mixup will corrupt either pool or a canary.
    lease, live = 11, 16385
    states = np.zeros((lease + live, 16), "f4")
    states[:,3] = -1
    states[-1] = np.frombuffer(particles.read(), "f4")[:16]
    states[-1,0] = 7.25
    emitter.view("u4")[20:28] = (lease, live, 0, live, 0, 0, 7, 1)
    emit.write(emitter)
    u.view("u4")[32:36] = [1, 1, 2, 0]
    ubo.write(u)
    commands = buffer(np.array([6,0,0,0, 6,0,0,0], "u4"))
    pools = buffer(np.array([0,1,0,0, 1,1,4,0], "u4"))
    work = buffer(np.array([0,(1<<14) | ((live-1)//64)], "u4"))
    dst = buffer(np.full((3,48), -22, "f4"))
    dispatch(sprite, 1, [defs,emit,buffer(states),lut,work,dst,commands,pools])
    assert np.frombuffer(commands.read(), "u4").tolist() == [6,0,0,0,6,1,0,0]
    records = np.frombuffer(dst.read(), "f4").reshape(-1,48)
    assert records[1,0] == 7.25 and (records[[0,2]] == -22).all()
    print("PASS: second pool, non-zero lease, slot 16384, two indirect commands and output guards")
    for obj in resources:
        obj.release()
    return first_record


if __name__ == "__main__":
    main()
