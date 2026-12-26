@echo off
setlocal
pushd "%~dp0" || exit /b 1
node.exe frontend\driver\preview-trip.mjs
if errorlevel 1 (
  pause
  popd
  exit /b 1
)
popd
