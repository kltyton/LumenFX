# LumenFX JNI libraries

Every loader target packages the math and audio libraries listed in
[`libraries.txt`](../../common/native/libraries.txt). LWJGL selects the resource
directory from the **JVM** platform and architecture, then extracts the mapped
library name. Keep these paths intact when remapping or repacking a JAR.

| JVM | Resource directory | LWJGL core classifier |
| --- | --- | --- |
| Windows x64 | `windows/x64/lumenfx` | `natives-windows` |
| Linux x64 | `linux/x64/lumenfx` | `natives-linux` |
| Linux ARM64 | `linux/arm64/lumenfx` | `natives-linux-arm64` |
| macOS Intel | `macos/x64/lumenfx` | `natives-macos` |
| macOS Apple Silicon | `macos/arm64/lumenfx` | `natives-macos-arm64` |

The Linux libraries target glibc 2.17 or later. The x64 baseline uses SSE2 with
runtime dispatch to AVX2. The Mach-O deployment target is macOS 11. A JVM or a
game version can require a newer OS. WASAPI process capture remains Windows-only.

## Offline checks

From the repository root, run the static ABI check with Python 3. It compares
the library list, Java declarations, exported JNI names, CPU types, loader names,
dependencies, glibc symbol versions and Apple Silicon code hashes.

```sh
python3 -B tools/native/tests/verify_prebuilts.py
```

Use the target's `verifyDistribution` to compare the final archive with its
native inputs. On each host, test that same runtime JAR with the target JDK,
LWJGL core JAR and matching classifier JAR. For example, on Apple Silicon
with an ARM64 JDK and local LWJGL files:

```sh
python3 -B tools/native/tests/verify_runtime.py "$LUMENFX_JAR" \
    "$LWJGL_DIR/lwjgl-$LWJGL_VERSION.jar" \
    "$LWJGL_DIR/lwjgl-$LWJGL_VERSION-natives-macos-arm64.jar"
```

Set `--java` and `--javac` to the target JDK executables when needed. For a JRE-only
runner, provide `--probe-classes` with the two precompiled probes. To select a
temporary parent directory on an executable filesystem, use `--work`.
The test checks the candidate's native files, runs the production JNI loaders
in an isolated extraction directory, verifies rotations, SIMD arithmetic and PCM
rendering, and compares the extracted bytes with the candidate. It needs no game,
graphics context, audio device or network. An Intel JVM under Rosetta tests the
x64 libraries. Test the ARM64 JVM separately.

## Rebuilding

Normal builds use MSBuild for Windows and the checked-in Unix libraries. To
refresh the latter, run `buildNativeLinux` or `buildNativeMacOs` from **one**
target at a time. Each writes to the shared `common/native/prebuilt` tree.
The scripts read the Windows project source lists and use a JDK, PowerShell 7
and Zig. Gradle resolves `pwsh` and the build script resolves `zig` on PATH.
Set `LUMENFX_PWSH` or `LUMENFX_ZIG` to an absolute executable path for
portable installations. An explicit `-ZigPath` takes precedence over the
environment variable. To inspect both platforms in a separate directory, set
`$out` to an isolated absolute path and run this from the repository root.

```powershell
foreach ($platform in 'linux', 'macos') {
    pwsh -File tools/native/Build-NativeUnix.ps1 -Platform $platform `
        -JavaHome $env:JAVA_HOME -NativeRoot common/native `
        -OutputRoot "$out/prebuilt" -IntermediateDirectory "$out/obj/$platform"
    if ($LASTEXITCODE) { throw "Native build failed for $platform" }
}
python -B tools/native/tests/verify_prebuilts.py "$out/prebuilt"
```

Use `-ZigPath` to select a specific compiler. After refreshing the checked-in
files, repeat the static, archive and on-host checks.
