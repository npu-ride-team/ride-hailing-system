param(
    [ValidateSet('check', 'write')]
    [string]$Mode = 'check'
)

$ErrorActionPreference = 'Stop'
$taskRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$taskVersion = '1.24.0'
$taskModule = $null
foreach ($taskRelative in @('.style-tools/powershell', 'tmp/style-powershell')) {
    $taskCandidate = Join-Path $taskRoot "$taskRelative/PSScriptAnalyzer/$taskVersion/PSScriptAnalyzer.psd1"
    if (Test-Path -LiteralPath $taskCandidate) {
        $taskModule = $taskCandidate
        break
    }
}
if ($taskModule) {
    Import-Module -Name $taskModule -Force
} else {
    Import-Module -Name PSScriptAnalyzer -RequiredVersion $taskVersion -ErrorAction Stop
}
if ((Get-Module PSScriptAnalyzer).Version.ToString() -ne $taskVersion) {
    throw "Expected PSScriptAnalyzer $taskVersion"
}

function Get-ScriptShape {
    param([string]$Source, [string]$Name)

    $taskTokens = $null
    $taskErrors = $null
    $taskAst = [Management.Automation.Language.Parser]::ParseInput(
        $Source, $Name, [ref]$taskTokens, [ref]$taskErrors
    )
    if ($taskErrors.Count) {
        throw "PowerShell parse failed for ${Name}: $($taskErrors | Out-String)"
    }
    $taskTokenShape = @(
        foreach ($taskToken in $taskTokens) {
            if ($taskToken.Kind.ToString() -notin @('NewLine', 'EndOfInput', 'LineContinuation')) {
                @($taskToken.Kind.ToString(), $taskToken.Text)
            }
        }
    )
    $taskAstShape = @(
        foreach ($taskNode in $taskAst.FindAll({ param($node) $true }, $true)) {
            $taskEntry = @($taskNode.GetType().FullName)
            if ($taskNode -is [Management.Automation.Language.ConstantExpressionAst]) {
                $taskEntry += [string]$taskNode.Value
            }
            if ($taskNode -is [Management.Automation.Language.ExpandableStringExpressionAst]) {
                $taskEntry += $taskNode.Value
            }
            if ($taskNode -is [Management.Automation.Language.VariableExpressionAst]) {
                $taskEntry += $taskNode.VariablePath.UserPath
            }
            $taskEntry
        }
    )
    @($taskTokenShape, $taskAstShape) | ConvertTo-Json -Compress -Depth 20
}

$taskFiles = @(& git -C $taskRoot -c core.quotepath=false ls-files --cached --others --exclude-standard -- '*.ps1' '*.psd1')
if ($LASTEXITCODE -ne 0) {
    throw 'Cannot enumerate repository files'
}
$taskFiles = @($taskFiles | Sort-Object -Unique | Where-Object {
        [IO.Path]::GetExtension($_) -in @('.ps1', '.psd1') -and
        (Test-Path -LiteralPath (Join-Path $taskRoot $_) -PathType Leaf)
    })
$taskSettings = Join-Path $taskRoot 'config/style/powershell.psd1'
$taskEncoding = New-Object Text.UTF8Encoding($true, $true)
$taskChanged = 0
foreach ($taskFile in $taskFiles) {
    $taskPath = Join-Path $taskRoot $taskFile
    $taskBytes = [IO.File]::ReadAllBytes($taskPath)
    $taskSource = [IO.File]::ReadAllText($taskPath, $taskEncoding)
    $taskBefore = Get-ScriptShape -Source $taskSource -Name $taskFile
    $taskFormatted = Invoke-Formatter -ScriptDefinition $taskSource -Settings $taskSettings
    $taskFormatted = $taskFormatted.Replace("`r`n", "`n").Replace("`n", "`r`n")
    $taskFormatted = $taskFormatted.TrimEnd("`r", "`n") + "`r`n"
    if ($taskBefore -cne (Get-ScriptShape -Source $taskFormatted -Name $taskFile)) {
        throw "PowerShell AST or tokens changed: $taskFile"
    }
    $taskAgain = Invoke-Formatter -ScriptDefinition $taskFormatted -Settings $taskSettings
    $taskAgain = $taskAgain.Replace("`r`n", "`n").Replace("`n", "`r`n")
    $taskAgain = $taskAgain.TrimEnd("`r", "`n") + "`r`n"
    if ($taskFormatted -cne $taskAgain) {
        throw "PowerShell formatter is not idempotent: $taskFile"
    }
    [byte[]]$taskOutput = $taskEncoding.GetPreamble() + $taskEncoding.GetBytes($taskFormatted)
    if ([Convert]::ToBase64String($taskBytes) -cne [Convert]::ToBase64String($taskOutput)) {
        $taskChanged++
        if ($Mode -eq 'write') {
            [IO.File]::WriteAllBytes($taskPath, $taskOutput)
            Write-Host "Formatted $taskFile"
        } else {
            Write-Host "Would format $taskFile"
        }
    }
}
Write-Host "Checked $($taskFiles.Count) PowerShell files; $taskChanged required formatting."
if ($taskChanged -gt 0 -and $Mode -eq 'check') {
    exit 1
}
