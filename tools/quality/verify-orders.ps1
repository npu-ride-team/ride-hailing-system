# Build and test against temporary databases. AMap is opt-in and uses public landmarks.
[CmdletBinding()]
param(
    [switch]$Amap,
    [switch]$Offline,
    [string]$JdkHome = $env:JAVA_HOME
)
$ErrorActionPreference = 'Stop'
if ($Offline -and $Amap) { throw 'Choose -Offline or -Amap.' }
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$out = Join-Path $root ('tmp/order-check/' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
$null = New-Item -ItemType Directory -Path $out
$before = @{}
foreach ($key in 'JAVA_HOME', 'Path', 'TEMP', 'TMP') {
    $before[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
}
Push-Location -LiteralPath $root
try {
    # The Windows Oracle java launcher can leave a child server alive after the browser test exits.
    if (!$JdkHome) {
        $settings = & java.exe -XshowSettings:properties -version 2>&1
        $homeLine = $settings | Where-Object { "$_" -match '^\s*java\.home\s*=' } | Select-Object -First 1
        $JdkHome = ("$homeLine" -split '=', 2)[1].Trim()
    }
    if (!(Test-Path -LiteralPath "$JdkHome/bin/javac.exe") -or
        !(Select-String -LiteralPath "$JdkHome/release" -Pattern '^JAVA_VERSION="21[."]' -Quiet)) {
        throw 'Pass -JdkHome with the root directory of JDK 21.'
    }
    $env:JAVA_HOME = $JdkHome
    $env:Path = "$JdkHome\bin;$env:Path"
    $env:TEMP = $env:TMP = $out
    & ./start-unified.ps1 -BuildOnly -JdkHome $JdkHome -Offline:$Offline
    & node.exe --test frontend/passenger/tests/booking.test.mjs tools/team/share.test.mjs
    if ($LASTEXITCODE) { throw 'Passenger or sharing tests failed.' }
    & npm.cmd --prefix frontend/d test
    if ($LASTEXITCODE) { throw 'Vitest failed.' }
    foreach ($app in 'passenger', 'driver', 'admin') {
        & node.exe frontend/node_modules/typescript/bin/tsc --noEmit -p "frontend/$app/tsconfig.json"
        if ($LASTEXITCODE) { throw "TypeScript check failed for $app." }
    }
    $jar = 'backend/target/ride-combined-local.jar'
    $mode = if ($Amap) { '--amap' } else { '--map-contract' }
    & node.exe frontend/d/tests/browser-accounts.mjs $jar "$out/ride" --require-unified $mode
    if ($LASTEXITCODE) { throw 'Three-role ride test failed.' }
    & node.exe frontend/d/tests/quality-mobile.mjs $jar "$out/mobile" --map-contract
    if ($LASTEXITCODE) { throw 'Mobile recovery test failed.' }
    Write-Host "PASS order verification ($mode). Screenshots: $out"
} finally {
    foreach ($key in $before.Keys) {
        [Environment]::SetEnvironmentVariable($key, $before[$key], 'Process')
    }
    Pop-Location
}
