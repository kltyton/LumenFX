param(
    [Parameter(Mandatory)][string]$JavaHome,
    [Parameter(Mandatory)][string]$NativeRoot,
    [Parameter(Mandatory)][string]$OutputRoot,
    [string]$IntermediateDirectory,
    [string]$ZigPath
)
$ErrorActionPreference = 'Stop'

if (-not $ZigPath) {
    $portableZig = 'H:/便携工具/开发工具/SDK/Zig/0.17.1/zig.exe'
    if (Test-Path -LiteralPath $portableZig) {
        $ZigPath = $portableZig
    } else {
        $cmd = Get-Command zig -ErrorAction SilentlyContinue
        if ($cmd) { $ZigPath = $cmd.Source }
    }
}
if (-not $ZigPath -or -not (Test-Path -LiteralPath $ZigPath)) {
    throw 'Zig compiler was not found (expected H:/便携工具/开发工具/SDK/Zig/0.17.1/zig.exe or zig on PATH)'
}

$javaInc = Join-Path (Resolve-Path -LiteralPath $JavaHome).Path 'include'
$nativeDir = (Resolve-Path -LiteralPath $NativeRoot).Path
$darwinInc = Join-Path $nativeDir 'jni_darwin'
$mathDir = Join-Path $nativeDir 'math'
$audioDir = Join-Path $nativeDir 'audio'
$outRoot = [IO.Path]::GetFullPath($OutputRoot)
$intRoot = if ($IntermediateDirectory) { [IO.Path]::GetFullPath($IntermediateDirectory) } else { Join-Path ([IO.Path]::GetTempPath()) 'lumenfx_macos_native' }
New-Item -ItemType Directory -Force -Path $intRoot | Out-Null

$env:ZIG_GLOBAL_CACHE_DIR = Join-Path $intRoot 'zig-global-cache'
$env:ZIG_LOCAL_CACHE_DIR = Join-Path $intRoot 'zig-local-cache'

$mathCommonSources = @(
    'vector_math.cpp',
    'curves/rich_curve.cpp',
    'vector_vm_sse2.cpp',
    'parameters/parameter_store.cpp',
    'stateless/noise_table.cpp',
    'stateless/physics.cpp',
    'stateless/attributes.cpp',
    'stateless/orientation.cpp',
    'stateless/orbit.cpp',
    'stateless/shape.cpp'
) | ForEach-Object { Join-Path $mathDir $_ }

$audioSources = @(
    'process_loopback.cpp',
    'cue/oscillator.cpp',
    'source/wave_playback.cpp'
) | ForEach-Object { Join-Path $audioDir $_ }

function Invoke-ZigCpp([string[]]$Arguments) {
    & $ZigPath c++ @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "zig c++ failed with exit code $LASTEXITCODE"
    }
}

$targets = @(
    @{ Arch = 'arm64'; Triple = 'aarch64-macos.11.0'; IsX64 = $false },
    @{ Arch = 'x64';   Triple = 'x86_64-macos.11.0';  IsX64 = $true  }
)

foreach ($t in $targets) {
    $arch = $t.Arch
    $triple = $t.Triple
    $archOut = Join-Path $outRoot "macos/$arch/lumenfx"
    $archObj = Join-Path $intRoot $arch
    New-Item -ItemType Directory -Force -Path $archOut, $archObj | Out-Null

    $commonFlags = @(
        '-target', $triple,
        '-std=c++20', '-O2', '-fPIC', '-fvisibility=hidden', '-fno-math-errno',
        '-I', $javaInc, '-I', $darwinInc
    )

    # 1. liblumenfx_math.dylib
    $mathObjs = @()
    $baseArchFlags = if ($t.IsX64) { @('-msse4.2') } else { @() }
    foreach ($src in $mathCommonSources) {
        $stem = [IO.Path]::GetFileNameWithoutExtension($src)
        $obj = Join-Path $archObj "math_$stem.o"
        Invoke-ZigCpp ($commonFlags + $baseArchFlags + @('-c', $src, '-o', $obj))
        $mathObjs += $obj
    }
    if ($t.IsX64) {
        $avxSrc = Join-Path $mathDir 'vector_vm_avx2.cpp'
        $avxObj = Join-Path $archObj 'math_vector_vm_avx2.o'
        Invoke-ZigCpp ($commonFlags + @('-mavx2', '-mfma', '-c', $avxSrc, '-o', $avxObj))
        $mathObjs += $avxObj
    }
    $mathOut = Join-Path $archOut 'liblumenfx_math.dylib'
    Invoke-ZigCpp (@('-target', $triple, '-shared', '-Wl,-install_name,@rpath/liblumenfx_math.dylib') + $mathObjs + @('-o', $mathOut))

    # 2. liblumenfx_audio.dylib
    $audioObjs = @()
    foreach ($src in $audioSources) {
        $stem = [IO.Path]::GetFileNameWithoutExtension($src)
        $obj = Join-Path $archObj "audio_$stem.o"
        Invoke-ZigCpp ($commonFlags + @('-c', $src, '-o', $obj))
        $audioObjs += $obj
    }
    $audioOut = Join-Path $archOut 'liblumenfx_audio.dylib'
    Invoke-ZigCpp (@('-target', $triple, '-shared', '-Wl,-install_name,@rpath/liblumenfx_audio.dylib') + $audioObjs + @('-o', $audioOut))

    Write-Host "Built macOS $arch dylibs: $mathOut, $audioOut"
}
