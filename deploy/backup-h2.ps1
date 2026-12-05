param([string]$DatabaseFile = '', [string]$BackupDirectory = '')
$ErrorActionPreference = 'Stop'
$project = Split-Path $PSScriptRoot -Parent
if (-not $DatabaseFile) { $DatabaseFile = Join-Path $project 'backend/data/ride.mv.db' }
if (-not $BackupDirectory) { $BackupDirectory = Join-Path $project 'output/backups' }
$source = (Resolve-Path -LiteralPath $DatabaseFile).Path
if (-not $source.EndsWith('.mv.db')) { throw 'Expected an H2 .mv.db file' }
New-Item -ItemType Directory -Force -Path $BackupDirectory | Out-Null
$destination = Join-Path $BackupDirectory ('h2-' + (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $destination | Out-Null
$stream = $null; $copy = $null
try {
    # Refuse a live database. Never stop a service or copy partially locked data.
    $stream = [System.IO.File]::Open($source, 'Open', 'Read', 'None')
    $copy = [System.IO.File]::Open((Join-Path $destination 'database.mv.db'), 'CreateNew', 'Write', 'None')
    $stream.CopyTo($copy); $copy.Dispose(); $copy = $null
    $digest = (Get-FileHash -LiteralPath (Join-Path $destination 'database.mv.db') -Algorithm SHA256).Hash
    $revision = & git -C $project rev-parse HEAD
    @{ format = 1; sha256 = $digest; gitCommit = $revision; createdUtc = [DateTime]::UtcNow.ToString('o'); databaseType = 'H2 offline' } |
        ConvertTo-Json | Set-Content -LiteralPath (Join-Path $destination 'manifest.json') -Encoding utf8
    Write-Output "Backup created: $destination"
} catch { throw "Backup did not complete. Stop the backend before backing up H2. $($_.Exception.Message)" }
finally { if ($copy) { $copy.Dispose() }; if ($stream) { $stream.Dispose() } }
