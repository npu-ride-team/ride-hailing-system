# 独立工作目录和测试库。仅运行明确列出的本地测试，不连接联调服务。
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath "$PSScriptRoot/../..").Path
$session = 'recovery-' + (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [guid]::NewGuid().ToString('N').Substring(0, 6)
$out = Join-Path $root "tmp/$session"
$project = Join-Path $out 'backend'
$cache = Join-Path $root 'tmp/m2'
$envNames = 'JAVA_HOME', 'Path', 'DB_URL', 'RH_REDIS_HOST', 'RH_REDIS_PORT', 'AMAP_WEB_KEY', 'RIDE_ADMIN_USERNAME', 'RIDE_ADMIN_PASSWORD'
$saved = @{}
foreach ($key in $envNames) { $saved[$key] = [Environment]::GetEnvironmentVariable($key, 'Process') }
$scenarios = [ordered]@{
    'RecoveryRestartTest#restartsAfterPaymentBeforeOrderConfirmation' = '支付已入账，重启应用后补齐订单状态'
    'FinanceTest#successfulPaymentsRotatePastConflictsWithoutDoubleCredit' = '前 50 笔账务异常，第 51 笔仍能补查'
    'FinanceTest#concurrentPaymentsOnlyCreditOnce' = '并发重复支付只入账一次'
    'RedisGateTest#onlyOneProbeAndLateRepliesCannotCloseTheCircuit' = '模拟 Redis 失败、探活与迟到响应'
    'TripIntegrityTest#meterFiltersRapidRoundTripButPreservesFastProgress' = '定位瞬间跳远折返及正常快速移动'
    'TripIntegrityTest#meterKeepsLongReturnTrip' = '长时间折返仍正常计费'
    'LongTrackTest#samplesEntireJourneyAndIncludesLatestFix' = '一万点以上轨迹仍保留最新定位'
    'WaitingOrderMatcherTest#onlyOneLocationSourceCanWriteUntilExplicitTakeoverOrExpiry' = '两个窗口定位冲突、接管与到期'
    'IdentityWorkflowTest#sixPagesEncryptedReviewResubmissionAndVehicleConstraints' = '证件重提后旧窗口无法误审'
    'OrderHistoryTest#traceIsAdminOnlyAndKeepsIndependentPaymentAndRefundRecords' = '多次支付与退款追踪、访问权限'
    'FareImpactTest#simulatesActualDistanceAndLockedShareWithoutChangingBilling' = '历史调价试算不改变原账单'
}
$results = [ordered]@{}
function Invoke-DrillProcess([string]$Program, [string[]]$Arguments, [string]$Log) {
    # Windows PowerShell 5 会将 JVM 的标准错误提示包装为错误对象，以进程退出码为准。
    $ErrorActionPreference = 'Continue'
    & $Program @Arguments 2>&1 | Out-File -Encoding utf8 -LiteralPath $Log
    return $LASTEXITCODE
}
Push-Location -LiteralPath $root
try {
    $jdk = @($env:JAVA_HOME, "$HOME/AppData/Local/Programs/IntelliJ IDEA 2025.2.2/jbr", "$env:ProgramFiles/Java/jdk-21") |
        Where-Object { $_ -and (Test-Path -LiteralPath "$_/release") -and (Select-String -LiteralPath "$_/release" -Pattern '^JAVA_VERSION="21[."]' -Quiet) } |
        Select-Object -First 1
    if (!$jdk) { throw '请先设置 JAVA_HOME，使用 JDK 21' }
    $env:JAVA_HOME = $jdk
    $env:Path = "$jdk/bin;$env:Path"
    $mvn = Join-Path $root 'tmp/tools/apache-maven-3.9.9/bin/mvn.cmd'
    if (!(Test-Path -LiteralPath $mvn)) { $mvn = (Get-Command mvn.cmd).Source }
    $env:RH_REDIS_HOST = '127.0.0.1'
    $env:RH_REDIS_PORT = '1'
    $env:AMAP_WEB_KEY = ''
    $env:RIDE_ADMIN_USERNAME = 'admin'
    $env:RIDE_ADMIN_PASSWORD = [guid]::NewGuid().ToString('N')
    $env:DB_URL = 'jdbc:h2:mem:drill;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1'
    New-Item -ItemType Directory -Path $project | Out-Null
    Copy-Item -LiteralPath 'backend/src', 'backend/pom.xml' -Destination $project -Recurse
    Write-Host "本次演练使用 H2 内存库和模拟网络。日志目录 $out"
    foreach ($suite in 'driver/tests/workbench-recovery.test.mjs', 'passenger/tests/live-updates.test.mjs') {
        $name = if ($suite.StartsWith('driver')) { '待收款异常时恢复行程和定位' } else { '弱网下更新轨迹，避免旧车费覆盖新读数' }
        $log = Join-Path $out ($suite.Split('/')[0] + '.log')
        $code = Invoke-DrillProcess 'node.exe' @('--test', '--test-reporter=tap', "frontend/$suite") $log
        $results[$name] = $code -eq 0 -and (Select-String -LiteralPath $log -Pattern '^# pass [1-9]' -Quiet)
    }
    Write-Host '正在运行服务重启、异常定位、支付补查和审核并发场景…'
    $options = @('-B', '-o', "-Dmaven.repo.local=$cache", ('-Dtest=' + ($scenarios.Keys -join ',')))
    $agent = 'net/bytebuddy/byte-buddy-agent/1.14.19/byte-buddy-agent-1.14.19.jar'
    if (Test-Path -LiteralPath "$cache/$agent") { $options += "-DargLine=-javaagent:../../m2/$agent" }
    Set-Location -LiteralPath $project
    $built = (Invoke-DrillProcess $mvn ($options + 'test') "$out/backend.log") -eq 0
    $passed = @{}
    foreach ($file in Get-ChildItem -Path 'target/surefire-reports/TEST-*.xml' -ErrorAction SilentlyContinue) {
        $xml = [xml](Get-Content -Encoding UTF8 -Raw -LiteralPath $file.FullName)
        foreach ($case in $xml.testsuite.testcase) {
            $id = $case.classname.Split('.')[-1] + '#' + $case.name
            $passed[$id] = !$case.failure -and !$case.error -and !$case.skipped
        }
    }
    foreach ($id in $scenarios.Keys) { $results[$scenarios[$id]] = $passed[$id] -eq $true }
    $report = foreach ($item in $results.GetEnumerator()) {
        $mark = if ($item.Value) { '通过' } else { '未通过或未执行' }
        "$mark    $($item.Key)"
    }
    $report | Set-Content -Encoding UTF8 -LiteralPath "$out/result.txt"
    $report | ForEach-Object { Write-Host $_ }
    if (!$built -or $results.Values -contains $false) { throw "请核对日志 $out" }
    Write-Host "全部 $($results.Count) 个场景通过。报告 $out/result.txt"
} finally {
    Pop-Location
    foreach ($key in $envNames) { [Environment]::SetEnvironmentVariable($key, $saved[$key], 'Process') }
}
