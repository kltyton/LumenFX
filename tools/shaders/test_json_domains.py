"""Direct GL checks for the production JSON particle and surface kernels. No game window."""
from pathlib import Path
import struct
import sys
import traceback

import moderngl
import numpy as np
from test_json_breaks_and_signals import signals
from test_json_medium import medium_source
from test_json_physics import run, shader_source
from test_json_transport import bind, plume


def physics(ctx, kernel, points, emitters, params, tiles, stages):
    guard = np.full((1, 16), 42., "f4")
    buffers = [ctx.buffer(reserve=160), ctx.buffer(np.vstack([points, guard])), ctx.buffer(emitters),
               ctx.buffer(np.array(params, "f4")), ctx.buffer(np.array(tiles, "u4")),
               ctx.buffer(np.zeros((len(points), 24), "f4"))]
    try:
        bind(buffers)
        for stage in stages:
            buffers[0].write(struct.pack("=28xf96x4I", .05, stage, 0, 0, 0))
            kernel.run(group_x=len(tiles))
            ctx.memory_barrier()
        result = np.frombuffer(buffers[1].read(), "f4").reshape(-1, 16)
        np.testing.assert_array_equal(result[-1], guard[0])
        assert np.isfinite(result[:, :7]).all()
        return result[:-1]
    finally:
        for buf in buffers:
            buf.release()


def header(count, mode, group=0, columns=1, table=0):
    return [count, mode, 1, group, .1, .5, columns, table, 4, .3, 1, 0, .5, .25, 30, 24,
            0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0]


def pair(left, right):
    emitters = np.zeros((2, 32), "f4")
    emitters[:, [3, 7, 11, 19]] = 1
    emitters.view("u4")[:, 20:22] = [(0, left), (left, right)]
    points = np.zeros((left + right, 16), "f4")
    points[:, 3] = .2
    return points, emitters, [(0, 0, 0, 0), (7, 0, 1, left)]


def contact(ctx, kernel):
    points, em, tiles = pair(1, 1)
    points[:, 0] = [-.06, .06]
    points[:, 4] = [1, -1]
    for mode in (1, 2, 4):
        params = header(1, mode, -14) + header(1, 3, -14) + [2, 2, 0, 0, 0, 1, 0, 0, 1, 2, 1, 0]
        result = physics(ctx, kernel, points, em, params, tiles, range(5))
        np.testing.assert_allclose(result[:, 4], [-.5, .5], atol=1e-5)
        np.testing.assert_allclose(result[:, 0], [-.1, .1], atol=1e-5)
        params[3] = params[31] = 0
        solo = physics(ctx, kernel, points, em, params, tiles, range(5))
        np.testing.assert_array_equal(solo[:, 4], points[:, 4])
    print("PASS three mixed contacts, momentum, restitution and isolation")


def vapor(ctx, kernel):
    # Six liquid parcels, a 2x2x2 grid rotated by 180 degrees, translated and scaled.
    # Emitters in the same dispatch. Two slots can deposit, two hit the cap, one misses,
    # and one has not yet reached the boiling point.
    points, em, tiles = pair(6, 8)
    em[1, 4:7] = [1., 2., 3.]
    em[1, 3] = 2
    em[1, 8:12] = [0., 1., 0., 0.]
    em.view("u4")[1, 27] = 32 | 64 | 1
    points[:6, :3] = [1.2, 2., 3.1]
    points[4, 0] = 40
    points[:6, 14] = 99.
    points[5, 14] = 20
    points[6:, 14] = 3.5
    params = header(6, 3, table=-14) + header(8, 9, columns=2, table=1)
    params += [0, 1, 0, 0, 2, 140, 2, 0, 0, 1, 65536, 25]
    params += [1, 1, 0, 0, 20, 0, 1, 0, 100, 1, -273, -1, 1, 1, 1, 0]
    params += [1, .5, 0, 0, 120, 0, 1, 0, 500, -1, -273, -1, 1, 1, 1, 0]
    params += [7, 6, 1, 1, .25, 0, 0, 0]
    result = physics(ctx, kernel, points, em, params, tiles, [0, 1, 2, 3, 4, 9, 10, 5, 6, 7, 8])
    assert sum(result[:4, 3] < 0) == 2 and np.all(result[4:6, 3] >= 0), result[:, 3]
    np.testing.assert_array_equal(result[:6].view("u4")[:, 15] & 15, [1, 1, 1, 1, 1, 0])
    np.testing.assert_allclose(result[6:, 14], [4.] + [3.5]*7, atol=1e-5)
    temp = result[6:, 15].copy().view("f2")[::2]
    assert .5 < temp[0] < .55 and np.all(temp[1:] == 0), temp
    em[1, 3] = 0
    singular = physics(ctx, kernel, points, em, params, tiles, [0, 1, 2, 3, 4, 9, 10])
    assert (singular[:6, 3] >= 0).all()
    print("PASS heated phase transfer, saturation, rotated grid, missed cells and zero scale")


