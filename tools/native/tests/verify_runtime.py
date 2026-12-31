"""Check an existing LumenFX runtime JAR using a local JDK and the target's LWJGL core + native JARs."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import subprocess
import tempfile
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
NATIVE = HERE.parents[2] / "common/native"
PROBE = "com.kltyton.lumenfx.client.simulation.niagara.NativeLibraryProbe"


def required_libraries(artifact):
    required = (NATIVE / "libraries.txt").read_text(encoding="utf-8").splitlines()
    hashes = {}
    with ZipFile(artifact) as jar:
        for path in required:
            if jar.namelist().count(path) != 1 or not jar.getinfo(path).file_size:
                raise ValueError(f"Missing, empty or duplicate {path} in {artifact}")
            data = jar.read(path)
            if not path.startswith("windows/") and data != (NATIVE / "prebuilt" / path).read_bytes():
                raise ValueError(f"Prebuilt mismatch for {path} in {artifact}")
            hashes[path] = hashlib.sha256(data).digest()
    return hashes


def run(args, temp):
    hashes = required_libraries(args.artifact)
    probes = args.probe_classes
    if probes is None:
        probes = temp / "classes"
        probes.mkdir()
        subprocess.run([args.javac, "-encoding", "UTF-8", "-proc:none", "-d", probes, "-cp",
                        os.pathsep.join(map(str, (args.artifact, args.lwjgl))),
                        HERE / "NativeLibraryProbe.java", HERE / "NativeWaveProbe.java"], check=True)
    libraries = temp / "extracted"
    libraries.mkdir()
    classpath = os.pathsep.join(map(str, (args.artifact, probes, args.lwjgl, args.natives)))
    result = subprocess.run([args.java, "-Xcheck:jni", "--enable-native-access=ALL-UNNAMED",
                             f"-Dorg.lwjgl.system.SharedLibraryExtractPath={libraries}",
                             f"-Djava.io.tmpdir={temp}", "-cp", classpath, PROBE],
                            stdout=subprocess.PIPE, text=True, check=True)
    print(result.stdout, end="")
    # Use the JVM identity, including when a native JDK runs via Rosetta or QEMU.
    identity = re.search(r"Loaded math and audio on (.+) (\S+), AVX2=", result.stdout)
    if not identity:
        raise ValueError("Probe did not finish")
    system, arch = identity.groups()
    platform = "windows" if system.startswith("Windows") else {"Mac OS X": "macos", "Linux": "linux"}[system]
    arch = {"amd64": "x64", "x86_64": "x64", "aarch64": "arm64", "arm64": "arm64"}[arch.lower()]
    expected = {Path(p).name: h for p, h in hashes.items() if p.startswith(f"{platform}/{arch}/")}
    if len(expected) != 2:
        raise ValueError(f"Unsupported platform: {platform}/{arch}")
    for name, sha in expected.items():
        files = list(libraries.rglob(name))
        if len(files) != 1 or hashlib.sha256(files[0].read_bytes()).digest() != sha:
            raise ValueError(f"Expected extraction of the candidate's {name} in {libraries}")
        print(f"{platform}/{arch}/lumenfx/{name} {sha.hex()}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for jar in ("artifact", "lwjgl", "natives"):
        parser.add_argument(jar, type=Path)
    parser.add_argument("--java", default="java")
    parser.add_argument("--javac", default="javac")
    parser.add_argument("--probe-classes", type=Path, help="Precompiled test directory for JRE-only runners")
    parser.add_argument("--work", type=Path, help="Parent of the isolated extraction directory")
    options = parser.parse_args()
    with tempfile.TemporaryDirectory(dir=options.work, prefix="lumenfx-jni-") as directory:
        run(options, Path(directory).resolve())
