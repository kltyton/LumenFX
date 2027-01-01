# SPDX-License-Identifier: GPL-3.0-or-later
"""Blender dependency graph -> bounded, deterministic LumenFX pack."""
import hashlib
import json
import math
from pathlib import Path
import re
from tempfile import TemporaryDirectory
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

import numpy as np
from mathutils import Matrix

from . import bake, compatibility, distance, geometry, lights, material, physics, points, skin, strands, volume


def document(data):
    return json.dumps(data, allow_nan=False, ensure_ascii=False, sort_keys=True, indent=2).encode("utf-8")


def digest(data):
    return hashlib.sha256(data).hexdigest()


def identifier(value):
    if not re.fullmatch(r"[a-z0-9_-][a-z0-9_.-]{0,62}:[a-z0-9_-][a-z0-9_./-]{0,126}", value):
        raise ValueError("Use a namespace:path in lower case")
    namespace, path = value.split(":")
    if any(not p or p in {".", ".."} for p in path.split("/")):
        raise ValueError("Empty or relative path segments are forbidden")
    return namespace, path


def unchanged(path, data):
    if not path.is_file() or path.stat().st_size != len(data):
        return False
    with path.open("rb") as old:
        return hashlib.file_digest(old, "sha256").hexdigest() == digest(data)


class Pack:
    def __init__(self, name, quality):
        self.namespace, self.path = identifier(name)
        self.budget, self.particles = {"LOW": (32, 256), "MEDIUM": (96, 1024),
                                       "HIGH": (256, 4096)}[quality]
        self.files = {}
        self.bytes = 0
        self.emitters = []
        self.materials = {}
        self.frame_materials = {}
        self.baked = {}
        self.distance_meshes = {}
        self.report = dict(schema="lumenfx.blender.report.v1", effect=name, quality=quality,
                           materials={}, frames=[], unsupported=[], dependencies={}, sources=[])
        self.add("pack.mcmeta", document(dict(pack=dict(pack_format=34, min_format=15,
                 max_format=200, supported_formats=dict(min_inclusive=15, max_inclusive=200),
                 description=f"LumenFX · {name}"))))

    def add(self, name, data):
        if name in self.files:
            if self.files[name] != data:
                raise ValueError(f"Resource collision for {name}")
            return
        self.bytes += len(data)
        if self.bytes > self.budget * 1024 ** 2:
            raise ValueError(f"Pack exceeds {self.budget} MiB uncompressed. Reduce frames or mesh density")
        self.files[name] = data

    def asset(self, folder, extension, payload, raw=False):
        name = f"{self.path}/{digest(payload)[:24]}"
        resource = f"{folder}/{name}.{extension}"
        self.add(f"assets/{self.namespace}/{resource}", payload)
        reference = name if folder.startswith("lumenfx/") and not raw else resource
        return f"{self.namespace}:{reference}"

    def bind(self, mat, baked):
        pointer = (mat.as_pointer() if mat else 0, baked)
        if pointer in self.frame_materials:
            return self.frame_materials[pointer]
        definition, info = material.convert(mat, self, baked)
        key = "m_" + digest(document([definition, info]))[:20]
        self.materials[key] = definition
        self.report["materials"][key] = info
        self.frame_materials[pointer] = key
        return key

    def distance_mesh(self, mesh, transform, payload, names):
        key = digest(payload)
        if key not in self.distance_meshes:
            field, bounds = distance.bake(mesh, transform, self.report["quality"])
            field_id = self.asset("lumenfx/meshes", "lfdf", field, raw=True)
            geometry_id = self.asset("lumenfx/geometry", "lfmesh", payload, raw=True)
            metadata = dict(format_version=1, geometry_stage="render", distance_field=field_id,
                            settings=dict(bAllowCPUAccess=True),
                            materials=[dict(slot=name, imported_slot=name) for name in names],
                            lods=[dict(geometry=geometry_id, bounds=bounds, screen_size=0)])
            self.distance_meshes[key] = self.asset("lumenfx/meshes", "json", document(metadata))
        return self.distance_meshes[key]

    def emit(self, payload, names, delay, duration, mode, count, resource=None):
        if len(self.emitters) >= 256:
            raise ValueError("EffectDefinition permits at most 256 emitters. Split the selection or frame range")
        name = f"sample_{len(self.emitters)}"
        if resource is None:
            resource = self.asset("lumenfx/meshes", "lfmesh", payload)
        item = dict(name=name, delay=delay, duration=duration, loop=False,
                    lifetime=duration, local_space=True, max_particles=1,
                    bursts=[dict(time=0, min=1, max=1)])
        if mode == "MESH":
            item.update(renderer="mesh", material=names[0],
                        mesh=dict(entries=[dict(asset=resource,
                            materials=[dict(default_material=k) for k in names])]))
        else:
            samples = count if mode == "CLOUD" else self.particles
            if samples > self.particles:
                raise ValueError(f"Point cloud needs {samples} particles. Preset allows {self.particles}")
            item.update(renderer="sprite", material="points", width=.035, height=.035,
                        max_particles=samples, bursts=[dict(time=0, min=samples, max=samples)],
                        shape=dict(type="mesh", size=[1, 1, 1], unity=dict(rotation=[0, 0, 0, 1],
                            mesh=dict(asset=resource, placement="Vertex" if mode == "CLOUD" else mode,
                                      vertex_mode="Loop" if mode == "CLOUD" else "Random",
                                      use_vertex_color=True))))
            self.materials["points"] = dict(fragment_shader="lumenfx:core/color", blend="alpha")
        self.emitters.append(item)
        return name

    def finish(self):
        if self.emitters:
            effect = dict(format_version=2, materials=self.materials, emitters=self.emitters)
            self.add(f"assets/{self.namespace}/lumenfx/effects/{self.path}.json", document(effect))
        elif not any(key in self.report for key in ("volume", "skin", "physics")):
            raise ValueError("No supported visible geometry in selection. Check instances and geometry outputs")
        self.report["dependencies"] = {key: digest(value) for key, value in self.files.items()}
        self.report.update(bytes=self.bytes, emitters=len(self.emitters))
        compatibility.summarize(self.report)
        return self

    def write(self, path):
        path = Path(path)
        if path.suffix.lower() != ".zip":
            raise ValueError("Expected a .zip destination")
        report = path.with_suffix(".lumenfx-report.json")
        with TemporaryDirectory(dir=path.parent) as staging:
            temp = Path(staging) / "pack.zip"
            with ZipFile(temp, "w") as archive:
                for name, payload in sorted(self.files.items()):
                    archive.writestr(ZipInfo(name), payload, compress_type=ZIP_DEFLATED)
            with temp.open("rb") as packed:
                checksum = hashlib.file_digest(packed, "sha256").hexdigest()
            details = document(dict(self.report, archive_sha256=checksum))
            draft = Path(staging) / "report.json"
            draft.write_bytes(details)
            changed = not path.is_file() or path.stat().st_size != temp.stat().st_size
            if not changed:
                with path.open("rb") as old:
                    changed = hashlib.file_digest(old, "sha256").hexdigest() != checksum
            if changed:
                temp.replace(path)
            if not unchanged(report, details):
                draft.replace(report)
            return changed


