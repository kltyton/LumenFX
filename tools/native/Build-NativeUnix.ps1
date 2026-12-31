param(
    [Parameter(Mandatory)][ValidateSet('linux','macos')][string]$Platform,
    [Parameter(Mandatory)][string]$JavaHome,
    [Parameter(Mandatory)][string]$NativeRoot,
    [Parameter(Mandatory)][string]$OutputRoot,
    [string]$IntermediateDirectory,
    [string]$ZigPath = $env:LUMENFX_ZIG
)
$ErrorActionPreference = 'Stop'

if (-not $ZigPath) {
    $cmd = Get-Command zig -CommandType Application -ErrorAction SilentlyContinue
    if ($cmd) { $ZigPath = $cmd.Source }
}
if (-not $ZigPath -or -not (Test-Path -LiteralPath $ZigPath -PathType Leaf)) {
    throw 'Zig compiler was not found. Specify -ZigPath, set LUMENFX_ZIG or add zig to PATH.'
}

$Platform = $Platform.ToLowerInvariant()
$javaInc = Join-Path (Resolve-Path -LiteralPath $JavaHome).Path 'include'
$nativeDir = (Resolve-Path -LiteralPath $NativeRoot).Path
# The bundled JNI ABI header uses LP64 (32-bit jint, 64-bit long/jlong) and
# default visibility, shared by both 64-bit Unix targets even on a Windows host.
$jniInc = Join-Path $nativeDir 'jni_darwin'
$outRoot = [IO.Path]::GetFullPath($OutputRoot)
$intRoot = if ($IntermediateDirectory) { [IO.Path]::GetFullPath($IntermediateDirectory) } else {
    Join-Path ([IO.Path]::GetTempPath()) "lumenfx_$($Platform)_native"
}
New-Item -ItemType Directory -Force -Path $intRoot | Out-Null
$env:ZIG_GLOBAL_CACHE_DIR = Join-Path $intRoot 'zig-global-cache'
$env:ZIG_LOCAL_CACHE_DIR = Join-Path $intRoot 'zig-local-cache'

function Invoke-ZigCpp([string[]]$Arguments) {
    & $ZigPath c++ @Arguments
    if ($LASTEXITCODE -ne 0) { throw "zig c++ failed with exit code $LASTEXITCODE" }
}

foreach ($arch in @('x64','arm64')) {
    $cpu = if ($arch -eq 'x64') { 'x86_64' } else { 'aarch64' }
    $triple = if ($Platform -eq 'linux') { "$cpu-linux-gnu.2.17" } else { "$cpu-macos.11.0" }
    $archOut = Join-Path $outRoot "$Platform/$arch/lumenfx"
    $archObj = Join-Path $intRoot $arch
    New-Item -ItemType Directory -Force -Path $archOut, $archObj | Out-Null
    $compileFlags = @('-target', $triple, '-std=c++20', '-O2', '-fPIC', '-fvisibility=hidden',
                      '-fno-math-errno', '-I', $javaInc, '-I', $jniInc)
    foreach ($library in @('math','audio')) {
        # Keep the set of JNI translation units identical to the Windows build.
        $dir = Join-Path $nativeDir $library
        [xml]$project = Get-Content -LiteralPath (Join-Path $dir "lumenfx_$library.vcxproj") -Raw
        $sources = $project.SelectNodes('//*[local-name()="ClCompile"][@Include]')
        if ($sources.Count -eq 0) { throw "No sources in lumenfx_$library.vcxproj" }
        $objects = @()
        foreach ($source in $sources) {
            $relative = $source.Include.Replace('\','/')
            $flags = @()
            if ($relative -eq 'vector_vm_avx2.cpp') {
                if ($arch -ne 'x64') { continue }
                # Dispatch is gated on AVX2, not on FMA, in vector_vm_sse2.cpp.
                $flags = @('-mavx2')
                if ($Platform -eq 'macos') { $flags += '-mfma' }
            } elseif ($library -eq 'math' -and $arch -eq 'x64' -and $Platform -eq 'macos') {
                $flags = @('-msse4.2')
            }
            $src = Join-Path $dir $relative
            $obj = Join-Path $archObj ($library + '_' + $relative.Replace('/','_') + '.o')
            Invoke-ZigCpp ($compileFlags + $flags + @('-c', $src, '-o', $obj))
            $objects += $obj
        }
        if ($Platform -eq 'linux') {
            $name = "liblumenfx_$library.so"
            $exports = Join-Path $nativeDir 'linux.map'
            $linkFlags = @("-Wl,-soname,$name", '-Wl,-z,defs', "-Wl,--version-script=$exports", '-s')
        } else {
            $name = "liblumenfx_$library.dylib"
            $linkFlags = @('-Wl,-S', "-Wl,-install_name,@rpath/$name")
        }
        $dest = Join-Path $archOut $name
        Invoke-ZigCpp (@('-target', $triple, '-shared') + $linkFlags + $objects + @('-o', $dest))
        Write-Host "Built $triple $dest"
    }
}
