# SPDX-License-Identifier: GPL-3.0-or-later
"""Source-side provenance. Only evaluate resources, never copy Blender graphs into a pack."""

def graph_nodes(tree):
    """Trace linked inputs backwards from active group outputs, including nested node groups."""
    pending = [tree]
    seen = set()
    kinds = set()
    while pending:
        group = pending.pop()
        if not group or group.as_pointer() in seen:
            continue
        seen.add(group.as_pointer())
        nodes = [n for n in group.nodes if n.type == "GROUP_OUTPUT" and n.is_active_output]
        reached = set()
        while nodes:
            node = nodes.pop()
            if node.as_pointer() in reached:
                continue
            reached.add(node.as_pointer())
            if not node.mute and node.type not in {"GROUP_OUTPUT", "GROUP_INPUT", "REROUTE", "GROUP"}:
                kinds.add(node.bl_idname)
            if node.type == "GROUP" and not node.mute:
                pending.append(node.node_tree)
            nodes.extend(link.from_node for socket in node.inputs for link in socket.links if not link.is_muted)
    return sorted(kinds)


def inspect(selected, options):
    result = []
    for obj in sorted(selected, key=lambda o: o.name):
        if obj.get("lumenfx_guide"):
            continue
        graphs, simulations = [], []
        for modifier in obj.modifiers:
            if not modifier.show_viewport:
                continue
            if modifier.type == "NODES":
                nodes = graph_nodes(modifier.node_group)
                graphs.append(dict(name=modifier.name, nodes=nodes, mode="evaluated",
                    time_dependent=any(x in nodes for x in ("GeometryNodeInputSceneTime",
                        "GeometryNodeSimulationOutput", "GeometryNodeBake"))))
            if modifier.type in {"CLOTH", "SOFT_BODY", "FLUID", "DYNAMIC_PAINT", "PARTICLE_SYSTEM"}:
                cache = getattr(modifier, "point_cache", None)
                simulations.append(dict(kind=modifier.type, name=modifier.name,
                    cache="unknown" if cache is None else "baked" if cache.is_baked else "live"))
        if obj.rigid_body:
            simulations.append(dict(kind="RIGID_BODY", shape=obj.rigid_body.collision_shape,
                                    mode="evaluated_transform"))
        if obj.rigid_body_constraint:
            simulations.append(dict(kind="RIGID_BODY_CONSTRAINT", mode="report_only",
                                    constraint=obj.rigid_body_constraint.type))
        keys = getattr(obj.data, "shape_keys", None)
        result.append(dict(name=obj.name, type=obj.type, geometry_nodes=graphs, simulation=simulations,
            shape_keys=[block.name for block in keys.key_blocks] if keys else [],
            animation="sampled" if options.animation else "current_frame"))
    return result


def summarize(report):
    destinations = {
        "surface": "mesh_or_distribution", "vertices": "loose_vertices", "points": "point_cloud",
        "field": "vector_field", "particles": "particle_positions", "mesh_with_distance": "signed_distance",
        "bones": "pose_report", "lens": "camera_report", "energy": "light_report",
        "scene_light": "scene_light",
        "strands": "curve_profile_mesh", "points_mapping": "point_birth", "vertices_mapping": "vertex_birth",
    }
    results = {}
    for frame in report["frames"]:
        for obj in frame.get("objects", ()):
            entry = results.setdefault(obj["name"], set())
            entry.update(dest for key, dest in destinations.items() if key in obj)
    for item in report["sources"]:
        outputs = results.get(item["name"], set())
        if "physics" in report:
            physics = report["physics"]
            if item["name"] in physics["colliders"]:
                outputs.add("swept_colliders")
            if any(f["name"] == item["name"] for f in physics["fields"]):
                outputs.add("particle_fields")
        if "skin" in report:
            outputs.add("gpu_pose" if item["type"] == "ARMATURE" else "gpu_skin")
            if "morph" in report["skin"] and item["type"] == "MESH":
                outputs.add("gpu_morph")
        if "volume" in report:
            outputs.add("sparse_volume")
        item["outputs"] = sorted(outputs)
        if item["animation"] == "sampled":
            for sim in item["simulation"]:
                if sim.get("cache") == "live":
                    report["unsupported"].append(f"{item['name']}: {sim['name']} cache is not baked. "
                                                 "Bake it before sampling non-consecutive frames")
    direct = [key for key in ("physics", "skin", "volume") if key in report]
    report["compatibility"] = dict(
        runtime=direct + (["effect"] if report["emitters"] else []),
        bake="sampled_frames" if len(report["frames"]) > 1 else "snapshot",
        omitted=list(dict.fromkeys(report["unsupported"])),
        material_bake_needed={key: item["bake_required"] for key, item in report["materials"].items()
                              if item["bake_required"]})
