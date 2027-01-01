"""Exercise malformed Shader Graph bindings using Unity's managed assemblies only."""

import argparse
from pathlib import Path
import subprocess

from check_nodes import build


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path, help="Unity Editor/Data directory")
    parser.add_argument("output", type=Path, help="New scratch directory outside the project")
    parser.add_argument("--only", nargs="+", default=[], help="Individual case names from ShaderGraphBindingTests.cs")
    args = parser.parse_args()
    work = args.output.resolve()
    work.mkdir(parents=True)
    command, env = build(args.data.resolve(), work, "ShaderGraphBindingTests.cs", ("LUMENFX_BINDING_FAILURES",))
    return subprocess.run([*command, *args.only], cwd=work, env=env).returncode


if __name__ == "__main__":
    raise SystemExit(main())
