"""Offline command line. Run with python -m tools.gltf."""
import argparse
import json
import sys

from .pack import bake


def main():
    p = argparse.ArgumentParser(description='Bake glTF 2 into a new LumenFX resource pack')
    p.add_argument('source', help='Local .gltf or .glb file')
    p.add_argument('output', help='New resource pack folder')
    p.add_argument('--id', dest='identifier', required=True, help='namespace:effect/path')
    p.add_argument('--scene', type=int)
    p.add_argument('--variant', type=int, help='KHR_materials_variants index')
    p.add_argument('--blender', help='Trusted Blender executable for Draco, meshopt and BasisU')
    p.add_argument('--prefer-core', action='store_true', help='Skip optional Blender codecs when fallback data exists')
    p.add_argument('--material-mode', choices=('core', 'studio'), default='core')
    p.add_argument('--light-direction', nargs=3, type=float, default=(.35, .8, .4), help='Studio light XYZ')
    p.add_argument('--ambient', type=float, default=.2, help='Studio ambient intensity')
    p.add_argument('--exposure', type=float, default=1., help='Studio output multiplier')
    p.add_argument('--spot-lights', action='store_true',
                   help='Bake KHR_lights_punctual spots as unshadowed, timed scene lights')
    p.add_argument('--studio-sun', type=int, help='Use this directional light node for Studio mesh lighting')
    p.add_argument('--sun-scale', type=float, default=1., help='Studio direct lighting per authored lux')
    p.add_argument('--scene-transmission', action='store_true',
                   help='Use a scene-color sample for clear Studio transmission, including thin tinted surfaces')
    p.add_argument('--clip', type=int, help='Animation index')
    p.add_argument('--timeline', help='Local JSON sidecar with animation layers, fades, masks and socket events')
    p.add_argument('--time', type=float, default=0., help='Pose or start time in seconds')
    p.add_argument('--fps', type=int, help='Bake a looping sequence instead of a single pose')
    p.add_argument('--overlay', type=int, help='Second animation index')
    p.add_argument('--mix', type=float, default=1., help='Overlay weight from 0 to 1')
    p.add_argument('--mask', nargs='+', type=int, help='Only apply overlay to these node indices')
    p.add_argument('--root-motion', type=int, help='Report world translation samples for this node')
    p.add_argument('--skin-node', type=int, action='append',
                   help='Export a skeletal or instanced mesh node as an LFSK GPU skin, repeatable')
    p.add_argument('--morph-targets', action='store_true',
                   help='Export LFM1 or LFM2 (authored tangents) with poses or compact.')
    p.add_argument('--skin-playback', choices=('single', 'poses', 'compact'), default='single',
                   help='With --skin-node and --fps, poses adds an LFP1 joint clip. Compact also keeps only the first LFMesh preview.')
    try:
        result = bake(**vars(p.parse_args()))
    except (ValueError, OSError, LookupError, TypeError, OverflowError, ImportError) as exc:
        p.error(f'{type(exc).__name__}: {exc}')
    json.dump(result, sys.stdout, indent=2, allow_nan=False)
    print()


if __name__ == '__main__':
    main()