def condensation(ctx, kernel):
    # Independent workgroups, more cold cells than dormant slots, plus invalid slots.
    count, size = 130, 512
    p, em, _ = pair(count, size)
    em.view("u4")[:, 27] = [1, 1 | 32 | 64]
    em[1, 4:7] = [1, 2, 3]
    em[1, 8:12] = [0., 1., 0., 0.]
    em[1, 3] = 2.
    p[:count, 3] = -2
    p[128, 3] = -1
    p[129, 3] = .2
    p[129, :3] = [40, 1, 2]
    p[:count, 7] = 2.
    p[:count, 13] = np.array([.3, .7], "f2").view("f4")[0]
    p[count:, 14] = .5
    p[count:, 15] = np.array([.25, .125], "f2").view("f4")[0]
    params = header(count, 3, table=-14) + header(size, 9, columns=8, table=25)
    params += [0, 1, 0, 0, 2, 20, 0, 0, 0, 1, 65536, 25]
    params += [1, 1, 0, 0, 20, 0, 1, 0, 100, 1, -273, -1, .2, .75, 1, 0]
    params += [1, .5, 0, 0, 120, 0, 1, 0, 500, -1, -273, -1, 1, 1, 1, 0]
    params += [7, count, 1, 1, .25, 65, .125, 1, 0, 0, 0, 0]
    tiles = ([(0, i, 0, 0) for i in range(0, count, 64)]
             + [(7, i, 1, count) for i in range(0, size, 64)])
    def run(data):
        return physics(ctx, kernel, data, em, params, tiles, [0, 1, 2, 3, 4, 9, 11, 10, 5, 6, 7, 8])
    result = run(p)
    assert (result[:128, 3] == 0).all() and result[128, 3] == -1 and result[129, 3] > 0
    np.testing.assert_allclose(result[:128, 14], 50., atol=.4)
    np.testing.assert_allclose(result[:128, 13].copy().view("f2")[1::2], .7, atol=.001)
    assert np.all(result[:128].view("u4")[:, 15] & 15 == 0)
    assert np.all(result[:128].view("u4")[:, 15] >> 4 == 0x3c00)
    cells = result[count:]
    np.testing.assert_allclose(cells[:, 14].sum(), 224., atol=1e-4)
    reduced = cells[cells[:, 14] < .4]
    assert len(reduced) == 128
    assert set(map(tuple, result[:128, :3])) == set(map(tuple, reduced[:, :3]))
    np.testing.assert_allclose(reduced[:, 15].copy().view("f2").reshape(-1, 2), .125, atol=.002)
    # No further returns to a full pool, hot grid, below reserve, stopped emitter or singular transform.
    almost = p.copy()
    almost[count:, 14] = .3749
    almost[count:, 15] = 0.
    hot = p.copy()
    hot[count:, 15] = np.array([.6, 0], "f2").view("f4")[0]
    for data, enabled, scale in [(result, 1, 2), (hot, 1, 2), (almost, 1, 2), (p, 0, 2), (p, 1, 0)]:
        em.view("u4")[0, 27] = enabled
        em[1, 3] = scale
        check = run(data)
        np.testing.assert_array_equal(check[:count, 3], data[:count, 3])
        np.testing.assert_allclose(check[count:, 14].sum(), data[count:, 14].sum(), atol=.001)
    # One cell simultaneously returns an old parcel and receives a different, hot one.
    em[1, 3] = 2
    mix = p.copy()
    mix[count+1:, 14:] = 0.
    mix[129, :3] = [2.4, 2, 3.7]
    mix[129, 14] = 120.
    result = run(mix)
    assert result[129, 3] == -2 and sum(result[:count, 3] == 0) == 1
    np.testing.assert_allclose(result[count:, 14].sum(), .5, atol=.00001)
    np.testing.assert_allclose(result[count, 15:16].view("f2")[0], .425, atol=.002)
    # An isolated deposit cannot recondense within the same dispatch sequence.
    mix[count:, 14:] = 0
    mix[:129, 3] = -1
    mix.view("u4")[129, 15] = 1
    mix[129, 14] = 20.
    params[-6] = 0
    result = run(mix)
    assert result[129, 3] == -2 and result[count, 14] == .25
    again = run(result)
    assert again[129, 3] == 0 and again[count:, 14].sum() == 0
    print("PASS 128 unique cold returns across 8 groups, full pool, reserve, temperature, stop, scale, simultaneous and next-tick transfer")


