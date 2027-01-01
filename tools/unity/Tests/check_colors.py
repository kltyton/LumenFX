"""Check Shader Graph literal, property and slot conversion without launching the editor."""
import argparse
from pathlib import Path
import subprocess

from check_nodes import build


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('data', type=Path)
    parser.add_argument('out', type=Path)
    args = parser.parse_args()
    directory = args.out.resolve()
    directory.mkdir(parents=True)
    command, env = build(args.data.resolve(), directory, 'ShaderGraphColorProbe.cs', ('LUMENFX_COLOR_PROBE',))
    subprocess.run(command, cwd=directory, env=env, check=True)
