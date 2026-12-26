@echo off
setlocal
pushd "%~dp0" || exit /b 1
powershell.exe -NoProfile -File "%~dp0frontend\assistant\configure.ps1"
popd
pause