def shared_condensation(ctx, kernel):
    # Four counter lanes, each crossing a workgroup boundary. Route 2 is stopped,
    # 3 is above its dew point. Isolate transfer from heat dissipation in pass 4.
    per, cells = 67, 512
    params = header(cells, 9, columns=8)
    emitters = np.zeros((5, 32), "f4")
    emitters[:, [3, 7, 11, 19]] = 1
    emitters.view("u4")[:, 27] = [65, 1, 1, 0, 1]
    emitters.view("u4")[0, 20:22] = (0, cells)
    pts = np.zeros((cells+per*4, 16), "f4")
    pts[:cells, 3] = .2
    pts[:cells, 14] = 1
    pts[:cells, 15] = np.array([.5, .125], "f2").view("f4")[0]
    pts[cells:, 3] = -2
    pts[cells:, 7] = 2.
    tiles = [(0, i, 0, 0) for i in range(0, cells, 64)]
    routes = []
    rates = [.125, .25, .25, .125]
    for lane, rate in enumerate(rates):
        b = cells+per*lane
        emitters.view("u4")[lane+1, 20:22] = (b, per)
        h = len(params)//4
        tiles += [(h, i, lane+1, b) for i in range(0, per, 64)]
        params += header(per, 3, table=-h-7)
        r = h+18
        params += [0, 1, 0, 0, 2, 20, 0, 0, 0, 1, 65536, r]
        params += [1, 1, 0, 0, 20, 0, 1, 0, 100, 1, -273, -1, .25*lane, .75, 1, 0]
        params += [1, .5, 0, 0, 120, 0, 1, 0, 500, -1, -273, -1, 1, 1, 1, 0]
        params += [0, 0, 0, 1+16*lane, rate, 40 if lane == 3 else 65, .25 if lane == 1 else 0, 1, h, b, lane+1, 0]
        if lane:
            params += routes[::-1]+[0]*(3-lane)+[.25]
        routes.append(r)
    params[7] = routes[-1]

    def run():
        return physics(ctx, kernel, pts, emitters, params, tiles, [0, 1, 9, 11, 10])

    def verify(expected):
        result = run()
        mass = result[:cells, 14]
        assert mass.min() >= .25
        debit = 0
        for k, count in enumerate(expected):
            source = result[cells+per*k:cells+per*(k+1)]
            live = source[source[:, 3] == 0]
            assert len(live) == count, (k, len(live), count)
            np.testing.assert_allclose(live[:, 12].copy().view("f2")[::2], k*.25)
            np.testing.assert_allclose(live[:, 14], 50., atol=.01)
            debit += count*rates[k]
        np.testing.assert_allclose(mass.sum()+debit, pts[:cells, 14].sum(), atol=1e-5)
        np.testing.assert_allclose(result[:cells, 15].copy().view("f2")[::2], mass*.5, atol=1e-4)
    verify([per, per, 0, 0])
    emitters.view("u4")[3, 27] = 1
    params[routes[3]*4+5] = 60
    verify([per]*4)
    # Only one cell above reserve. All four sources share its old snapshot.
    pts[1:cells, 14] = .25
    pts[1:cells, 15] = np.array([.125, .125], "f2").view("f4")[0]
    verify([1]*4)
    # First frame of a gradually starting grid. Only one cell is active, yet all
    # four counters are reserved, and there is only enough gas for one return.
    params[0] = 1
    pts[0, 14] = .375
    pts[0, 15] = np.array([.1875, .125], "f2").view("f4")[0]
    verify([0, 0, 0, 1])
    print("PASS 4 independent return pools, 268 cold slots, shared reserve, hot/stopped lanes, 1-cell startup")