def bake_particles(output, obj, base, delay, duration, record, attributes):
    for system in obj.particle_systems:
        if system.settings.type != "EMITTER":
            output.report["unsupported"].append(f"{obj.name}: convert {system.name} hair to a bevelled curve")
            continue
        if system.settings.render_type in {"OBJECT", "COLLECTION"}:
            # Object particles are already in depsgraph.object_instances.
            continue
        alive = []
        for particle in system.particles:
            if particle.alive_state == "ALIVE":
                if len(alive) >= output.particles:
                    raise ValueError(f"{system.name} exceeds {output.particles} live particles")
                alive.append(particle)
        if not alive:
            continue
        # Blender particle locations are already in world space.
        coords = geometry.positions(np.array([tuple(p.location) for p in alive]), base)
        emitter = output.emit(geometry.point_source(coords), [], delay, duration, "CLOUD", len(alive))
        state = dict(system=system.name, emitter=emitter, count=len(alive))
        if attributes:
            state["velocities"] = (np.array([tuple(p.velocity) for p in alive]) @
                                   np.asarray(base)[:3, :3].T).tolist()
            state["birth"] = [p.birth_time for p in alive]
        record.setdefault("particles", []).append(state)


def bake_object(output, graph, obj, transform, base, options, delay, duration, record, batch=None):
    if obj.field and obj.field.type != "NONE":
        record["force"] = dict(type=obj.field.type, strength=obj.field.strength)
        output.report["unsupported"].append(f"{obj.name}: bake the force to a lumenfx_field grid")
    if obj.rigid_body:
        record["body"] = dict(type=obj.rigid_body.type, shape=obj.rigid_body.collision_shape,
                              mass=obj.rigid_body.mass, friction=obj.rigid_body.friction)
    if obj.constraints:
        record["constraints"] = [constraint.type for constraint in obj.constraints]
    if obj.particle_systems:
        bake_particles(output, obj, base, delay, duration, record, options.attributes)
    if obj.type not in {"MESH", "CURVE", "FONT", "SURFACE", "META", "POINTCLOUD", "CURVES"}:
        if obj.type in {"LIGHT", "CAMERA"}:
            if obj.type == "LIGHT":
                lights.capture(obj, record)
            else:
                record.update(lens=obj.data.lens)
        elif obj.type != "EMPTY":
            output.report["unsupported"].append(f"{obj.name}: {obj.type}")
        return
    record["modifiers"] = [mod.type for mod in obj.modifiers if mod.show_viewport]
    record["simulation"] = "B" if obj.rigid_body or obj.modifiers or getattr(obj.data, "shape_keys", None) else "A"
    geom = obj.evaluated_geometry()
    cloud = geom.pointcloud
    if geom.volume:
        output.report["unsupported"].append(f"{obj.name}: volume data needs an offline volume conversion")
    if geom.curves and obj.type in {"MESH", "POINTCLOUD", "CURVES"}:
        output.report["unsupported"].append(f"{obj.name}: use Curve profiles for ribbons or tubes")
    for data in (cloud, geom.mesh):
        if data and "lumenfx_field" in data.attributes:
            payload = geometry.vector_field(data, transform)
            record["field"] = output.asset("lumenfx/vector_fields", "lfvf", payload)
            return
    if cloud and len(cloud.points):
        points.emit(output, cloud, obj, transform, options, record, delay, duration, cloud=True)
    if obj.type in {"POINTCLOUD", "CURVES"} and not geom.mesh:
        return
    if obj.type == "MESH" and not geom.mesh:
        return
    mesh = obj.to_mesh(preserve_all_data_layers=True, depsgraph=graph)
    if mesh is None:
        return
    try:
        if not len(mesh.vertices):
            return
        if len(mesh.loops) > output.budget * 1024 ** 2 // (60 + 8 * len(mesh.uv_layers)):
            raise ValueError("Corner data exceeds the selected mesh budget")
        if options.attributes:
            record["source"] = geometry.gather_attributes(mesh, obj)
        if not mesh.polygons:
            if mesh.edges:
                output.report["unsupported"].append(f"{obj.name}: curve edges exported as points. Add bevel for a mesh")
            points.emit(output, mesh, obj, transform, options, record, delay, duration, cloud=False)
            return
        slots = {}
        for i in np.unique(geometry.read(mesh.polygons, "material_index", 1, np.int32)):
            slot = int(i)
            mat = obj.material_slots[slot].material if slot < len(obj.material_slots) else None
            if not mat and slot < len(mesh.materials):
                mat = mesh.materials[slot]
            baked = output.baked.get((obj.original.as_pointer(), slot))
            if output.baked and baked is None:
                raise ValueError("Missing baked material. Realize geometry instances before baking")
            slots[slot] = output.bind(mat, baked) if options.mode == "MESH" else f"slot_{i}"
        if batch is not None:
            batch.add(geometry.surface_channels(mesh, transform, slots, record.get("source")), record)
            record["triangles"] = len(mesh.loop_triangles)
            return
        payload, names = geometry.surface(mesh, transform, slots, record.get("source"), options.distance_field)
        resource = None
        if options.distance_field:
            resource = output.distance_mesh(mesh, transform, payload, names)
            record["mesh_with_distance"] = resource
        record["surface"] = output.emit(payload, names, delay, duration, options.mode, 0, resource)
        record["triangles"] = len(mesh.loop_triangles)
    finally:
        obj.to_mesh_clear()


