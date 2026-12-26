# One loopback backend. Optional team HTTPS access in a second terminal.
[CmdletBinding()]
param(
    [ValidateRange(1, 65535)][int]$Port = 8083,
    [switch]$ShareOnly,
    [string]$LanAddress,
    [ValidateRange(1, 65535)][int]$TeamPort = 8443,
    [switch]$BuildOnly,
    [switch]$Reuse,
    [switch]$Memory,
    [switch]$Offline,
    [string]$MavenPath,
    [string]$JdkHome
)
$ErrorActionPreference = 'Stop'
if ($BuildOnly -and $Reuse) { throw 'Choose BuildOnly or Reuse.' }
if ($ShareOnly -and ($BuildOnly -or $Reuse -or $Memory -or $Offline)) {
    throw 'ShareOnly connects to an existing unified server. Omit build and database options.'
}
if (-not $ShareOnly -and ($LanAddress -or $PSBoundParameters.ContainsKey('TeamPort'))) {
    throw 'Specify -ShareOnly to open team access.'
}
$root = $PSScriptRoot
$backend = Join-Path $root 'backend'
$jar = Join-Path $backend 'target/ride-combined-local.jar'
$keys = 'JAVA_HOME', 'Path', 'RIDE_ADMIN_PASSWORD', 'RIDE_ADMIN_USERNAME', 'DB_URL', 'SERVER_PORT', 'SERVER_ADDRESS', 'RH_REDIS_HOST', 'RH_REDIS_PORT', 'AMAP_WEB_KEY'
$original = @{}
foreach ($key in $keys) { $original[$key] = [Environment]::GetEnvironmentVariable($key, 'Process') }
Push-Location -LiteralPath $backend
try {
    if (-not $JdkHome) {
        $homes = @($env:JAVA_HOME, "$HOME\AppData\Local\Programs\IntelliJ IDEA 2025.2.2\jbr", "$env:ProgramFiles\Java\jdk-21")
        foreach ($candidate in $homes) {
            if ($candidate -and (Test-Path -LiteralPath "$candidate\release") -and
                (Select-String -LiteralPath "$candidate\release" -Pattern '^JAVA_VERSION="21[."]' -Quiet)) {
                $JdkHome = $candidate
                break
            }
        }
    }
    if ($JdkHome) {
        $env:JAVA_HOME = $JdkHome
        $env:Path = "$JdkHome\bin;$env:Path"
    }
    if ($ShareOnly) {
        $options = @('--port', "$TeamPort", '--backend-port', "$Port")
        if ($LanAddress) { $options += @('--host', $LanAddress) }
        & node.exe "$root/tools/team/share.mjs" @options
        if ($LASTEXITCODE) { throw 'Team access stopped. Check the message above.' }
        return
    }
    $java = (Get-Command java.exe -ErrorAction Stop).Source
    $env:RH_REDIS_HOST = '127.0.0.1'
    $env:RH_REDIS_PORT = '1'
    if (-not $Reuse) {
        if (-not $MavenPath) {
            $mvn = Get-Command mvn.cmd -ErrorAction SilentlyContinue
            if ($mvn) { $MavenPath = $mvn.Source }
            else { $MavenPath = Join-Path $root 'tmp/tools/apache-maven-3.9.9/bin/mvn.cmd' }
        }
        if (-not (Test-Path -LiteralPath $MavenPath)) { throw 'Install Maven or pass -MavenPath.' }
        foreach ($folder in 'frontend', 'frontend/d') {
            $project = Join-Path $root $folder
            if (-not (Test-Path -LiteralPath "$project/node_modules/vite/bin/vite.js")) {
                if ($Offline) { throw "Install dependencies in $folder first." }
                & npm.cmd ci --prefix $project
                if ($LASTEXITCODE) { throw "npm ci failed in $folder" }
            }
        }
        if (-not (Test-Path "$root/frontend/assistant/node_modules/three/package.json")) {
            if ($Offline) { throw 'Install dependencies in frontend/assistant first.' }
            & npm.cmd ci --prefix "$root/frontend/assistant" --ignore-scripts
            if ($LASTEXITCODE) { throw 'Cannot install assistant dependencies.' }
        }
        $env:DB_URL = 'jdbc:h2:mem:unified_tests;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1'
        $env:RIDE_ADMIN_USERNAME = 'admin'
        $env:RIDE_ADMIN_PASSWORD = [guid]::NewGuid().ToString('N')
        $env:AMAP_WEB_KEY = ''
        # A plain Maven package keeps deleted controllers and scripts in its output.
        # Clean only generated classes, leaving running jars and backend/data alone.
        $target = Join-Path $backend 'target'
        foreach ($folder in 'classes', 'test-classes') {
            $output = Join-Path $target $folder
            if (-not (Test-Path -LiteralPath $output)) { continue }
            foreach ($path in $backend, $target, $output) {
                $item = Get-Item -LiteralPath $path -Force
                if (-not $item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -or
                    (Resolve-Path -LiteralPath $path).Path -ne $path) {
                    throw "Unexpected build output path: $path"
                }
            }
            Remove-Item -LiteralPath $output -Recurse -Force
        }
        & node.exe "$root/frontend/build-unified.mjs"
        if ($LASTEXITCODE) { throw 'Web bundle failed.' }
        $repo = Join-Path $root 'tmp/m2'
        $options = @('-B', "-Dmaven.repo.local=$repo", '-Dride.artifactName=ride-combined-local')
        if ($Offline) { $options += '-o' }
        $agent = 'net/bytebuddy/byte-buddy-agent/1.14.19/byte-buddy-agent-1.14.19.jar'
        if (Test-Path -LiteralPath "$repo/$agent") {
            $options += "-DargLine=-javaagent:../tmp/m2/$agent"
        }
        & $MavenPath @options package
        if ($LASTEXITCODE) { throw 'Build or tests failed. Startup cancelled.' }
    }
    if (-not (Test-Path -LiteralPath $jar)) { throw 'Build once without -Reuse.' }
    if ($BuildOnly) { Write-Host "Ready: $jar"; return }
    $env:AMAP_WEB_KEY = $original.AMAP_WEB_KEY
    $env:RIDE_ADMIN_USERNAME = if ($original.RIDE_ADMIN_USERNAME) { $original.RIDE_ADMIN_USERNAME } else { 'admin' }
    $env:RIDE_ADMIN_PASSWORD = $original.RIDE_ADMIN_PASSWORD
    if (-not $env:RIDE_ADMIN_PASSWORD) {
        $secret = Read-Host 'Local admin initial password (12+ characters)' -AsSecureString
        $env:RIDE_ADMIN_PASSWORD = [System.Net.NetworkCredential]::new('', $secret).Password
    }
    if ($env:RIDE_ADMIN_PASSWORD.Length -lt 12) { throw 'Initial admin password must have at least 12 characters.' }
    $env:DB_URL = if ($Memory) { 'jdbc:h2:mem:unified;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1' }
    else { 'jdbc:h2:file:./data/unified;MODE=MySQL;DATABASE_TO_LOWER=TRUE;AUTO_SERVER=FALSE' }
    $env:SERVER_ADDRESS = '127.0.0.1'
    $env:SERVER_PORT = "$Port"
    Write-Host "Open http://127.0.0.1:$Port/ after startup. Press Ctrl+C to stop."
    & $java -jar $jar
    if ($LASTEXITCODE) { throw 'Local server exited with an error.' }
} finally {
    foreach ($key in $keys) { [Environment]::SetEnvironmentVariable($key, $original[$key], 'Process') }
    Pop-Location
}