def mesh_shadow(ctx, kernel):
    pts, em, _ = pair(8, 0)
    pts[:, 14] = 1
    em.view("u4")[0, 27] = 64 | 128
    params = header(8, 9, columns=2)
    params[24:28] = [0, 7, 4, 11]
    params += [0, 1, 0, 0, 0, .7, 0, 4, 0, 2, 0, 4, 1, 0, 0, 0]
    # BVH origin + two sided sheet: first pose is outside the light cone,
    # the second pose cuts only half the cells, its swept AABB covers all.
    params += [2, 1, 0, 8, -5, 0, -1, 8, -1, 0, 1, 1]
    params += [-5, 0, -1, 0, -3, 0, -1, 0, -5, 0, 1.05, 0] + [2, 0, 0, 0]*3
    result = physics(ctx, kernel, pts, em, params, [(0,0,0,0)], range(9))
    assert set(result[:, 8]) == {0., 5.}, result[:, 8]
    assert result[0, 8] == 5 and result[3, 8] == 0
    params[-12:] = [0]*12
    moved = physics(ctx, kernel, result, em, params, [(0,0,0,0)], range(9))
    np.testing.assert_array_equal(moved[:, 8], 0.)
    print("PASS swept BVH, flat bounds, current pose, finite light segment, silhouette and removal")


def outlets(ctx, kernel):
    n = 8**3
    opts = dict(columns=8, steps=4, reset=True, frames=25)
    for mode, face in [(8, 1), (9, 8)]:
        count = 64 if mode == 8 else n
        args = [ctx, kernel, mode, [(0, 0, 0)] * count]
        closed, opened = [run(*args, **opts, outflow=mask)[:, 14].sum() for mask in (0, face)]
        assert 0 < opened < closed, (mode, closed, opened)
        print("PASS outlet", mode, closed, opened)


def directional(ctx, kernel):
    points, em, _ = pair(8, 0)
    points[:, 14] = 1
    points[:, 5] = 2
    params = header(8, 9, columns=2)
    mass = []
    for mask in (0, 4, 8):
        em.view("u4")[0, 27] = (mask << 8) | 64
        data = physics(ctx, kernel, points, em, params, [(0,0,0,0)], range(5))
        mass.append(data[:, 14].sum())
    np.testing.assert_allclose(mass[:2], 8., atol=1e-5)
    assert mass[2] < 7.95, mass
    print("PASS directed gas, closed / wrong face / positive Y", mass)


def blockers(ctx, kernel):
    points, em, _ = pair(8, 0)
    points[:, 14] = 1
    em.view("u4")[0, 27] = 64 | 128
    params = header(8, 9, columns=2)
    params[24:27] = [1, 9, 4]
    # Roof sits wholly outside the gas. Light 1 is below it, light 2 is behind
    # it, light 3 shines horizontally. Only the sun and light 2 are blocked.
    params += [-1, 1, -1, 0, 1, 1.2, 1, 0]
    params += [0, 1, 0, 0, 0, .7, 0, 4, 0, 2, 0, 4, 1, 0, 0, 0]
    result = physics(ctx, kernel, points, em, params, [(0,0,0,0)], range(9))
    np.testing.assert_array_equal(result[:, 8], 5.)
    params[24:27] = [0,0,0]
    clear = physics(ctx, kernel, result, em, params, [(0,0,0,0)], range(9))
    np.testing.assert_array_equal(clear[:, 8], 0.)
    print("PASS external roof, directional and finite light segments, clearing")


