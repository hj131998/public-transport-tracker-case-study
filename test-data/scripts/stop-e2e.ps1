<#
.SYNOPSIS
  Stops everything started by start-e2e.ps1 (mock feed server, backend, frontend dev server).
  Safe to run repeatedly: processes that already exited are ignored and the PID file is always removed.
#>
$root = Resolve-Path (Join-Path $PSScriptRoot '..\..')
$pidFile = Join-Path $root 'test-data\.e2e-pids'

if (-not (Test-Path $pidFile)) { Write-Host 'No tracked E2E processes.'; return }

foreach ($procId in (Get-Content $pidFile)) {
    if ($procId -notmatch '^\d+$') { continue }
    if (Get-Process -Id ([int]$procId) -ErrorAction SilentlyContinue) {
        # /T also stops child processes (npm -> node). Run through cmd so taskkill's stderr can never
        # surface as a PowerShell error, whatever $ErrorActionPreference the caller uses.
        cmd /c "taskkill /PID $procId /T /F >nul 2>&1"
        Write-Host "Stopped pid $procId"
    } else {
        Write-Host "pid $procId already exited"
    }
}
Remove-Item $pidFile -ErrorAction SilentlyContinue
