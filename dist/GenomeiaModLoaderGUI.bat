@echo off
setlocal
rem Genomeia Mod Loader GUI launcher (Windows) with auto-update.
rem Checks GitHub releases for the latest genomeia-modloader.jar and downloads it if newer than local.
set "DIR=%~dp0"
rem --- auto-update: download latest jar from GitHub releases ---
set "GITHUB_REPO= Genomeia/genomeia-modloader"
set "GITHUB_API=https://api.github.com/repos/%GITHUB_REPO%"
set "LATEST_JSON=%TEMP%\genomeia_latest.json"
curl -s -H "Accept: application/vnd.github+json" "%GITHUB_API/latest" -o "%LATEST_JSON%" 2>nul
for /f "tokens=3" %%A in (findstr /c/"name": "%LATEST_JSON%") do set "LATEST_NAME=%%A"
set "LATEST_JAR=%%~nxiLATEST_NAME"
rem strip quotes from LATEST_NAME if present
set "LATEST_NAME=%LATEST_NAME:\"=%"
set "LATEST_NAME=%LATEST_NAME:=\"%"
if exist "%LATEST_JSON%" del "%LATEST_JSON%"

rem compare versions: extract major.minor.patch from jar name (genomeia-modloader-vX.Y.Z.jar)
for /f "tokens=2 delims=v" %%V in ("%LATEST_NAME%") do set "LATEST_VER=%%V"
for /f "tokens=2 delims=." %%A in ("%LATEST_VER%") do set "L_M=%%A"
for /f "tokens=3 delims=." %%B in ("%LATEST_VER%") do set "L_m=%%B"
for /f "tokens=4 delims=." %%C in ("%LATEST_VER%") do set "L_p=%%C"
rem same for local jar
if exist "%DIR%dist\genomeia-modloader.jar" for /f "tokens=2 delims=v" %%V in ('dir /b "%DIR%dist\genomeia-modloader.jar"') do set "LOC_VER=%%V"
if defined LOC_VER for /f "tokens=2 delims=." %%A in ("%LOC_VER%") do set "locM=%%A"
if defined LOC_VER for /f "tokens=3 delims=." %%B in ("%LOC_VER%") do set "loc_m=%%B"
if defined LOC_VER for /f "tokens=4 delims=." %%C in ("%LOC_VER%") do set "loc_p=%%C"
rem build version strings for comparison: left-pad missing parts with 0
set "cmpL=%L_M%.%L_m%.%L_p%"
set "cmpL=%cmpL:.=0}"  rem placeholder - we'll do string compare
set "cmploc=%locM%.%loc_m%.%loc_p%"
rem simple version compare: if latest > local, download
rem Use PowerShell for reliable semver comparison
set "DOWNLOAD_URL="
if defined LOC_VER (
  powershell -NoProfile -Command "
$latest=%cmpL%
$local=%cmploc%
if (-not [version]::tryParse($latest)) { exit /b 1 }
if (-not [version]::tryParse($local)) { exit /b 1 }
if ([version]$latest -gt [version]$local) { 'download' } else { 'skip' }
" | set "DOWNLOAD_URL=download"
) else (
  set "DOWNLOAD_URL=download"
)
if defined DOWNLOAD_URL (
  set "DOWNLOAD_URL=https://github.com/%GITHUB_REPO%/releases/download/%LATEST_NAME%/genomeia-modloader.jar"
  echo Downloading latest genomeia-modloader.jar: %DOWNLOAD_URL%
  curl -f -L "%DOWNLOAD_URL%" -o "%DIR%dist\genomeia-modloader.jar.new"
  if exist "%DIR%dist\genomeia-modloader.jar.new" (
    move /y "%DIR%dist\genomeia-modloader.jar.new" "%DIR%dist\genomeia-modloader.jar" >nul
    echo Auto-update complete.
  ) else (
    echo Failed to download latest jar.
  )
) else (
  echo Using local genomeia-modloader.jar (no remote version available).
)
rem ---------------------------------------------------------
where javaw >nul 2>&1
if %errorlevel%==0 (
  start "" javaw -cp "%DIR%dist\genomeia-modloader.jar" genomeia.modloader.gui.ModLoaderGui %*
) else (
  java -cp "%DIR%dist\genomeia-modloader.jar" genomeia.modloader.gui.ModLoaderGui %*
)
endlocal