def composite(ctx, kernel):
    points, em, _ = pair(512, 512)
    points[:, 14] = .5
    em[:, 12:16] = 1
    em[:, 4] = [-.6, .9]
    em[1, 8:12] = [0., 1., 0., 0.]
    em[1, 3] = 1.5
    em.view("u4")[:, 27] = 128
    res = 48
    verts = np.full((res**2+1, 59), -1, "f4")
    buffers = [ctx.buffer(reserve=320), ctx.buffer(points), ctx.buffer(em),
               ctx.buffer(reserve=32*res**2), ctx.buffer(verts),
               ctx.buffer(reserve=16), ctx.buffer(np.array([0,res**2,0,0], "u4"))]
    try:
        bind(buffers)
        # Camera relative union: x [-1.0, 1.5], y [-.05, .75], z [-.4, .4].
        centres = []
        for shadow in (0, 1):
            points[512:, 8] = shadow
            buffers[1].write(points)
            buffers[5].write(np.array([6,0,0,0], "u4"))
            for stage in (5,6):
                buffers[0].write(struct.pack("=12f4i8I8f96x4f4I16f", 0.,.35,-4.,.1, 0.,3.,0.,8.,
                    0.,0.,0.,0., 1,2,0,0, 0,0,1,(3 << 24) | 5, stage,0,0,res,
                    0.,1.,0.,0., 1.,1.,1.,1., .25,0.,4.,0.,25,8,8,0,
                    8.,8.,.1,0., 8.,8.,.1,1., *([0.]*8)))
                kernel.run(group_x=res**2//64)
                ctx.memory_barrier()
            count = int(np.frombuffer(buffers[5].read(), "u4")[1])
            data = np.frombuffer(buffers[4].read(), "f4").reshape(-1,59)
            assert 0 < count <= res**2 and (data[-1] == -1).all()
            data = data[:count]
            valid = data[data[:, 23]>.2]
            assert (abs(valid[:, :12:3].mean(axis=1))>.08).all(), valid[:,0]
            left, right = [valid[valid[:, 0]*sign>0] for sign in (-1, 1)]
            assert len(right) > len(left) > 0, (len(left), len(right))
            centres.append([left[:, 20].mean(), right[:, 20].mean()])
        np.testing.assert_allclose(centres[0][0], centres[1][0], rtol=.0001)
        assert centres[1][1]<.5*centres[0][1], centres
        print("PASS transformed volume union, native light masks", centres)
    finally:
        for buf in buffers:
            buf.release()


def raster_sheet(ctx, vertices):
    # Draw the actual two triangles. Reading the SSBO alone misses decode errors in the vertex stage.
    shader = (Path(__file__).resolve().parents[2] / "common/src/main/resources/assets/lumenfx/shaders/core"
              / "instance_ribbon.vsh").read_text(encoding="utf8")
    decode = shader[shader.index("    int segment ="):shader.index("#if LFX_EXTRA_MATERIAL", shader.index("    int segment ="))]
    attrs = shader[shader.index("in vec3 CenterA;"):shader.index("out vec2 effectUV;")]
    program = ctx.program(vertex_shader="""#version 430
        const vec4 Geometry=vec4(1);
        out vec2 effectUV;
        vec2 effectUV1;
        vec3 effectParticleCenter;
        vec4 effectColor,effectParticle,effectCustom;
    """ + attrs + "void main() {" + decode + """
        gl_Position=vec4(2.0*position.xy*vec2(1,-1)-1.0,0.0,1.0);
    }""", fragment_shader="""#version 430
        in vec2 effectUV;
        out vec2 result;
        void main(){result=effectUV;}
    """)
    fields, names = [], []
    for decl in attrs.strip().splitlines():
        _, kind, name = decl.rstrip(";").split()
        if name in program:
            names.append(name)
            fields.append(kind[-1]+"f")
        else:
            fields.append(str(int(kind[-1])*4)+"x")
    vao = ctx.vertex_array(program, [(vertices, " ".join(fields)+" /i", *names)])
    size = 48
    fb = ctx.simple_framebuffer((size, size), components=2, dtype="f4")
    try:
        with ctx.scope(framebuffer=fb, enable_only=moderngl.NOTHING):
            fb.clear(-1, -1)
            vao.render(vertices=6, instances=2)
            uv = np.frombuffer(fb.read(components=2, dtype="f4"), "f4").reshape(size, size, 2)
            expected = (np.indices((size, size))[::-1].transpose(1, 2, 0)+.5)/size
            np.testing.assert_allclose(uv, expected, atol=2e-6)
        print("PASS production ribbon UV raster, 2304 pixels on two triangles")
    finally:
        fb.release()
        vao.release()
        program.release()


def cloth(ctx, kernel):
    points = np.zeros((4, 16), "f4")
    points[:, :2] = [(0, 0), (1, 0), (0, -1), (1, -1)]
    points[:, 12:14] = np.ones(2, "f2").view("f4")[0]
    em = np.zeros(32, "f4")
    em[12:16] = 1
    em.view("u4")[[21, 27]] = [4, 8]
    guard = np.full((3, 59), -30., "f4")
    buffers = [ctx.buffer(struct.pack("=8f96x4I", 0, 0, 0, .1, 0, 0, 0, 2, 7, 0, 0, 0)),
               ctx.buffer(points), ctx.buffer(em), ctx.buffer(reserve=16), ctx.buffer(guard),
               ctx.buffer(reserve=16), ctx.buffer(np.array([0, 2, 0, 0], "u4"))]
    try:
        bind(buffers)
        for broken, dead, expected in [([0, 0], False, 2), ([2, 0], False, 1),
                                       ([0, 8], False, 0), ([0, 0], True, 1)]:
            points.view("u4")[:2, 14] = np.array(broken, "u4") << 28
            points[0, 3] = -1 if dead else 0
            buffers[1].write(points)
            buffers[5].write(np.array([6, 0, 0, 0], "u4"))
            kernel.run(1)
            ctx.memory_barrier()
            count = int(np.frombuffer(buffers[5].read(), "u4")[1])
            assert count == expected, count
            data = np.frombuffer(buffers[4].read(), "f4").reshape(-1, 59)
            np.testing.assert_array_equal(data[-1], guard[-1])
            if count == 2:
                raster_sheet(ctx, buffers[4])
            for row in data[:count]:
                np.testing.assert_allclose(row[:12:3], row[12:16])
                np.testing.assert_allclose(-row[1:12:3], row[16:20])
                np.testing.assert_allclose(row[28:31], [0., 0., -1.])
        print("PASS cloth topology, UV continuity, surface normals, tear and dead slot")
    finally:
        for buf in buffers:
            buf.release()


def density(ctx, kernel):
    # Central ray in a 17 x 17 face, traversing eight voxels along Z.
    # Check absolute optical depth for each prefix, including an empty atlas.
    res, width, grid = 30, 8, 17
    field = np.array([.085, .12, .071, .08], "f4")
    points = np.zeros((len(field), width**3, 16), "f4")
    points[:, :, 14] = field[:, None]
    em = np.zeros((len(field), 32), "f4")
    em[:, 12:16] = 1
    em.view("u4")[:, 20] = np.arange(len(field))*width**3
    em.view("u4")[:, 21] = width**3
    buffers = [ctx.buffer(reserve=320), ctx.buffer(points), ctx.buffer(em),
               ctx.buffer(reserve=32*res**2), ctx.buffer(reserve=236*res**2),
               ctx.buffer(reserve=16), ctx.buffer(np.array([0,res**2,0,0], "u4"))]
    try:
        bind(buffers)
        for n in range(5):
            indices = [1, -2, 3, -4][:n]+[0]*(4-n)
            buffers[0].write(struct.pack("=12f4i8I8f96x", 0., .4375, -3.5, .125,
                0., 3., 0., width, 0.,0.,0.,0., *indices, 0,0,1,6,
                5,0,0,res, 0.,1.,0.,0., 1.,1.,1.,1.))
            kernel.run(group_x=(res**2+63)//64)
            ctx.memory_barrier()
            off = (2*grid**2 + grid**2//2)*32
            atlas = buffers[3].read()
            alpha = struct.unpack_from("=e", atlas, off+6)[0]
            path = struct.unpack_from("=f", atlas, off+12)[0]
            # Near an integer ceil boundary the same ray can take 12 or 13 taps.
            # Check the length independently, then integrate the linear vacuum fringe.
            assert abs(path-1.) < 1e-6, path
            taps = int(np.ceil(path*1.5/.125))
            z = (np.arange(taps)+.5)*path/(taps*.125)
            coverage = np.minimum(1., .5+np.minimum(z, width-z))
            expected = 1.-np.exp(-3.*field[:n].sum()*path*coverage.mean())
            np.testing.assert_allclose(alpha, expected, atol=float(np.spacing(np.float16(expected))))
            print("PASS extinction", n, "fields", alpha, "expected", expected, "taps", taps)
    finally:
        for buf in buffers:
            buf.release()


def grazing(ctx, kernel):
    # A narrow exit face of the near-parallel box projects to just a couple
    # of pixels. Inspect both it and the front ridge in a dense eight-cell field.
    res, width = 32, 8
    points = np.zeros((width**3, 16), "f4")
    points[:, 14] = .85
    em = np.zeros(32, "f4")
    em[12:16] = 1
    em.view("u4")[21] = len(points)
    verts = np.full((res**2+1, 59), -1, "f4")
    buffers = [ctx.buffer(reserve=320), ctx.buffer(points), ctx.buffer(em),
               ctx.buffer(reserve=32*res**2), ctx.buffer(verts),
               ctx.buffer(reserve=16), ctx.buffer(np.array([0,res**2,0,0], "u4"))]
    try:
        bind(buffers)
        for guide in (0., 4.):
            for side in (-1, 1):
                buffers[5].write(np.array([6,0,0,0], "u4"))
                for stage in (5, 6):
                    buffers[0].write(struct.pack("=12f4i8I8f96x", .725*side, .595, -3.5, .17,
                        guide, 3., 0., width, 0.,0.,0.,0., 1,0,0,0, 0,0,1,6,
                        stage,0,0,res, 0.,1.,0.,0., 1.,1.,1.,1.))
                    kernel.run(group_x=res**2//64)
                    ctx.memory_barrier()
                count = int(np.frombuffer(buffers[5].read(), "u4")[1])
                data = np.frombuffer(buffers[4].read(), "f4").reshape(-1,59)
                assert 0 < count <= res**2 and (data[-1] == -1).all()
                coords = data[:count, :12].reshape(-1, 3)
                alpha = data[:count, [23,35,27,39]].reshape(-1)
                x, y, z = coords.T
                rim = alpha[(abs(x)<.046) & (abs(y)<.45)]
                core = alpha[(abs(x+.725*side)<.12) & (abs(y)<.12)]
                assert len(core) and core.min()>.8, core
                assert len(rim) and rim.max()<.12, (guide, side, rim.max())
                print("PASS grazing", guide, side, "ridge", rim.max(), "core", core.min())
    finally:
        for buf in buffers:
            buf.release()


def silhouette(ctx, kernel):
    # A near face ends in either a grazing ray (zero optical path) or a ridge
    # shared with another visible face. Test both plus the six exit faces.
    res, width = 32, 8
    points = np.zeros((width**3, 16), "f4")
    points[:, 14] = np.linspace(.16, .8, len(points))
    em = np.zeros(32, "f4")
    em[12:16] = 1
    em.view("u4")[21] = len(points)
    verts = np.full((res**2+1, 59), -1, "f4")
    buffers = [ctx.buffer(reserve=320), ctx.buffer(points), ctx.buffer(em),
               ctx.buffer(reserve=32*res**2), ctx.buffer(verts),
               ctx.buffer(reserve=16), ctx.buffer(np.array([0,res**2,0,0], "u4"))]
    try:
        bind(buffers)
        for guide in (0., 4.):
            for eye in [(0., 0., -4.), (.48, 0., -4.), (-1., .9, 3.), (.13, -.11, .05)]:
                buffers[5].write(np.array([6,0,0,0], "u4"))
                for stage in (5, 6):
                    buffers[0].write(struct.pack("=12f4i8I8f96x", eye[0], eye[1]+.35, eye[2], .1,
                        guide, 3., 0., width, 0.,0.,0.,0., 1,0,0,0, 0,0,1,6,
                        stage,0,0,res, 0.,1.,0.,0., 1.,1.,1.,1.))
                    kernel.run(group_x=res**2//64)
                    ctx.memory_barrier()
                count = int(np.frombuffer(buffers[5].read(), "u4")[1])
                data = np.frombuffer(buffers[4].read(), "f4").reshape(-1,59)
                assert 0 < count <= res**2 and (data[-1] == -1).all()
                shared, contours, ridges = {}, 0, 0
                outside = max(map(abs, eye)) > .4
                for row in data[:count]:
                    for point, offset in zip(row[:12].reshape(4,3), (20,32,24,36)):
                        pos = np.round(point.astype(float)+eye, 5)
                        color = row[offset:offset+4]
                        assert np.isfinite(color).all()
                        prev = shared.setdefault(tuple(pos), color)
                        assert np.allclose(prev, color, atol=1.e-5), (guide, eye, pos, prev, color)
                        near = abs(pos) == .4
                        if near.sum() < 2:
                            continue
                        if outside and np.any(near & (pos*(np.asarray(eye)-pos) < 0)):
                            assert color[3] == 0., ("silhouette", guide, eye, pos, color)
                            contours += 1
                        else:
                            assert color[3] > 0., ("shared ridge", guide, eye, pos, color)
                            ridges += 1
                assert (not outside or contours) and (eye[0] == 0. or ridges)
                print("PASS silhouette", guide, eye, "transparent", contours, "joined", ridges)
    finally:
        for buf in buffers:
            buf.release()


def layered(ctx, kernel):
    # Two slabs separated by vacuum. One secondary sample cannot bridge the gap,
    # so the combined ray must equal front-over-back in premultiplied radiance.
    res, w, grid = 30, 16, 17
    pts = np.zeros((w, w, w, 16), "f4")
    em = np.zeros(32, "f4")
    em[12:16] = 1
    em.view("u4")[21] = w**3
    buffers = [ctx.buffer(reserve=320), ctx.buffer(pts), ctx.buffer(em),
               ctx.buffer(reserve=32*res**2), ctx.buffer(reserve=236*res**2),
               ctx.buffer(reserve=16), ctx.buffer(np.array([0,res**2,0,0], "u4"))]
    try:
        bind(buffers)
        def ray(front, back, bounce=1):
            # Camera is at negative Z, looking towards increasing cell indices.
            pts[:, 2:4, :, 14] = front
            pts[:, 12:14, :, 14] = back
            buffers[1].write(pts)
            buffers[0].write(struct.pack("=12f4i8I8f96x", 0., .9375, -4., .125,
                0., 3., 0., w, 0.,0.,0.,0., 1,0,0,0, 0,0,1,(1<<16)|(bounce<<8),
                5,0,0,res, 0.,1.,0.,0., 1.,.75,.5,1.))
            kernel.run(group_x=(res**2+63)//64)
            ctx.memory_barrier()
            return np.array(struct.unpack_from("=4e", buffers[3].read(), (2*grid**2+grid**2//2)*32))
        a, b, both, direct = ray(.45, 0), ray(0, .6), ray(.45, .6), ray(.45, .6, 0)
        assert both[3] == direct[3] and both[0] > direct[0]+.02, (a, b, both, direct)
        expected = a+(1-a[3])*b
        np.testing.assert_allclose(both, expected, atol=.0009)
        print("PASS separated plumes front-over-back", both, "max error", abs(both-expected).max())
    finally:
        for buf in buffers:
            buf.release()


def lighting(ctx, kernel):
    direct, wall = plume(ctx, kernel, 0), plume(ctx, kernel, 3, obstacle=True)
    first, high = [plume(ctx, kernel, 3, orders=i) for i in (1, 4)]
    np.testing.assert_array_equal(np.sort(direct[:, 3]), np.sort(first[:, 3]))
    assert first[:, :3].mean() > max(direct[:, :3].mean(), wall[:, :3].mean())
    print("PASS continuous volume corner colors, direct / bounce / wall", *[x[:, :3].mean() for x in (direct, first, wall)])
    np.testing.assert_array_equal(np.sort(first[:, 3]), np.sort(high[:, 3]))
    assert high[:, :3].mean() > first[:, :3].mean()
    print("PASS scatter orders, same alpha", first[:, :3].mean(), high[:, :3].mean())


def main():
    tests = {"layered": "volume", "shared_condensation": "physics", "condensation": "physics", "mesh_shadow": "physics", "signals": None, "contact": "physics", "vapor": "physics", "outlets": "physics",
             "cloth": "surface", "lighting": "volume", "directional": "physics",
             "blockers": "physics", "composite": "volume", "silhouette": "volume",
             "grazing": "volume", "density": "volume"}
    with moderngl.create_standalone_context(require=430) as ctx:
        print(ctx.info["GL_RENDERER"])
        programs, failed = {}, []
        for name in sys.argv[1:] or tests:
            kind = tests[name]
            try:
                if not kind:
                    signals(ctx)
                    continue
                if kind not in programs:
                    src = shader_source() if kind == "physics" else medium_source()
                    if kind == "volume":
                        src = src.replace("#version 430 core", "#version 430 core\n#define LFX_INTEGRATE 1")
                    programs[kind] = ctx.compute_shader(src)
                globals()[name](ctx, programs[kind])
                assert ctx.error == "GL_NO_ERROR"
            except Exception:
                traceback.print_exc()
                failed.append(name)
        if failed:
            raise SystemExit("Failed: " + ", ".join(failed))


if __name__ == "__main__":
    main()