def collect(context, options):
    scene = context.scene
    selected = set(context.selected_objects)
    if not selected:
        raise ValueError("Select at least one object or collection instance")
    if context.mode != "OBJECT":
        raise ValueError("Switch to Object Mode to export evaluated geometry")
    output = Pack(options.effect_id, options.quality)
    output.report["sources"] = compatibility.inspect(selected, options)
    scene_lights = getattr(options, "scene_lights", False)
    if scene_lights and options.mode != "MESH":
        raise ValueError("Scene lights require Mesh particles output")
    channels = getattr(options, "bake_surface", False)
    if channels and (options.mode != "MESH" or options.bake_color == "OFF"):
        raise ValueError("Surface channels require Mesh particles and a Cycles bake resolution")
    scale = options.scale * scene.unit_settings.scale_length
    if not math.isfinite(scale) or scale <= 0:
        raise ValueError("Expected positive blocks per metre")
    base = geometry.basis(scale)
    if options.space == "ACTIVE":
        if context.active_object not in selected:
            raise ValueError("Local export requires a selected active anchor")
        base = base @ context.active_object.matrix_world.inverted()
    start, subframe = scene.frame_current, scene.frame_subframe
    fps = scene.render.fps / scene.render.fps_base
    first_frame, last_frame = scene.frame_start, scene.frame_end
    grouped = getattr(options, "batch_fragments", False)
    fragments = all("lumenfx_fragment" in o for o in selected)
    if grouped:
        if not fragments or not options.animation or options.mode != "MESH" or options.distance_field:
            raise ValueError("Frame batching requires only animated fragment meshes with distance fields off")
        output.report["batch_fragments"] = True
    if options.animation and options.fragment_clip and fragments and options.mode != "PHYSICS":
        clips = {(int(o["lumenfx_clip_start"]), int(o["lumenfx_clip_end"])) for o in selected}
        if len(clips) != 1:
            raise ValueError("Different fragment clip ranges selected. Choose a common scene range instead")
        first_frame, last_frame = clips.pop()
        if first_frame > last_frame or first_frame < -1048574 or last_frame > 1048574:
            raise ValueError("Invalid fragment clip range")
        sampled = len(range(first_frame, last_frame + 1, options.step))
        if not grouped and len(selected) * sampled > 256:
            raise ValueError(f"{len(selected)} fragments × {sampled} samples exceeds 256. Increase the frame step")
        output.report["fragment_clip"] = dict(start=first_frame, end=last_frame, mode="baked_transforms")
    frames = range(first_frame, last_frame + 1, options.step) if options.animation else [start]
    if len(frames) > 256:
        raise ValueError("Select at most 256 samples per export")
    output.report.update(fps=fps, scale=scale, space=options.space)
    try:
        if options.mode == "CURVES":
            return strands.collect(context, selected, output, frames, options, base, fps)
        if options.mode == "PHYSICS":
            return physics.collect(context, selected, output, frames, options, base, fps)
        if options.mode == "SKIN":
            return skin.collect(context, selected, output, frames, options, base, fps)
        if options.mode == "VOLUME":
            origin = Matrix.Scale(scale, 4)
            if options.space == "ACTIVE":
                origin = origin @ context.active_object.matrix_world.inverted()
            return volume.collect(context, selected, output, frames, options, origin)
        for frame in frames:
            # Instances share their evaluated surface. Drivers can change it next frame.
            output.frame_materials.clear()
            if options.animation:
                scene.frame_set(frame)
            if options.bake_color != "OFF":
                if options.mode != "MESH":
                    raise ValueError("Cycles textures require mesh particle output")
                output.baked = bake.selection(context, selected, int(options.bake_color), channels)
            delay = (frame - frames[0]) / fps
            duration = min(options.step, last_frame - frame + 1) / fps if options.animation else options.duration
            sample = dict(frame=frame, seconds=delay, objects=[])
            first = len(output.emitters)
            batch = geometry.FragmentBatch(output.budget * 1024 ** 2) if grouped else None
            for graph, obj, world in geometry.evaluated_objects(context, selected):
                transform = base @ world
                if obj.get("lumenfx_guide"):
                    continue
                record = dict(name=obj.name, type=obj.type, transform=[list(row) for row in transform])
                if "lumenfx_fragment" in obj:
                    record["fragment"] = dict(index=int(obj["lumenfx_fragment"]),
                                              mass_kg=obj.get("lumenfx_mass_kg"), volume_m3=obj.get("lumenfx_volume_m3"))
                    if "lumenfx_path" in obj:
                        record["fragment"].update(path=obj["lumenfx_path"], partition=obj["lumenfx_partition"],
                                                  fixed=bool(obj["lumenfx_fixed"]), source_slot=obj["lumenfx_source_slot"])
                        if "lumenfx_inertia" in obj:
                            record["fragment"]["inertia_kg_m2"] = list(obj["lumenfx_inertia"])
                if options.attributes and obj.pose:
                    record["bones"] = {b.name: [list(row) for row in transform @ b.matrix] for b in obj.pose.bones}
                try:
                    bake_object(output, graph, obj, transform, base, options, delay, duration, record, batch)
                    if grouped and ("batch" not in record or "fragment" not in record or len(output.emitters) != first):
                        raise ValueError("Batch only plain fragment surfaces with no auxiliary emitters")
                except (ValueError, RuntimeError, TypeError, IndexError) as error:
                    raise ValueError(f"{obj.name} at frame {frame}: {error}") from error
                sample["objects"].append(record)
            if batch is not None:
                batch.emit(output, delay, duration)
            fields = [obj["field"] for obj in sample["objects"] if "field" in obj]
            if fields:
                if len(fields) != 1 or first == len(output.emitters):
                    raise ValueError(f"Frame {frame}: select one vector field with at least one emitter")
                for emitter in output.emitters[first:]:
                    emitter["noise"] = dict(mode="vector_field", field=fields[0], strength=[1, 1, 1])
            output.report["frames"].append(sample)
        if scene_lights:
            lights.emit(output, options, (last_frame - first_frame + 1) / fps if options.animation else options.duration)
    finally:
        if options.animation:
            scene.frame_set(start, subframe=subframe)
    return output.finish()
