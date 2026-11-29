param([Parameter(Mandatory)][string]$BackupDirectory, [Parameter(Mandatory)][string]$DestinationFile)
$ErrorActionPreference = 'Stop'
$backup = (Resolve-Path -LiteralPath $BackupDirectory).Path
$source = Join-Path $backup 'database.mv.db'
$manifest = Get-Content -LiteralPath (Join-Path $backup 'manifest.json') -Raw | ConvertFrom-Json
if ($manifest.format -ne 1 -or $manifest.databaseType -ne 'H2 offline') { throw 'Unsupported backup manifest' }
if ((Get-FileHash -LiteralPath $source -Algorithm SHA256).Hash -ne $manifest.sha256) { throw 'Backup checksum mismatch' }
$destination = [IO.Path]::GetFullPath($DestinationFile)
if (-not $destination.EndsWith('.mv.db')) { throw 'Destination must end in .mv.db' }
if (Test-Path -LiteralPath $destination) { throw 'Destination already exists. Restore to a separate location; existing data is never overwritten.' }
$parent = Split-Path $destination -Parent
New-Item -ItemType Directory -Force -Path $parent | Out-Null
$inputStream = [IO.File]::OpenRead($source); $outputStream = $null
try {
    $outputStream = [IO.File]::Open($destination, 'CreateNew', 'Write', 'None')
    $inputStream.CopyTo($outputStream)
} finally { if ($outputStream) { $outputStream.Dispose() }; $inputStream.Dispose() }
if ((Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash -ne $manifest.sha256) { throw 'Restore checksum mismatch' }
Write-Output "Restored to separate database: $destination"
Write-Output 'Start a separate backend against this file and run health plus account/order/ledger checks before switching environments.'
