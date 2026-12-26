param([Parameter(Mandatory = $true)][string]$Artifact)
$ErrorActionPreference = 'Stop'
$repo = Split-Path $PSScriptRoot
if ($Artifact -notmatch '^ride-[a-zA-Z0-9_-]+$') { throw 'Invalid artifact name' }
$jar = Join-Path $repo "backend/target/$Artifact.jar"
$classes = Join-Path $repo "backend/target/test-classes/cn/npu/ride"
if (!(Test-Path -LiteralPath $jar)) { throw 'Build the unified JAR first' }
if (Get-NetTCPConnection -State Listen -LocalPort 8085 -ErrorAction SilentlyContinue) { throw '8085 already in use' }
$dir = New-Item -ItemType Directory -Path (Join-Path $repo ('tmp/lab-' + [guid]::NewGuid().ToString('N')))
$target = New-Item -ItemType Directory -Path (Join-Path $dir.FullName 'classes/cn/npu/ride')
foreach ($name in @('DemoLab.class', 'IdentityFixture.class')) {
    Copy-Item -LiteralPath (Join-Path $classes $name) -Destination $target.FullName
}
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' }else { (Get-Command java.exe).Source }
$env:SERVER_PORT = '8085'
$env:SERVER_ADDRESS = '127.0.0.1'
$env:DB_URL = 'jdbc:h2:mem:ride_lab;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1'
$env:RIDE_ADMIN_USERNAME = 'labadmin'
$env:RIDE_ADMIN_PASSWORD = [guid]::NewGuid().ToString('N')
$env:RH_REDIS_PORT = '1'
$env:RH_REDIS_HOST = '127.0.0.1'
foreach ($name in @('AMAP_WEB_KEY', 'AMAP_JS_KEY', 'RIDE_SMTP_PASSWORD', 'GLM_API_KEY', 'RIDE_SMTP_HOST', 'RIDE_SMTP_USER', 'ZHIPU_API_KEY')) { [Environment]::SetEnvironmentVariable($name, $null, 'Process') }
$argsList = @('-XX:TieredStopAtLevel=1', '-Xmx384m', '-Dloader.path=classes', '-cp', ('"' + $jar + '"'), 'org.springframework.boot.loader.launch.PropertiesLauncher', '--ride.demo.lab=true', '--spring.datasource.url=jdbc:h2:mem:ride_lab;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1', '--server.address=127.0.0.1', '--server.port=8085')
$process = Start-Process -FilePath $java -ArgumentList $argsList -WorkingDirectory $dir.FullName -WindowStyle Hidden -RedirectStandardOutput (Join-Path $dir.FullName 'demo.log') -RedirectStandardError (Join-Path $dir.FullName 'error.log') -PassThru
"Demo PID $($process.Id) in $($dir.FullName)"
for ($i = 0; $i -lt 40; $i++) {
    Start-Sleep -Seconds 1
    if ($process.HasExited) { throw 'Demo stopped' }
    try {
        $response = Invoke-WebRequest -Uri http://127.0.0.1:8085/api/health -UseBasicParsing -TimeoutSec 2
        if ($response.StatusCode -eq 200) { 'Demo ready'; return }
    } catch {}
}
throw 'Demo startup timeout'
