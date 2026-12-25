# Portable launcher: runs Genomeia through the mod loader using a system JDK/JRE (21+).
# Does NOT modify the game folder (except the game's own normal writes + mods/genomeia-modloader.log).
# Usage: .\Launch-Modded.ps1 [-GameDir <path>] [-ModsDir <path>] [-DryRun] [game args...]
param(
    [string]$GameDir = "C:\Users\abdul\Downloads\genomeia-windows",
    [string]$ModsDir = "",
    [switch]$DryRun
)

$ErrorActionPreference = "Stop"
$Root = $PSScriptRoot
$LoaderJar = $null
foreach ($candidate in @((Join-Path $Root "dist\genomeia-modloader.jar"), (Join-Path $Root "genomeia-modloader.jar"))) {
    if (Test-Path $candidate) { $LoaderJar = $candidate; break }
}
if (-not $LoaderJar) { throw "genomeia-modloader.jar not found - run .\build.ps1 first." }
if (-not (Test-Path $GameDir)) { throw "GameDir not found: $GameDir (pass -GameDir)." }
if (-not $ModsDir) {
    $ModsDir = Join-Path $Root "mods"
    if (-not (Test-Path $ModsDir)) { $ModsDir = Join-Path $GameDir "mods" }
}
$gameJar = Get-ChildItem $GameDir -Filter "Genomeia*.jar" | Sort-Object Name | Select-Object -First 1
if (-not $gameJar) { throw "No Genomeia*.jar in $GameDir" }
$java = Get-Command java -ErrorAction SilentlyContinue
if (-not $java) { throw "java not found on PATH. For the portable launcher install a JDK/JRE 21+, or use Install-ModLoader.ps1 (uses the game's own exe/runtime)." }

$forward = @()
if ($DryRun) { $forward += "--genomeia-dry-run" }
if ($args) { $forward += $args }

Write-Host "GameDir : $GameDir"
Write-Host "GameJar : $($gameJar.Name)"
Write-Host "ModsDir : $ModsDir"
Write-Host "Loader  : $LoaderJar"
Push-Location $GameDir
try {
    & $java.Source "-Dgenomeia.gameDir=$GameDir" "-Dgenomeia.modsDir=$ModsDir" `
        -cp "$LoaderJar;$($gameJar.FullName)" genomeia.modloader.BootstrapMain @forward
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
} finally {
    Pop-Location
}
