# SPDX-License-Identifier: GPL-3.0-or-later
"""Run Blender Bullet in an isolated scene and return sampled rigid transforms."""
from contextlib import ExitStack

import bmesh
import bpy
from mathutils import Quaternion, Vector
import numpy as np


def body(context, scene, mesh, position, passive, cleanup):
    obj = bpy.data.objects.new("LumenFX Body", mesh)
    cleanup.callback(bpy.data.objects.remove, obj, do_unlink=True)
    obj.location = position
    obj.rotation_mode = "QUATERNION"
    scene.collection.objects.link(obj)
    view = scene.view_layers[0]
    view.objects.active = obj
    obj.select_set(True, view_layer=view)
    with context.temp_override(active_object=obj, object=obj,
                               selected_objects=[obj], selected_editable_objects=[obj]):
        if bpy.ops.rigidbody.object_add(type="PASSIVE" if passive else "ACTIVE") != {"FINISHED"}:
            raise ValueError("Blender could not create a rigid body")
    rb = obj.rigid_body
    rb.collision_shape = "BOX" if passive else "CONVEX_HULL"
    rb.use_margin = True
    rb.collision_margin = .0005
    rb.friction = .6
    return obj


def ground(context, scene, origin, height, cleanup):
    mesh = bpy.data.meshes.new("LumenFX Ground")
    cleanup.callback(bpy.data.meshes.remove, mesh, do_unlink=True)
    shape = bmesh.new()
    try:
        bmesh.ops.create_cube(shape, size=1)
        for p in shape.verts:
            p.co.x *= 2 * height
            p.co.y *= 2 * height
        shape.to_mesh(mesh)
    finally:
        shape.free()
    floor = body(context, scene, mesh, origin - Vector((0, 0, .5)), True, cleanup)
    floor.rigid_body.restitution = 1


def launch(scene, reach, strength, cleanup):
    obj = bpy.data.objects.new("LumenFX Impulse", None)
    cleanup.callback(bpy.data.objects.remove, obj, do_unlink=True)
    scene.collection.objects.link(obj)
    obj.location = (0, 0, -reach * .5)
    with bpy.context.temp_override(object=obj, active_object=obj):
        bpy.ops.object.forcefield_toggle()
    obj.field.type = "FORCE"
    obj.field.falloff_power = 0
    obj.field.strength = strength
    if abs(obj.field.strength - strength) > max(1.e-5, abs(strength) * 1.e-5):
        raise ValueError("Blender force-field limit exceeded. Lower density or burst strength")
    obj.field.keyframe_insert(data_path="strength", frame=2)
    cleanup.callback(bpy.data.actions.remove, obj.animation_data.action, do_unlink=True)
    obj.field.strength = 0
    obj.field.keyframe_insert(data_path="strength", frame=3)


def kick(actor, velocity, spin, fps, cleanup):
    """Use a one-frame kinematic handoff to seed Bullet linear and angular velocities."""
    rb = actor.rigid_body
    rb.kinematic = True
    rb.keyframe_insert(data_path="kinematic", frame=2)
    cleanup.callback(bpy.data.actions.remove, actor.animation_data.action, do_unlink=True)
    actor.keyframe_insert(data_path="location", frame=1)
    actor.keyframe_insert(data_path="rotation_quaternion", frame=1)
    actor.location += velocity / fps
    if spin.length:
        actor.rotation_quaternion = Quaternion(spin.normalized(), spin.length / fps)
    actor.keyframe_insert(data_path="location", frame=2)
    actor.keyframe_insert(data_path="rotation_quaternion", frame=2)
    rb.kinematic = False
    rb.keyframe_insert(data_path="kinematic", frame=3)


def sibling_pairs(pieces, levels):
    """Connect sibling groups even if a cutting region separated multiple islands."""
    groups = {}
    for index, piece in enumerate(pieces):
        if piece.fixed:
            continue
        for depth in range(1, levels):
            siblings = groups.setdefault(piece.path[:-depth], {})
            siblings.setdefault(piece.path[-depth], []).append(index)
    for siblings in groups.values():
        joined = list(siblings.pop(min(siblings)))
        while siblings:
            _, i, j, key = min(((pieces[i].center-pieces[j].center).length_squared, i, j, key)
                               for i in joined for key, leaves in siblings.items() for j in leaves)
            yield i, j
            joined.extend(siblings.pop(key))


