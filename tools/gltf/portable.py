"""Use only Blender's portable MIT encoders, without importing bpy or the addon."""
from importlib.util import module_from_spec, spec_from_file_location
from pathlib import Path


def _load(name):
    path = Path(__file__).resolve().parents[1] / 'blender' / 'lumenfx_blender' / (name + '.py')
    spec = spec_from_file_location(name, path)
    module = module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


lfmesh = _load('lfmesh')
punctual = _load('punctual')
