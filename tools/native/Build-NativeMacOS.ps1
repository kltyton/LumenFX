param(
    [Parameter(Mandatory)][string]$JavaHome,
    [Parameter(Mandatory)][string]$NativeRoot,
    [Parameter(Mandatory)][string]$OutputRoot,
    [string]$IntermediateDirectory,
    [string]$ZigPath
)
$ErrorActionPreference = 'Stop'
& (Join-Path $PSScriptRoot 'Build-NativeUnix.ps1') -Platform macos @PSBoundParameters
