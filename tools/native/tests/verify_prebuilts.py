"""Validate Linux and macOS JNI binaries without executing foreign code. Uses only Python 3."""
import argparse
import hashlib
from pathlib import Path
import re
from struct import unpack_from

ROOT = Path(__file__).resolve().parents[3]
NATIVE = ROOT / "common/native"


def require(condition, error):
    if not condition:
        raise ValueError(error)


def cstring(data, offset):
    return data[offset:data.index(b"\0", offset)].decode("ascii")


def elf(data, arch, name):
    require(data[:6] == b"\x7fELF\x02\x01" and unpack_from("<HH", data, 16) ==
            (3, {"x64": 62, "arm64": 183}[arch]), f"Wrong ELF type or architecture: {name} {arch}")
    start = unpack_from("<Q", data, 40)[0]
    size, count = unpack_from("<HH", data, 58)
    headers = [unpack_from("<IIQQQQIIQQ", data, start + i * size) for i in range(count)]
    dyntab = next(h for h in headers if h[1] == 6)
    dynsym = next(h for h in headers if h[1] == 11)
    strtab = headers[dynsym[6]]
    names = data[strtab[4]:strtab[4] + strtab[5]]
    tags = [unpack_from("<qQ", data, i) for i in range(dyntab[4], dyntab[4] + dyntab[5], dyntab[9])]
    require([cstring(names, v) for tag, v in tags if tag == 14] == [name], f"Wrong SONAME: {name}")
    require(not any(tag in (15, 29) for tag, _ in tags), f"Unexpected RPATH/RUNPATH: {name}")
    dependencies = {cstring(names, v) for tag, v in tags if tag == 1}
    loader = {"x64": "ld-linux-x86-64.so.2", "arm64": "ld-linux-aarch64.so.1"}[arch]
    require(dependencies <= {loader, "libc.so.6", "libdl.so.2", "libm.so.6", "libpthread.so.0", "librt.so.1"},
            f"Unexpected ELF dependencies: {dependencies}")
    versions = [tuple(map(int, v.split(b"."))) for v in re.findall(rb"GLIBC_([0-9.]+)\0", names)]
    require(versions and max(versions) <= (2, 17), f"glibc > 2.17 or unversioned glibc: {versions}")
    exports = set()
    for i in range(dynsym[4], dynsym[4] + dynsym[5], dynsym[9]):
        key, info, visibility, section = unpack_from("<IBBH", data, i)
        if section and info >> 4 in (1, 2) and visibility & 3 in (0, 3):
            exports.add(cstring(names, key))
    return exports


def verify_adhoc(data, offset):
    # Zig signs arm64 Mach-O libraries in place. Check every code page against the CodeDirectory.
    magic, _, count = unpack_from(">III", data, offset)
    require(magic == 0xFADE0CC0, "Missing Mach-O signature superblob")
    entries = dict(unpack_from(">II", data, offset + 12 + i * 8) for i in range(count))
    start = offset + entries[0]
    magic, _, _, flags, hashes, _, _, pages, limit, width, kind, _, power = unpack_from(">9I4B", data, start)
    require(magic == 0xFADE0C02 and flags & 2 and kind == 2 and width == 32 and limit == offset,
            "Unexpected Mach-O ad hoc signature format")
    length = 1 << power
    require(pages == (limit + length - 1) // length, "Inconsistent Mach-O code page count")
    for page in range(pages):
        digest = hashlib.sha256(data[page * length:min(limit, (page + 1) * length)]).digest()
        pos = start + hashes + page * width
        require(digest == data[pos:pos + width], f"Invalid Mach-O signature at page {page}")


def macho(data, arch, name):
    magic, cpu, _, filetype, count = unpack_from("<5I", data)
    require(magic == 0xFEEDFACF and cpu == {"x64": 0x01000007, "arm64": 0x0100000C}[arch]
            and filetype == 6, f"Wrong Mach-O type or architecture: {name} {arch}")
    commands = {}
    pos = 32
    for _ in range(count):
        tag, size = unpack_from("<II", data, pos)
        if tag in (0xC, 0x80000018, 0x8000001F, 0x80000023):
            dependency = cstring(data, pos + unpack_from("<I", data, pos + 8)[0])
            require(dependency == "/usr/lib/libSystem.B.dylib", f"Unexpected Mach-O dependency: {dependency}")
        commands[tag] = pos + 8
        pos += size
    ident = commands[0xD]
    require(cstring(data, ident - 8 + unpack_from("<I", data, ident)[0]) == "@rpath/" + name,
            f"Wrong install name: {name}")
    require(unpack_from("<II", data, commands[0x32]) == (1, 11 << 16), "Expected macOS 11.0 target")
    if arch == "arm64":
        verify_adhoc(data, unpack_from("<I", data, commands[0x1D])[0])
    table, _, strings, _ = unpack_from("<4I", data, commands[2])
    first, count = unpack_from("<II", data, commands[0xB] + 8)
    exports = {cstring(data, strings + unpack_from("<I", data, table + 16 * i)[0])
               for i in range(first, first + count)}
    return {symbol[1:] for symbol in exports if symbol.startswith("_Java_")}


def check(root):
    required = (NATIVE / "libraries.txt").read_text(encoding="utf-8").splitlines()
    verified = set()
    for lib in ("math", "audio"):
        verified.add(f"windows/x64/lumenfx/lumenfx_{lib}.dll")
        expected = {key for src in (NATIVE / lib).rglob("*.cpp")
                    for key in re.findall(r"\b(Java_\w+)\s*\(", src.read_text(encoding="utf-8"))}
        require(expected, f"No JNI exports found in {lib} sources")
        declared = set()
        for cls in {symbol[5:].rsplit("_", 1)[0] for symbol in expected}:
            src = ROOT / "common/src/main/java" / (cls.replace("_", "/") + ".java")
            methods = re.findall(r"\bstatic\s+native\b[^;{}]*?\b(\w+)\s*\(", src.read_text(encoding="utf-8"))
            declared.update(f"Java_{cls}_{method}" for method in methods)
        require(declared == expected, f"{lib}: mismatched Java declarations {sorted(declared ^ expected)}")
        for system, ext, parser in (("linux", "so", elf), ("macos", "dylib", macho)):
            for arch in ("x64", "arm64"):
                path = root / system / arch / "lumenfx" / f"liblumenfx_{lib}.{ext}"
                data = path.read_bytes()
                exports = parser(data, arch, path.name)
                require(exports == expected, f"{path}: mismatched exports {sorted(exports ^ expected)}")
                relative = path.relative_to(root).as_posix()
                verified.add(relative)
                print(relative, len(exports), hashlib.sha256(data).hexdigest())
    require(sorted(required) == sorted(verified), "Native library manifest does not match the platform matrix")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path, nargs="?", default=NATIVE / "prebuilt")
    check(parser.parse_args().root)
