"""Validate bounded binary companions before packaging. No engine, NumPy or Blender dependency."""
from array import array
from hashlib import sha256
import math
import re
from struct import Struct, iter_unpack, unpack_from

RESOURCE = re.compile(r"assets/([a-z0-9_.-]+)/lumenfx/skins/([a-z0-9_./-]+)\.(lfpose|lfmorph|lfinstances|lfattributes)")
INSTANCES = Struct("<4sI32s")
ATTRIBUTES = Struct("<4sII32s")
CHANNEL = Struct("<HBBI")
SHAPES = (None, ("SCALAR", 1), ("VEC2", 2), ("VEC3", 3), ("VEC4", 4),
          ("MAT2", 4), ("MAT3", 9), ("MAT4", 16))
MORPH = Struct("<4sIIId32s")
POSE = Struct("<4sIIdd32s32s")
SEQUENCE = re.compile(r"assets/([a-z0-9_.-]+)/lumenfx/meshes/([a-z0-9_./-]+)\.lfsequence")
SEQUENCE_HEADER = Struct("<4sII")
SAMPLE = Struct("<5I32s")
STEP = Struct("<dI")
EMPTY = 0xffffffff
MAX_SEQUENCE_BYTES = 256 << 20


def require(ok, message):
    if not ok:
        raise ValueError(message)


