"""Blender background test fixture. Create a UV cube with two distinct color rows."""
import sys
from pathlib import Path

import bpy


def generate(folder):
    folder.mkdir(parents=True)
    bpy.ops.wm.read_factory_settings(use_empty=True)
    bpy.ops.mesh.primitive_cube_add(size=2)
    cube = bpy.context.object
    mat = bpy.data.materials.new('checker')
    mat.use_nodes = True
    cube.data.materials.append(mat)
    tex = mat.node_tree.nodes.new('ShaderNodeTexImage')
    image = bpy.data.images.new('stripes', 32, 32, alpha=False)
    image.pixels.foreach_set(([1., .2, 0., 1.] * 512) + ([0., .3, 1., 1.] * 512))
    image.update()
    image.pack()
    tex.image = image
    mat.node_tree.links.new(tex.outputs['Color'], mat.node_tree.nodes['Principled BSDF'].inputs['Base Color'])
    variants = {
        'raw': {},
        'draco': {'export_draco_mesh_compression_enable': True},
        'meshopt': {'export_meshopt_compression_enable': True},
        'basis': {'export_image_add_compressed_images': True, 'export_compressed_images_type': 'KTX2',
                  'export_compressed_images_fallback': False},
        'webp': {'export_image_format': 'WEBP'},
    }
    for name, options in variants.items():
        result = bpy.ops.export_scene.gltf(filepath=str(folder / (name + '.glb')), export_format='GLB',
                                           export_animations=False, **options)
        if result != {'FINISHED'}:
            raise RuntimeError(name)


if __name__ == '__main__':
    generate(Path(sys.argv[sys.argv.index('--')+1]))
