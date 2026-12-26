# Tang Xiaotian / Windows
$ErrorActionPreference = 'Stop'
$store = Join-Path $PSScriptRoot '..\..\backend\.env.tang-glm.local'
Write-Host '唐小天 | 智谱 GLM 云端问答' -ForegroundColor Cyan
Write-Host '密钥由当前 Windows 账户加密保存。将向智谱发送一条不含订单数据的测试问题。'
Write-Host '密钥管理 https://bigmodel.cn/usercenter/proj-mgmt/apikeys'
Write-Host '只使用 GLM-4.7-Flash 免费模型，限流时回到本地。按 Ctrl+C 可取消。'
$secret = Read-Host '粘贴 智谱 API Key 后按回车，输入内容会隐藏' -AsSecureString
try {
    $key = [System.Net.NetworkCredential]::new('', $secret).Password.Trim()
    if ($key -notmatch '^[a-zA-Z0-9._-]{16,256}$' -or $key.StartsWith('sk-')) { throw 'format' }
    $body = @{
        model='glm-4.7-flash'
        messages=@(@{role = 'user'; content = 'Return only a JSON object {"ok":true} for this health check.' })
        thinking=@{type = 'disabled' }
        response_format=@{type = 'json_object' }
        max_tokens=64
        stream=$false
    } | ConvertTo-Json -Depth 6 -Compress
    $test = Invoke-RestMethod -Uri 'https://open.bigmodel.cn/api/paas/v4/chat/completions' -Method Post -ContentType 'application/json' -Body $body -Headers @{Authorization = ('Bearer ' + $key) } -TimeoutSec 25 -MaximumRedirection 0
    if (-not $test.choices[0].message.content) { throw 'model' }
    $protected = ConvertFrom-SecureString -SecureString (ConvertTo-SecureString -String $key -AsPlainText -Force)
    [IO.File]::WriteAllText($store, $protected, [Text.Encoding]::ASCII)
    Write-Host '验证通过。请刷新 http://127.0.0.1:8084/ 并登录，点击唐小天下方的“开启智谱 GLM”。' -ForegroundColor Green
} catch {
    if ($_.Exception.Message -eq 'format') { Write-Host '密钥格式有误，未更改配置。' -ForegroundColor Yellow }
    elseif ($_.Exception.Message -eq 'model') { Write-Host '免费模型没有返回可用结果，请稍后重试。' -ForegroundColor Yellow }
    elseif ($_.Exception.Response -and [int]$_.Exception.Response.StatusCode -eq 429) { Write-Host '免费模型正忙，请稍后重试。' -ForegroundColor Yellow }
    elseif ($_.Exception.Response -and [int]$_.Exception.Response.StatusCode -eq 401) { Write-Host '密钥验证未通过，请核对后重试。' -ForegroundColor Yellow }
    else { Write-Host '验证或保存未完成。请检查网络、文件权限及平台状态。' -ForegroundColor Yellow }
    exit 1
} finally {
    $key = $null
    $secret.Dispose()
}
