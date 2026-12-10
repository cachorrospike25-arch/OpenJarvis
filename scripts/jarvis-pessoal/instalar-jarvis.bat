@echo off
rem Instalador do Jarvis Pessoal para Windows: de dois cliques neste arquivo.
rem Funciona sozinho: se o instalar-jarvis.ps1 nao estiver ao lado, ele baixa.
chcp 65001 >nul
setlocal
set "PS1=%~dp0instalar-jarvis.ps1"
if not exist "%PS1%" (
  echo Baixando o instalador do Jarvis...
  set "PS1=%TEMP%\instalar-jarvis.ps1"
  powershell -NoProfile -ExecutionPolicy Bypass -Command "Invoke-WebRequest -UseBasicParsing 'https://raw.githubusercontent.com/cachorrospike25-arch/OpenJarvis/ccr-7b4c78af-qlmd3a/scripts/jarvis-pessoal/instalar-jarvis.ps1' -OutFile (Join-Path $env:TEMP 'instalar-jarvis.ps1')"
  if errorlevel 1 (
    echo Nao consegui baixar o instalador. Confira a internet e tente de novo.
    pause
    exit /b 1
  )
)
powershell -NoProfile -ExecutionPolicy Bypass -File "%PS1%" %*
echo.
pause
