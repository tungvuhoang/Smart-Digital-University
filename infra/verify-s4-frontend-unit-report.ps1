[CmdletBinding()]
param([Parameter(Mandatory)][string]$Report)

$ErrorActionPreference = 'Stop'
if (!(Test-Path -LiteralPath $Report -PathType Leaf)) { throw "Missing Vitest report $Report" }
$result = Get-Content -LiteralPath $Report -Raw -Encoding utf8 | ConvertFrom-Json
if ($null -eq $result -or $result.success -isnot [bool] -or !$result.success) {
    throw 'Vitest report does not confirm success'
}

$counts = @{}
foreach ($field in @('numTotalTests','numPassedTests','numFailedTests','numPendingTests','numTodoTests')) {
    if ($result.PSObject.Properties.Name -cnotcontains $field -or
        ($result.$field -isnot [int] -and $result.$field -isnot [long]) -or $result.$field -lt 0) {
        throw "Vitest report has invalid $field"
    }
    $counts[$field] = [long]$result.$field
}
if ($counts.numTotalTests -le 0 -or $counts.numFailedTests -ne 0 -or
    $counts.numPendingTests -ne 0 -or $counts.numTodoTests -ne 0 -or
    $counts.numPassedTests -ne $counts.numTotalTests) {
    throw 'Vitest report has zero, failed, skipped, todo or unpassed tests'
}

$files = @($result.testResults)
if ($null -eq $result.testResults -or $files.Count -eq 0) { throw 'Vitest report has no test files' }
$assertions = @()
foreach ($file in $files) {
    if ($file.status -cne 'passed' -or $null -eq $file.assertionResults) {
        throw 'Vitest report has a failed or malformed test file'
    }
    $assertions += @($file.assertionResults)
}
if ($assertions.Count -ne $counts.numTotalTests -or
    @($assertions | Where-Object { $_.status -cne 'passed' }).Count -ne 0) {
    throw 'Vitest assertion inventory differs from passing test total'
}
"Vitest PASS: $($counts.numPassedTests)/$($counts.numTotalTests) tests, 0 failed/skipped/todo, $($files.Count) files"
