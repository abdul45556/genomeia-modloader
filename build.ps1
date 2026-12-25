# Build Genomeia Mod Loader + example mods. Requires a JDK (javac) on PATH; output is --release 21
# so the jars also run on the game's bundled Java 21 runtime.
param([string]$GameJar = "")
$ErrorActionPreference = "Stop"
$Root = $PSScriptRoot
$Dist = Join-Path $Root "dist"
$Build = Join-Path $Root "build"
$Lib = Join-Path $Root "lib"
$AsmJar = Join-Path $Lib "asm-9.7.1.jar"

if (-not (Test-Path $AsmJar)) {
    New-Item -ItemType Directory -Force -Path $Lib | Out-Null
    Write-Host "Downloading ASM 9.7.1 ..."
    Invoke-WebRequest -Uri "https://repo1.maven.org/maven2/org/ow2/asm/asm/9.7.1/asm-9.7.1.jar" -OutFile $AsmJar -UseBasicParsing
}
if (-not (Get-Command javac -ErrorAction SilentlyContinue)) { throw "javac not found on PATH - install a JDK 21+." }

if (Test-Path $Build) { Remove-Item $Build -Recurse -Force }
New-Item -ItemType Directory -Force -Path $Dist, $Build | Out-Null

function Compile-Java([string[]]$Sources, [string]$OutDir, [string]$Classpath) {
    New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
    $args = @("--release", "21", "-d", $OutDir)
    if ($Classpath) { $args += @("-cp", $Classpath) }
    $args += $Sources
    & javac @args
    if ($LASTEXITCODE -ne 0) { throw "javac failed" }
}

# --- Loader jar (ASM merged in, so it is a single file) ---
# The in-game GUI overlay compiles against libGDX classes from the game jar.
if (-not $GameJar) { $GameJar = $env:GENOMEIA_JAR }
if (-not $GameJar) {
    foreach ($candidate in @("C:\Users\abdul\Downloads\genomeia-windows\Genomeia-0.2.4.jar")) {
        if (Test-Path $candidate) { $GameJar = $candidate; break }
    }
}
if (-not $GameJar -or -not (Test-Path $GameJar)) {
    throw "Genomeia-*.jar not found (needed to compile the in-game GUI). Pass -GameJar <path> or set GENOMEIA_JAR."
}
$loaderClasses = Join-Path $Build "loader-classes"
$loaderSources = Get-ChildItem (Join-Path $Root "src\loader") -Recurse -Filter *.java | ForEach-Object { $_.FullName }
Compile-Java $loaderSources $loaderClasses "$AsmJar;$GameJar"
$loaderJar = Join-Path $Dist "genomeia-modloader.jar"
if (Test-Path $loaderJar) { Remove-Item $loaderJar }
& jar --create --file $loaderJar --main-class genomeia.modloader.BootstrapMain -C $loaderClasses .
$asmUnpacked = Join-Path $Build "asm-unpacked"
New-Item -ItemType Directory -Force -Path $asmUnpacked | Out-Null
Push-Location $asmUnpacked; & jar xf $AsmJar; Pop-Location
& jar --update --file $loaderJar -C $asmUnpacked .
Write-Host "Built $loaderJar"

# --- Example mods ---
$modsDist = Join-Path $Dist "mods"
New-Item -ItemType Directory -Force -Path $modsDist | Out-Null
foreach ($modName in @("hello-mod", "mutation-logger", "random-mutation")) {
    $modSrc = Join-Path $Root "src\example-mods\$modName"
    $modClasses = Join-Path $Build "$modName-classes"
    $sources = Get-ChildItem $modSrc -Recurse -Filter *.java | ForEach-Object { $_.FullName }
    Compile-Java $sources $modClasses "$loaderJar;$GameJar"
    Copy-Item (Join-Path $modSrc "genomeia.mod.json") (Join-Path $modClasses "genomeia.mod.json") -Force
    $modJar = Join-Path $modsDist "$modName.jar"
    if (Test-Path $modJar) { Remove-Item $modJar }
    & jar --create --file $modJar -C $modClasses .
    Write-Host "Built $modJar"
}

# --- Launcher + installer copied next to the jars ---
Copy-Item (Join-Path $Root "Launch-Modded.ps1") (Join-Path $Dist "Launch-Modded.ps1") -Force
Copy-Item (Join-Path $Root "GenomeiaModLoaderGUI.bat") (Join-Path $Dist "GenomeiaModLoaderGUI.bat") -Force
Copy-Item (Join-Path $Root "tools\Install-ModLoader.ps1") (Join-Path $Dist "Install-ModLoader.ps1") -Force

# --- Ready-to-run portable mods folder (project root) ---
$portableMods = Join-Path $Root "mods"
New-Item -ItemType Directory -Force -Path $portableMods | Out-Null
Copy-Item (Join-Path $modsDist "*.jar") $portableMods -Force

Write-Host ""
Write-Host "Done. Outputs in $Dist"
Write-Host "Portable test:  .\Launch-Modded.ps1 -DryRun"
Write-Host "Install to game (asks first, backs up Genomeia.json):  .\dist\Install-ModLoader.ps1"
