# Run a local-only, opt-in concurrency check in a separate Maven project.
[CmdletBinding()]
param(
    [ValidateRange(2, 12)][int]$Workers = 8,
    [ValidateRange(1, 20)][int]$Rounds = 5,
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$MavenPath,
    [string]$MavenRepository
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
if (!$MavenPath) {
    $MavenPath = Join-Path $root 'tmp/tools/apache-maven-3.9.9/bin/mvn.cmd'
    if (!(Test-Path -LiteralPath $MavenPath)) { $MavenPath = (Get-Command mvn.cmd -ErrorAction Stop).Source }
}
if (!$MavenRepository) {
    $MavenRepository = Join-Path $root 'tmp/m2'
    if (!(Test-Path -LiteralPath $MavenRepository)) { $MavenRepository = Join-Path $HOME '.m2/repository' }
}
$MavenPath = (Resolve-Path -LiteralPath $MavenPath).Path
$MavenRepository = (Resolve-Path -LiteralPath $MavenRepository).Path
if (!$JavaHome -or !(Test-Path -LiteralPath (Join-Path $JavaHome 'bin/javac.exe'))) { throw 'Set JAVA_HOME or pass -JavaHome for JDK 21.' }

$run = Join-Path $root ('tmp/quality-load/' + [guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $run
Copy-Item -LiteralPath (Join-Path $root 'backend/pom.xml') -Destination $run
Copy-Item -LiteralPath (Join-Path $root 'backend/src') -Destination $run -Recurse
$log = Join-Path $run 'maven.log'
$report = Join-Path $run 'target/load-report.json'
Write-Output "Isolated test directory: $run"

$variables = 'JAVA_HOME', 'Path', 'JAVA_TOOL_OPTIONS', 'DB_URL', 'DB_USER', 'DB_PASSWORD', 'RIDE_ADMIN_USERNAME', 'RIDE_ADMIN_PASSWORD', 'RIDE_DOCUMENT_KEY', 'RIDE_SMS_URL', 'RIDE_SMS_TOKEN', 'RIDE_SMS_CONSOLE', 'AMAP_WEB_KEY', 'AMAP_SIGN_PRIVATE_KEY', 'RH_REDIS_HOST', 'RH_REDIS_PORT', 'RH_REDIS_PASSWORD', 'SPRING_APPLICATION_JSON', 'SPRING_CONFIG_LOCATION', 'SPRING_CONFIG_ADDITIONAL_LOCATION', 'SPRING_PROFILES_ACTIVE'
$before = @{}
Push-Location -LiteralPath $run
try {
    foreach ($name in $variables) {
        $before[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
        if ($name -ne 'Path') { Set-Item -LiteralPath ("Env:" + $name) -Value $null }
    }
    $env:JAVA_HOME = $JavaHome
    $env:Path = "$JavaHome\bin;$env:Path"
    $env:JAVA_TOOL_OPTIONS = '-XX:TieredStopAtLevel=1 -XX:ActiveProcessorCount=4 -Xmx512m'
    $env:RH_REDIS_HOST = '127.0.0.1'
    $env:RH_REDIS_PORT = '1'
    $env:DB_URL = 'jdbc:h2:mem:load_default;MODE=MySQL;DATABASE_TO_LOWER=TRUE'
    # Windows PowerShell 5.1 treats native stderr (including JVM options) as an error record.
    try {
        $ErrorActionPreference = 'Continue'
        & $MavenPath -B -o "-Dmaven.repo.local=$MavenRepository" '-Dtest=LoadConsistencyIT' '-Dride.load=true' "-Dride.load.workers=$Workers" "-Dride.load.rounds=$Rounds" test *> $log
        $result = $LASTEXITCODE
    } finally { $ErrorActionPreference = 'Stop' }
    $data = $null
    if (Test-Path -LiteralPath $report) {
        $data = Get-Content -LiteralPath $report -Raw -Encoding UTF8 | ConvertFrom-Json
        $data.summary | Format-Table scenario, concurrency, requests, expectedRejections, errors, p50Micros, p95Micros, errorPercent
        Write-Output "Measured wall time $($data.measuredWallMillis) ms. Report: $report"
    }
    if ($result -ne 0 -or !$data.verified) { throw "Load check failed. Inspect $log" }
} finally {
    foreach ($name in $before.Keys) { Set-Item -LiteralPath ("Env:" + $name) -Value $before[$name] }
    Pop-Location
}
