@echo off
setlocal
rem Genomeia Mod Loader GUI launcher (Windows). Picks the newest built loader jar it can find.
set "DIR=%~dp0"
set "JAR="
if exist "%DIR%dist\genomeia-modloader.jar" set "JAR=%DIR%dist\genomeia-modloader.jar"
if not defined JAR if exist "%DIR%genomeia-modloader.jar" set "JAR=%DIR%genomeia-modloader.jar"
if not defined JAR if exist "%DIR%..\genomeia-modloader\dist\genomeia-modloader.jar" set "JAR=%DIR%..\genomeia-modloader\dist\genomeia-modloader.jar"
if not defined JAR if exist "C:\Users\abdul\Downloads\genomeia-windows\genomeia-modloader.jar" set "JAR=C:\Users\abdul\Downloads\genomeia-windows\genomeia-modloader.jar"
if not defined JAR (
  echo genomeia-modloader.jar not found. Run build.ps1 first, or copy this .bat next to the jar.
  pause
  exit /b 1
)
where javaw >nul 2>&1
if %errorlevel%==0 (
  start "" javaw -cp "%JAR%" genomeia.modloader.gui.ModLoaderGui %*
) else (
  java -cp "%JAR%" genomeia.modloader.gui.ModLoaderGui %*
)
endlocal
