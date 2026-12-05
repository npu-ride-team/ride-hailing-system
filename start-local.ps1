param([int]$Port = 8080, [switch]$Lan, [switch]$Build, [string]$MavenPath)
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath (Join-Path $PSScriptRoot 'backend')
if (-not (Get-Command java -ErrorAction SilentlyContinue)) { throw '请安装 JDK 21 并配置 PATH' }
if ($Build -or -not (Test-Path 'target/ride-backend-0.1.0.jar')) {
    if (-not $MavenPath) {
        $taskMavenCommand = Get-Command mvn -ErrorAction SilentlyContinue
        if ($taskMavenCommand) { $MavenPath = $taskMavenCommand.Source }
        else { $MavenPath = Join-Path $PSScriptRoot 'tmp/tools/apache-maven-3.9.9/bin/mvn.cmd' }
    }
    if (-not (Test-Path -LiteralPath $MavenPath)) { throw '需要 Maven 3.6.3+。安装 Maven 后重新打开终端，或传入 -MavenPath 完整路径。' }
    $taskRepository = Join-Path $PSScriptRoot 'tmp/m2'
    & $MavenPath -B "-Dmaven.repo.local=$taskRepository" package
    if ($LASTEXITCODE -ne 0) { throw '构建或测试失败，停止启动' }
}
$env:SERVER_PORT = "$Port"
$env:SERVER_ADDRESS = if ($Lan) { '0.0.0.0' } else { '127.0.0.1' }
Write-Host "联调页面 http://localhost:$Port ；Ctrl+C 停止。"
if ($Lan) { Write-Host '已启用局域网监听；请自行将防火墙限制为队友的可信来源，不设置公网端口转发。' }
& java -jar target/ride-backend-0.1.0.jar
