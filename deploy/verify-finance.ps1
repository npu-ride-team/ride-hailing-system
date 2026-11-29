param([string]$BaseUrl = 'http://127.0.0.1:8080', [Parameter(Mandatory)][string]$Token)
$ErrorActionPreference = 'Stop'
$headers = @{ Authorization = "Bearer $Token" }
$health = Invoke-RestMethod "$BaseUrl/api/health"
if ($health.status -ne 'UP') { throw 'Health check failed' }
$wallet = Invoke-RestMethod "$BaseUrl/api/finance/wallet" -Headers $headers
$ledger = @(Invoke-RestMethod "$BaseUrl/api/finance/ledger" -Headers $headers)
if ([decimal]$wallet.balance -lt 0) { throw 'Negative wallet balance' }
$cities = @(Invoke-RestMethod "$BaseUrl/api/pricing/cities" -Headers $headers)
Write-Output "Health UP; wallet readable; recent ledger rows $($ledger.Count); visible cities $($cities.Count)"
Write-Output 'This is a read smoke check, not a full payment/refund or deployment acceptance test.'
