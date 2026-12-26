@echo off
setlocal
pushd "%~dp0" || exit /b 1
set "JBR=%LOCALAPPDATA%\Programs\IntelliJ IDEA 2025.2.2\jbr"
if exist "%JBR%\bin\java.exe" set "PATH=%JBR%\bin;%PATH%"
if exist "%ProgramFiles%\Java\jdk-21\bin\java.exe" set "PATH=%ProgramFiles%\Java\jdk-21\bin;%PATH%"
set "JAR=backend\target\ride-dispatch-demo.jar"
if not exist "%JAR%" set "JAR=backend\target\ride-combined-local.jar"
if not exist "%JAR%" (
  echo Build the local app with .\start-unified.ps1 -BuildOnly first.
  goto failed
)
set "JAVA_TOOL_OPTIONS=-XX:TieredStopAtLevel=1 -XX:ActiveProcessorCount=4"
set "OUT=tmp\ride-demo-%RANDOM%-%RANDOM%"
echo Starting an isolated ride in Edge. Test GPS and simulated payment only.
node.exe frontend/d/tests/browser-accounts.mjs "%JAR%" "%OUT%" --map-contract --ride-demo --show
if errorlevel 1 goto failed
start "" "%OUT%\index.html"
popd
exit /b 0
:failed
echo Ride demo did not finish. Check the message above.
pause
popd
exit /b 1