def sequence_mesh(data):
    """Validate LFMesh v3 and count exactly the section-local vertices uploaded by StaticMeshBuffers."""
    require(28 <= len(data) <= 64 << 20, "LFQ1 mesh size")
    magic, version, kind, n, count, uv, sections = unpack_from("<4s6I", data)
    require(magic == b"LFMH" and version == 3 and kind in (0, 1) and 1 <= n <= 500_000
            and 3 <= count <= 3_000_000 and not count % 3 and uv <= 128 and 1 <= sections <= 4096
            and len(data) >= 28 + 4 * uv, "Invalid LFQ1 mesh header")
    widths = unpack_from(f"<{uv}I", data, 28)
    require(all(w in (2, 4) for w in widths), "Invalid LFQ1 UV widths")
    stride = 16 * (4 + (uv if 4 in widths else (uv + 1) // 2))
    start = 28 + uv * 4
    indices = start + 4 * n * (15 + sum(widths))
    pos = indices + count * 4
    require(pos + sections * 17 <= len(data), "Truncated LFQ1 mesh")
    view = memoryview(data)
    ids = {i for i, in iter_unpack("<i", view[start:start + n*4]) if i >= 0}
    require(len(ids) == n, "Invalid LFQ1 vertex IDs")
    del ids
    require(all(math.isfinite(v) for v, in iter_unpack("<f", view[start + n*4:indices])), "Nonfinite LFQ1 vertex")
    total = count * 4 + 16 * sections
    first, previous, slots = 0, -1, []
    for _ in range(sections):
        require(pos + 16 <= len(view), "Truncated LFQ1 section")
        group, length = unpack_from("<iI", view, pos)
        require(group > previous and 0 < length <= 4096 and pos + 16 + length <= len(view),
                "Invalid LFQ1 material section")
        slots.append(data[pos+8:pos+8+length].decode("utf-8"))
        offset, size = unpack_from("<II", view, pos + 8 + length)
        require(offset == first and size > 0 and size % 3 == 0 and first + size <= count, "LFQ1 index ranges")
        vertices = {i for i, in iter_unpack("<I", view[indices+first*4:indices+(first+size)*4])}
        require(max(vertices) < n, "LFQ1 vertex index")
        total += stride * len(vertices)
        require(total <= MAX_SEQUENCE_BYTES, "LFQ1 section GPU budget")
        pos += 16 + length
        first, previous = first + size, group
    require(first == count and pos == len(view), "Invalid LFQ1 mesh coverage")
    return (len(data), n, count, stride, total, sha256(data).digest()), slots, (n, sha256(view[indices:indices+count*4]).digest())


def check_sequence(data, root, files, dependencies, missing, external):
    require(len(data) >= SEQUENCE_HEADER.size, "Truncated LFQ1")
    magic, keys, unique = SEQUENCE_HEADER.unpack_from(data)
    require(magic == b"LFQ1" and 1 <= unique <= keys <= 256 and
            len(data) == SEQUENCE_HEADER.size + unique * SAMPLE.size + keys * STEP.size, "Invalid LFQ1 size")
    meshes, used, mesh_bytes, gpu, chunks = [], set(), 0, 0, 0
    refs, linked, topology = [], True, []
    namespace = root.split("/")[1]
    for i in range(unique):
        row = SAMPLE.unpack_from(data, SEQUENCE_HEADER.size + i*SAMPLE.size)
        size, n, count, stride, total, digest = row
        require(28 <= size <= 64 << 20 and 1 <= n <= 500_000 and 3 <= count <= 3_000_000 and not count % 3
                and 64 <= stride <= 2112 and not stride % 16 and total >= 16 + count * 4 + stride
                and digest not in used, "Invalid or duplicate LFQ1 sample")
        used.add(digest)
        mesh_bytes += size
        gpu += total
        require(max(mesh_bytes, gpu) <= MAX_SEQUENCE_BYTES, "LFQ1 cache exceeds 256 MiB")
        ref = f"{root}/frame_{i:03}.lfmesh"
        refs.append(ref)
        if ref not in files:
            (external if namespace in dependencies else missing).add(ref)
            linked = False
            continue
        actual, slots, indices = sequence_mesh(files[ref])
        require(actual == row, f"LFQ1 frame {i} geometry, budget or digest mismatch")
        chunks += len(slots)
        require(chunks <= 8192, "LFQ1 section budget")
        topology.append(indices)
    end, visited, empty = 0, set(), 0
    for seconds, slot in STEP.iter_unpack(data[SEQUENCE_HEADER.size + unique*SAMPLE.size:]):
        require(end < seconds <= 86400 and (slot == EMPTY or slot < unique), "Invalid LFQ1 clock or sample")
        if slot != EMPTY:
            visited.add(slot)
        else:
            empty += 1
        meshes.append(slot)
        end = seconds
    require(len(visited) == unique, "Unused LFQ1 mesh")
    changes = None
    if linked:
        order = [topology[slot] if slot != EMPTY else None for slot in meshes]
        changes = sum(a != b for a, b in zip(order, order[1:]))
    return dict(format="LFQ1", frames=keys, unique_meshes=unique, empty_frames=empty, duration=end,
                dependencies=refs, linked=linked, mesh_bytes=mesh_bytes, resident_bytes=gpu,
                sections=chunks if linked else None, topology_changes=changes)


def check_skin(skin):
    require(len(skin) >= 24, "Truncated LFSK")
    magic, version, n, joints, influences, indices = unpack_from("<4s5I", skin)
    require(magic == b"LFSK" and version == 1 and 0 < n <= 500_000 and 0 < joints <= 65536
            and n <= influences <= min(8_000_000, n * 64) and 3 <= indices <= 3_000_000
            and not indices % 3, "Invalid LFSK dimensions")
    require(len(skin) == 24 + joints * 132 + n * 32 + influences * 8 + indices * 4, "LFSK size mismatch")
    return n, joints


def check_instances(data, digest, skin):
    require(len(data) >= INSTANCES.size, "Truncated LFI1")
    magic, count, sha = INSTANCES.unpack_from(data)
    require(magic in (b"LFI1", b"LFI2") and 1 <= count <= 4096 and len(data) == INSTANCES.size + 64 * count,
            "Invalid LFI1/2 size or count")
    if skin is not None:
        joints = check_skin(skin)[1]
        require(sha.hex() == digest and (magic == b"LFI2" or joints == 1), "LFI1/2 bind skin mismatch")
    for i, (value,) in enumerate(iter_unpack("<f", memoryview(data)[INSTANCES.size:])):
        require(abs(value) <= 1e15 and (i % 4 != 3 or value == int(i % 16 == 15)),
                "Invalid LFI1 affine transform")
    return dict(format=magic.decode("ascii"), count=count, local_bytes=count * 64)


def batch_budget(skin, count, morph=None):
    """Logical device storage for uploadBatch, excluding anchors, pose cache and host draws."""
    n, joints, influences, indices = unpack_from("<IIII", skin, 8)
    limit = min(count, 500_000 // n, 3_000_000 // indices)
    triangles = indices // 3
    particles = min(limit, 16384 // triangles)
    # The source vertices are blended once before instancing. Only outputs and
    # expanded indices grow with the number of copies, even for a single joint.
    if morph is not None:
        base = morph["buffers"].copy()
        shared = morph["shared_bytes"]
    else:
        base = dict(worlds=64*joints, inverse=64*joints, palette=64*joints, bind_vertices=32*n,
                    surface=32*n, influences=8*influences, triangles=4*indices)
        shared = 0

    def layout(copies):
        sizes = dict(base, placements=64*copies, surface=32*n*copies)
        if "tangents" in base:
            sizes["tangents"] *= copies
        if copies > 1:
            sizes["expanded_indices"] = 4*indices*copies
        return sizes

    def groups(max_size):
        full, tail = divmod(count, max_size)
        sizes = layout(max_size)
        total = full * sum(sizes.values()) + (sum(layout(tail).values()) if tail else 0)
        group_count = full + int(tail > 0)
        return dict(copies_per_batch=max_size, batches=group_count,
                    buffers_per_full_batch=sizes, largest_buffer_bytes=max(sizes.values()),
                    total_bytes=total - (group_count-1)*shared)

    result = groups(limit)
    if particles:
        plan = groups(particles)
        full, tail = divmod(count, particles)
        plan["dynamic_area_bytes"] = (plan["batches"] + full * ((particles * triangles + 63) // 64)
                                      + (tail * triangles + 63) // 64) * 4
        result["particle_surface"] = plan
    else:
        result["particle_surface"] = None
    return result


def check_attributes(data, digest, placements):
    require(len(data) >= ATTRIBUTES.size, "Truncated LFA1")
    magic, count, fields, sha = ATTRIBUTES.unpack_from(data)
    require(magic == b"LFA1" and 1 <= count <= 4096 and 1 <= fields <= 64, "Invalid LFA1 dimensions")
    if placements is not None:
        require(len(placements) >= INSTANCES.size and sha.hex() == digest and
                INSTANCES.unpack_from(placements)[1] == count, "LFA1 placement mismatch")
    channels = {}
    pos = ATTRIBUTES.size
    view = memoryview(data)
    for _ in range(fields):
        require(pos + CHANNEL.size <= len(data), "Truncated LFA1 channel header")
        length, shape, norm, code = CHANNEL.unpack_from(data, pos)
        pos += CHANNEL.size
        require(2 <= length <= 128 and 0 < shape < len(SHAPES)
                and code in (5120, 5121, 5122, 5123, 5125, 5126) and norm in (0, 1)
                and (not norm or code < 5124), "Invalid LFA1 channel type")
        name = data[pos:pos + length]
        require(re.fullmatch(rb"_[A-Za-z0-9_]+", name), "Invalid LFA1 semantic")
        name = name.decode("ascii")
        require(name not in channels, "Duplicate LFA1 semantic")
        pos += length
        kind, lanes = SHAPES[shape]
        end = pos + count * lanes * 4
        require(end <= len(data), "Truncated LFA1 values")
        if norm or code == 5126:
            low = -1 if code in (5120, 5122) else 0
            require(all((low <= value <= 1 if norm else math.isfinite(value))
                        for value, in iter_unpack("<f", view[pos:end])), "Invalid LFA1 float")
        elif code != 5125:
            low, high = {5120: (-128, 127), 5121: (0, 255), 5122: (-32768, 32767), 5123: (0, 65535)}[code]
            require(all(low <= value <= high for value, in iter_unpack("<i", view[pos:end])),
                    "Invalid LFA1 integer")
        channels[name] = dict(type=kind, component_type=code, normalized=bool(norm), bytes=end - pos)
        pos = end
    require(pos == len(data), "Trailing LFA1 data")
    return dict(format="LFA1", count=count, channels=channels)


def check_morph(data, digest, skin):
    require(len(data) >= MORPH.size, "Truncated LFM1")
    magic, n, count, frames, duration, sha = MORPH.unpack_from(data)
    require(magic in (b"LFM1", b"LFM2") and 0 < n <= 500_000 and 0 < count <= 64 and 0 < frames <= 256
            and math.isfinite(duration) and duration / frames > 0, "Invalid LFM1/2 dimensions")
    tangents = magic == b"LFM2"
    size = (40 if tangents else 24) * n * (count + 1)
    end = MORPH.size + count * frames * 4
    require(size <= 64 << 20 and len(data) == end + n + size, "LFM1 size mismatch")
    if skin is not None:
        require(sha.hex() == digest and check_skin(skin)[0] == n, "LFM1 bind skin mismatch")
    view = memoryview(data)
    require(all(abs(x) <= 1e6 for x, in iter_unpack("<f", view[MORPH.size:end])), "Invalid LFM1 weights")
    flags = view[end:end + n]
    require(max(flags) <= 1, "Invalid LFM1 normal flag")
    gpu = None
    reconstruct = any(flags)
    if skin is not None:
        joints, influences, indices = unpack_from("<III", skin, 12)
        corners = array("H", [0]) * n if reconstruct else None
        for vertex, in iter_unpack("<I", memoryview(skin)[-4 * indices:]):
            require(vertex < n, "Invalid LFSK triangle index")
            if corners is not None and flags[vertex]:
                require(corners[vertex] < 4096, "LFM1 vertex fan exceeds 4096")
                corners[vertex] += 1
        # First instance pays for the whole clip. Reusing that exact clip within
        # the same session only allocates private buffers and optional anchors.
        buffers = dict(worlds=64*joints, inverse=64*joints, palette=64*joints,
                       bind_vertices=32*n, surface=32*n, influences=8*influences,
                       triangles=4*indices, planes=size, weights=4*count,
                       fans=8*(n + sum(corners)) if corners is not None else 0)
        if tangents:
            buffers["tangents"] = 16*n
        shared = buffers["planes"] + buffers["fans"]
        first = sum(buffers.values())
        gpu = dict(buffers=buffers, instance_bytes=first, shared_bytes=shared,
                   additional_instance_bytes=first - shared,
                   largest_buffer_bytes=max(buffers.values()), bytes_per_anchor=48,
                   dynamic_area_bytes=4 * (1 + (indices // 3 + 63) // 64) if indices <= 3 * 16384 else None)
    for i, row in enumerate(iter_unpack("<10f" if tangents else "<6f", view[end + n:])):
        x, y, z, nx, ny, nz = row[:6]
        require(abs(x) <= 1e15 and abs(y) <= 1e15 and abs(z) <= 1e15 and abs(nx) <= 1e6
                and abs(ny) <= 1e6 and abs(nz) <= 1e6, "Invalid LFM1 vertex")
        if tangents:
            require(all(abs(v) <= 1e6 for v in row[6:9]) and abs(row[9]) == (1 if i < n else 0),
                    "Invalid LFM2 tangent")
    return dict(format=magic.decode("ascii"), vertices=n, frames=frames, duration=duration, targets=count,
                target_bytes=size, generated_normals=reconstruct, tangents=tangents, gpu=gpu)


def check_pose(data, digest, mesh_digest, skin):
    require(len(data) >= POSE.size, "Truncated LFP1")
    magic, frames, joints, step, duration, sha, mesh_sha = POSE.unpack_from(data)
    size = 64 * joints * frames
    require(magic == b"LFP1" and 0 < frames <= 256 and 0 < joints <= 65536
            and size <= 64 << 20 and len(data) == POSE.size + size
            and math.isfinite(step) and step > 0 and math.isfinite(duration)
            and duration > step * (frames - 1), "Invalid LFP1 size or clock")
    if skin is not None:
        require(digest == sha.hex() and check_skin(skin)[1] == joints, "LFP1 bind skin mismatch")
        start = 24 + 68 * joints
        require(skin[start:start + 64 * joints] == data[POSE.size:POSE.size + 64 * joints],
                "LFP1 initial pose mismatch")
    if mesh_digest is not None:
        require(mesh_digest == mesh_sha.hex(), "LFP1 bind mesh mismatch")
    for i, (value,) in enumerate(iter_unpack("<f", memoryview(data)[POSE.size:])):
        require(abs(value) <= 1e15 and (i % 4 != 3 or abs(value - (i % 16 == 15)) < 1e-5),
                "Invalid LFP1 affine transform")
    return dict(format="LFP1", frames=frames, joints=joints, duration=duration, step=step)


def inspect_rigs(files, digests, dependencies, errors, missing, external):
    result = {}
    for path, data in sorted(files.items()):
        sequence = SEQUENCE.fullmatch(path)
        if sequence:
            ns, key = sequence.groups()
            try:
                info = check_sequence(data, path.removesuffix(".lfsequence"), files, dependencies, missing, external)
                result.setdefault(f"{ns}:{key}", {})["lfsequence"] = info
            except ValueError as error:
                errors.append(f"{path} {error}")
            continue
        m = RESOURCE.fullmatch(path)
        if not m:
            continue
        namespace, key, kind = m.groups()
        root = f"assets/{namespace}/lumenfx"
        skin = f"{root}/skins/{key}.lfskin"
        mesh = f"{root}/meshes/{key}.lfmesh"
        refs = [skin, mesh] if kind == "lfpose" else [skin]
        if kind == "lfinstances" and data[:4] == b"LFI1":
            refs.extend(f"{root}/skins/{key}.{suffix}" for suffix in ("lfpose", "lfmorph"))
        if kind == "lfattributes":
            refs = [f"{root}/skins/{key}.lfinstances"]
        for ref in refs:
            if ref not in files:
                (external if namespace in dependencies else missing).add(ref)
        try:
            if kind == "lfpose":
                info = check_pose(data, digests.get(skin), digests.get(mesh), files.get(skin))
            elif kind == "lfinstances":
                info = check_instances(data, digests.get(skin), files.get(skin))
            elif kind == "lfattributes":
                info = check_attributes(data, digests.get(refs[0]), files.get(refs[0]))
            else:
                info = check_morph(data, digests.get(skin), files.get(skin))
        except ValueError as error:
            errors.append(f"{path} {error}")
            continue
        info["dependencies"] = refs
        info["linked"] = all(ref in files for ref in refs)
        result.setdefault(f"{namespace}:{key}", {})[kind] = info
    for key, clips in result.items():
        if "lfinstances" in clips:
            group = clips["lfinstances"]
            skin = files.get(group["dependencies"][0])
            if skin is not None:
                group["merged"] = batch_budget(skin, group["count"], clips.get("lfmorph", {}).get("gpu"))
        if "lfpose" in clips and "lfmorph" in clips:
            pose, morph = clips["lfpose"], clips["lfmorph"]
            if "lfinstances" in clips:
                group = clips["lfinstances"]
                if group["format"] == "LFI1":
                    if pose["joints"] != 1:
                        errors.append(f"{key} LFI1 requires a rigid LFP1")
                    group["composed_pose_bytes"] = group["count"] * pose["frames"] * 64
                if morph["gpu"] is not None:
                    budget = morph["gpu"]
                    group["all_morph_bytes"] = (budget["shared_bytes"]
                                                + group["count"] * budget["additional_instance_bytes"])
                    group["all_placed_morph_bytes"] = group["all_morph_bytes"] + group["local_bytes"]
            if (pose["frames"] != morph["frames"] or pose["duration"] != morph["duration"]
                    or not math.isclose(pose["step"], morph["duration"] / morph["frames"], rel_tol=1e-12)):
                errors.append(f"{key} LFP1 and LFM1 clocks differ")
    return result
