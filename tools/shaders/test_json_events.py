"""Run the JSON queue on a standalone GL device. Readbacks are confined to this test."""
from test_json_pipeline import source
from test_json_physics import SOURCE, HEADER
import moderngl
import numpy as np


def run(return_only=False):
    ctx = moderngl.create_standalone_context(require=430)
    parts = (SOURCE / "JsonEventShader.java").read_text(encoding="utf8").split('"""')
    glsl = (source("COMMON_STRUCTS") + parts[1] + source("COMMON_LUT")[len(HEADER):]
            + source("COMMON_SHAPE")[len(HEADER):] + parts[3])
    kernel = ctx.compute_shader(glsl)
    try:
        check_events(ctx, kernel, ctx.info["GL_RENDERER"], return_only)
        assert ctx.error == "GL_NO_ERROR"
    finally:
        kernel.release()
        ctx.release()


def check_events(ctx, kernel, device_name, return_only=False):
    n = 513
    cap = 72
    # Two independent outputs read the same source. Slot and node bases are deliberately nonzero.
    emitters = np.zeros((3, 32), dtype="f4")
    emitters[:, [3, 7, 11, 19]] = 1
    emitters.view("u4")[:, 20:28] = [[2,n,0,n-2,4,0,123,1],
                                      [2+n,cap,0,0,0,1,234,1],
                                      [2+n+cap,cap,0,0,0,1,345,1]]
    defs = np.zeros(64, dtype="f4")
    defs[1] = 1
    defs.view("u4")[48:52] = [0,64,64,64]
    defs.view("u4")[53] = 128
    defs.view("u4")[63] = 192
    lut = np.ones((448, 2), dtype="f4")
    lut[:64] = .4
    lut[64:128] = .03
    lut[128:192] = 2
    work = np.zeros((n+3, 24), dtype="f4")
    work[3:, 3] = .1
    work[3:, 23] = 3
    work[3, 23] = .1
    data = np.zeros((n + cap*2 + 3, 16), dtype="f4")
    data[:, 3] = -1
    data[2:2+n, 0] = np.arange(n)
    data[2:2+n, 3] = .3
    data[2:2+n, 5] = 4
    data[5:7, 3] = -1
    data[:2] = data[-1] = 42
    data[2+n] = 31  # do not replace an already living child
    routes = np.array([[0,1,3,n,0,5,0,0],[0,2,3,n,1,9,0,0]], dtype="u4")
    routes.view("f4")[:, 6] = .25
    buffers = []
    for binding, a in enumerate((routes, defs, emitters, data, lut, work)):
        buf = ctx.buffer(a.tobytes())
        buf.bind_to_storage_buffer(binding)
        buffers.append(buf)

    def step():
        buffers[0].write(routes.tobytes())
        buffers[3].write(data.tobytes())
        kernel.run(2)
        ctx.memory_barrier()
        result = np.frombuffer(buffers[3].read(), dtype="f4").reshape(-1, 16)
        np.testing.assert_array_equal(result[:3+n], data[:3+n])
        np.testing.assert_array_equal(result[-1], data[-1])
        for target in (result[3+n:2+n+cap], result[2+n+cap:-1]):
            born = target[target[:, 3] >= 0]
            np.testing.assert_allclose(born[:, 5], 3)
            np.testing.assert_allclose(born[:, 7], .4)
            np.testing.assert_allclose(born[:, 8], .03)
            yield sorted(born[:, 0].tolist())

    if return_only:
        # A returned parcel is born outside the host spawn ring. Neither another
        # dormant slot nor a zero-age slot with an ordinary previous age is a return.
        emitters.view("u4")[0, 24] = 0
        buffers[2].write(emitters.tobytes())
        data[2:2+n, 3] = .2
        data[73:76, 3] = [0, -2, 0]
        work[74:76, 3] = -2
        buffers[5].write(work.tobytes())
        spawned, died = step()
        assert spawned == [71] and not died, (spawned, died)
        for buf in buffers:
            buf.release()
        print("PASS", device_name, "only cold return emitted the child")
        return
    spawned, died = step()
    assert spawned == [0,1,n-2,n-1] and died == [3,4], (spawned,died)
    routes[:,4] = 2
    routes.view("f4")[:,7] = [2,4]
    hits, quiet = step()
    assert len(set(hits)) == 5 and 0 not in hits and not quiet, (hits,quiet)
    routes[0,5] = 256
    hits, quiet = step()
    assert len(set(hits)) == cap - 1 and not quiet
    # A dead slot emits before it is recycled. Then relay a freshly written child on-device.
    # Older survivors (age > 0) must not replay their births.
    state = data.copy()
    state[2+n:2+n+cap, 3] = .12
    state[2+n, 3] = -1
    state[2+n, 0] = -77
    buffers[3].write(state.tobytes())
    for source_id, dest, slots, trigger in [(1,2,cap,5), (0,1,n,0), (1,2,cap,4)]:
        routes[0,:6] = [source_id,dest,3,slots,trigger,1]
        routes[0,7] = 0
        buffers[0].write(routes.tobytes())
        kernel.run(1)
        ctx.memory_barrier()
    output = np.frombuffer(buffers[3].read(), dtype="f4").reshape(-1, 16)
    born = output[2+n+cap:-1]
    assert output[2+n,3] == 0 and output[2+n,0] in (0,1,n-2,n-1)
    assert sorted(born[born[:,3] >= 0,0]) == [-77,output[2+n,0]]
    for buf in buffers:
        buf.release()
    print("PASS", device_name, "spawn ring, deaths, impact threshold, fanout, queue and free-pool saturation")


if __name__ == "__main__":
    run()