def bind_children(context, scene, pieces, actors, levels, threshold, cleanup):
    for i, j in sibling_pairs(pieces, levels):
        joint = bpy.data.objects.new("LumenFX Bond", None)
        cleanup.callback(bpy.data.objects.remove, joint, do_unlink=True)
        joint.location = (actors[i].location + actors[j].location) * .5
        scene.collection.objects.link(joint)
        view = scene.view_layers[0]
        view.objects.active = joint
        joint.select_set(True, view_layer=view)
        with context.temp_override(active_object=joint, object=joint,
                                   selected_objects=[joint], selected_editable_objects=[joint]):
            if bpy.ops.rigidbody.constraint_add(type="FIXED") != {"FINISHED"}:
                raise ValueError("Unable to create a fixed fracture joint")
        bond = joint.rigid_body_constraint
        bond.object1, bond.object2 = actors[i], actors[j]
        bond.use_breaking = True
        bond.breaking_threshold = threshold


def simulate(context, pieces, center, bottom, options, initial_motion=None):
    if not bpy.app.build_options.bullet:
        raise ValueError("This Blender build lacks Bullet rigid bodies")
    fps = context.scene.render.fps / context.scene.render.fps_base
    with ExitStack() as cleanup:
        original = context.scene
        scene = bpy.data.scenes.new("LumenFX Bullet")
        cleanup.callback(bpy.data.scenes.remove, scene)
        scene.render.fps = original.render.fps
        scene.render.fps_base = original.render.fps_base
        scene.frame_start = 1
        scene.frame_end = options.frames
        scene.gravity = (0, 0, -9.81)
        view = scene.view_layers[0]
        with context.temp_override(scene=scene, view_layer=view):
            if bpy.ops.rigidbody.world_add() != {"FINISHED"}:
                raise ValueError("Blender could not create a temporary rigid body world")
            world = scene.rigidbody_world
            world.point_cache.frame_start = 1
            world.point_cache.frame_end = options.frames
            world.substeps_per_frame = 12
            world.solver_iterations = 20
            actors = []
            floor = bottom - center.z - options.fall
            reach = max((piece.center - center).length for piece in pieces)
            ground(context, scene, Vector((0, 0, floor)), 5 + reach * 4 + options.impulse * options.frames / fps * 4, cleanup)
            if world.collection:
                cleanup.callback(bpy.data.collections.remove, world.collection, do_unlink=True)
            # A single force-field pulse. Blender integrates field motion on top of its
            # frame step. Scale by the mean shard mass so presets work across mesh sizes.
            if options.impulse and getattr(options, "method", "") != "IMPACT":
                mean_mass = sum(max(.001, p.volume * options.density) for p in pieces) / len(pieces)
                launch(scene, reach, options.impulse * fps * fps * mean_mass, cleanup)
            for piece in pieces:
                position = piece.center - center
                actor = body(context, scene, piece.mesh, position, piece.fixed, cleanup)
                actor.rigid_body.collision_shape = "CONVEX_HULL"
                actor.rigid_body.mass = max(.001, piece.volume * options.density)
                actor.rigid_body.restitution = options.bounce
                if initial_motion is not None and not piece.fixed:
                    velocity, spin = initial_motion(piece, center)
                    kick(actor, velocity, spin, fps, cleanup)
                actors.append(actor)
            if getattr(options, "bond", 0) > 0 and options.levels > 1:
                try:
                    bind_children(context, scene, pieces, actors, options.levels, options.bond, cleanup)
                finally:
                    if world.constraints:
                        cleanup.callback(bpy.data.collections.remove, world.constraints, do_unlink=True)
            samples = []
            for frame in range(1, options.frames + 1):
                scene.frame_set(frame)
                view.update()
                graph = context.evaluated_depsgraph_get()
                poses = []
                for actor in actors:
                    world_matrix = actor.evaluated_get(graph).matrix_world.copy()
                    location = center + world_matrix.translation
                    rotation = world_matrix.to_quaternion()
                    if not np.isfinite([*location, *rotation]).all():
                        raise ValueError(f"Unstable Bullet result at frame {frame}")
                    poses.append((location, rotation))
                samples.append(poses)
            if all((samples[-1][i][0] - samples[1][i][0]).length < 1.e-7 for i in range(len(pieces))):
                raise ValueError("Blender did not advance the isolated Bullet simulation")
            return samples
