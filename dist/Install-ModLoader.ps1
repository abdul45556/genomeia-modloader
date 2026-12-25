# Installs the Genomeia Mod Loader into a game folder by pointing app\Genomeia.json at the loader.
# - Backs up the original Genomeia.json next to it as Genomeia.json.genomeia-modloader.bak (once).
# - Copies genomeia-modloader.jar into the game root and example mods into mods\ (existing mods kept).
# - -Uninstall restores the backup and removes the loader jar (mods\ is left alone).
# The game exe (JNI launcher) reads Genomeia.json classPath/mainClass, so after install
# launching Genomeia.exe normally runs the game through the mod loader on its bundled Java 21.
param(
    [string]$GameDir = "C:\Users\abdul\Downloads\genomeia-windows",
    [switch]$Uninstall,
    [switch]$Force
)

$ErrorActionPreference = "Stop"
$ScriptDir = $PSScriptRoot
$Dist = $null
foreach ($candidate in @((Join-Path $ScriptDir "..\dist"), $ScriptDir, (Join-Path $ScriptDir "..\dist\mods"))) {
    if (Test-Path (Join-Path $candidate "genomeia-modloader.jar")) { $Dist = (Resolve-Path $candidate).Path; break }
}
if (-not $Dist) {
    foreach ($candidate in @((Join-Path $ScriptDir "..\dist\mods"), (Join-Path $ScriptDir "mods"))) {
        if (Test-Path (Join-Path $candidate "genomeia-modloader.jar") -PathType Leaf) { $Dist = $candidate; break }
    }
}

$jsonPath = Join-Path $GameDir "app\Genomeia.json"
$backupPath = Join-Path $GameDir "app\Genomeia.json.genomeia-modloader.bak"
$loaderInGame = Join-Path $GameDir "genomeia-modloader.jar"
$originalMainClass = "io.github.some_example_name.lwjgl3.Lwjgl3Launcher"
$loaderMainClass = "genomeia.modloader.BootstrapMain"

if (-not (Test-Path $jsonPath)) { throw "Not a Genomeia install (missing $jsonPath): $GameDir" }

if ($Uninstall) {
    if (Test-Path $backupPath) {
        Copy-Item $backupPath $jsonPath -Force
        Write-Host "Restored Genomeia.json from backup."
    } else {
        $json = Get-Content $jsonPath -Raw | ConvertFrom-Json
        $json.classPath = @($json.classPath | Where-Object { $_ -ne "genomeia-modloader.jar" })
        $json.mainClass = $originalMainClass
        # Write WITHOUT a BOM: the game launcher's JSON parser rejects EF BB BF (PowerShell 5.1 Set-Content -Encoding UTF8 adds one).
        [System.IO.File]::WriteAllText($jsonPath, ($json | ConvertTo-Json -Compress), (New-Object System.Text.UTF8Encoding($false)))
        Write-Host "Removed loader from Genomeia.json (no backup found)."
    }
    if (Test-Path $loaderInGame) { Remove-Item $loaderInGame -Force; Write-Host "Removed $loaderInGame" }
    Write-Host "Uninstalled. Your mods\ folder was left untouched."
    return
}

if (-not $Dist) {
    $found = Get-ChildItem (Join-Path $ScriptDir "..") -Recurse -Filter "genomeia-modloader.jar" -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $found) { throw "genomeia-modloader.jar not found - run build.ps1 first." }
    $Dist = $found.Directory.FullName
}
Write-Host "Loader jar : $(Join-Path $Dist 'genomeia-modloader.jar')"
Write-Host "GameDir    : $GameDir"

if (-not (Test-Path $backupPath)) {
    Copy-Item $jsonPath $backupPath
    Write-Host "Backup: $backupPath"
}

Copy-Item (Join-Path $Dist "genomeia-modloader.jar") $loaderInGame -Force
$guiBat = Join-Path $Dist "GenomeiaModLoaderGUI.bat"
if (Test-Path $guiBat) { Copy-Item $guiBat (Join-Path $GameDir "GenomeiaModLoaderGUI.bat") -Force; Write-Host "GUI launcher copied: GenomeiaModLoaderGUI.bat (in game folder)" }
$modsDir = Join-Path $GameDir "mods"
New-Item -ItemType Directory -Force -Path $modsDir | Out-Null
$exampleMods = Join-Path $Dist "mods"
if (Test-Path $exampleMods) {
    Get-ChildItem (Join-Path $exampleMods "*.jar") | ForEach-Object {
        $target = Join-Path $modsDir $_.Name
        if ((-not (Test-Path $target)) -or $Force) { Copy-Item $_.FullName $target -Force; Write-Host "Mod installed: $($_.Name)" }
        else { Write-Host "Mod kept (already exists): $($_.Name)" }
    }
}

$json = Get-Content $jsonPath -Raw | ConvertFrom-Json
$classPath = @($json.classPath | Where-Object { $_ -ne "genomeia-modloader.jar" })
$json.classPath = @("genomeia-modloader.jar") + $classPath
$json.mainClass = $loaderMainClass
if ($null -eq $json.vmArgs) { $json.vmArgs = @() }
# Write WITHOUT a BOM: the game launcher's JSON parser rejects EF BB BF (PowerShell 5.1 Set-Content -Encoding UTF8 adds one).
[System.IO.File]::WriteAllText($jsonPath, ($json | ConvertTo-Json -Compress -Depth 5), (New-Object System.Text.UTF8Encoding($false)))

Write-Host ""
Write-Host "Installed. Launch Genomeia.exe normally - mods in $modsDir load automatically."
Write-Host "Log: $modsDir\genomeia-modloader.log"
Write-Host "Uninstall: .\Install-ModLoader.ps1 -Uninstall"
