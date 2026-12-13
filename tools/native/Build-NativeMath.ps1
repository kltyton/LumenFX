param(
    [Parameter(Mandatory)][string]$JavaHome,
    [Parameter(Mandatory)][string]$ProjectFile,
    [string]$OutputDirectory,
    [string]$IntermediateDirectory
)
$ErrorActionPreference = 'Stop'
$OutputEncoding = [Console]::InputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$locator = Join-Path ${env:ProgramFiles(x86)} 'Microsoft Visual Studio/Installer/vswhere.exe'
if (-not (Test-Path -LiteralPath $locator)) { throw 'Visual Studio installation locator is required' }
$msbuild = @(& $locator -latest -products '*' -requires Microsoft.Component.MSBuild -find 'MSBuild/Current/Bin/MSBuild.exe')
if ($LASTEXITCODE -ne 0 -or -not $msbuild) { throw 'MSBuild installation was not found' }
$project = (Resolve-Path -LiteralPath $ProjectFile).Path
$java = (Resolve-Path -LiteralPath $JavaHome).Path
$properties = @('/p:Configuration=Release', '/p:Platform=x64', "/p:LumenFxJavaHome=$java")
if ($OutputDirectory) {
    $properties += "/p:OutDir=$([IO.Path]::GetFullPath($OutputDirectory))/"
}
if ($IntermediateDirectory) {
    $properties += "/p:IntDir=$([IO.Path]::GetFullPath($IntermediateDirectory))/"
}
& $msbuild[0] $project '/nologo' '/m:1' @properties
exit $LASTEXITCODE
