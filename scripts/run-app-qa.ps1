# Full QA uses only the dedicated Android emulator. No actions without -Run.
[CmdletBinding()]
param(
    [ValidateSet('full', 'report')]
    [string]$Mode = 'full',
    [string]$CompareTo,
    [string]$RunDir,
    [switch]$Run,
    [string]$Python
)

$ErrorActionPreference = 'Stop'
if (-not $Python -and $env:FGO_QA_PYTHON) {
    $Python = $env:FGO_QA_PYTHON
}
if (-not $Python) {
    $bundled = Join-Path $env:USERPROFILE '.cache\codex-runtimes\codex-primary-runtime\dependencies\python\python.exe'
    if (Test-Path -LiteralPath $bundled) {
        $Python = $bundled
    } else {
        $Python = (Get-Command python -CommandType Application -ErrorAction Stop).Source
    }
}
$cli = @('-B', '-X', 'utf8', (Join-Path $PSScriptRoot 'qa\app_qa.py'), '--mode', $Mode.ToLowerInvariant())
if ($CompareTo) { $cli += @('--compare-to', $CompareTo) }
if ($Run) { $cli += '--run' }
if ($RunDir) { $cli += @('--run-dir', $RunDir) }

& $Python @cli
exit $LASTEXITCODE
