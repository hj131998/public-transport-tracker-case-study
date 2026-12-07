<#
.SYNOPSIS
  Starts the end-to-end test stack: mock feed server + backend (and optionally the frontend).

.DESCRIPTION
  -Mode Live  (default)  backend in LIVE mode, pointed at the mock feed server (no internet, no API keys)
  -Mode Mock             backend in MOCK mode (built-in sample data, no feed server needed)
  -BackendPort           port for the backend (default 8080). Use another port if 8080 is already taken,
                         then pass the same value to verify-e2e.ps1 via -Base http://localhost:<port>
  -Frontend              also start the Vite dev server on http://localhost:3000
                         (its proxy targets port 8080, so use it only with the default -BackendPort)

  Refuses to start if a required port is already in use, so it can never report "UP" for someone
  else's process. Processes are tracked in test-data/.e2e-pids so stop-e2e.ps1 can clean them up.
  Build the backend JAR first:  cd backend/transport-tracker-bff ; mvn -DskipTests package
#>
param(
    [ValidateSet('Live', 'Mock')][string]$Mode = 'Live',
    [int]$BackendPort = 8080,
    [int]$MockPort = 9099,
    [switch]$Frontend
)

$ErrorActionPreference = 'Stop'
$root = Resolve-Path (Join-Path $PSScriptRoot '..\..')
$jar = Join-Path $root 'backend\transport-tracker-bff\target\transport-tracker-bff-1.0.0.jar'
$pidFile = Join-Path $root 'test-data\.e2e-pids'

if (-not (Test-Path $jar)) { throw "Backend JAR not found: $jar`nRun: cd backend/transport-tracker-bff ; mvn -DskipTests package" }
if (Test-Path $pidFile) { Write-Host 'Previous stack found, stopping it first...'; & (Join-Path $PSScriptRoot 'stop-e2e.ps1') }

function Assert-PortFree([int]$Port, [string]$What) {
    $listener = Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($listener) {
        $owner = Get-CimInstance Win32_Process -Filter "ProcessId=$($listener.OwningProcess)" -ErrorAction SilentlyContinue
        throw ("Port $Port ($What) is already in use by pid $($listener.OwningProcess) [$($owner.Name)].`n" +
               "Stop that process, or choose another port, e.g.  -BackendPort 8081")
    }
}
Assert-PortFree $BackendPort 'backend'
if ($Mode -eq 'Live') { Assert-PortFree $MockPort 'mock feed server' }

$pids = @()

if ($Mode -eq 'Live') {
    $mock = Start-Process node -ArgumentList @('server.js', "$MockPort") -WorkingDirectory (Join-Path $root 'test-data\mock-feed-server') -PassThru -WindowStyle Hidden
    $pids += $mock.Id
    Write-Host "Mock feed server started (pid $($mock.Id)) on http://localhost:$MockPort"
    $env:DATA_SOURCE_MODE = 'LIVE'
    # The jar path is quoted explicitly: Start-Process does not quote array elements, and this
    # repo's path contains a space ("Case Study").
    $javaArgs = @('-jar', "`"$jar`"", "--server.port=$BackendPort",
        "--app.transit-api.mta.base-url=http://localhost:$MockPort",
        "--app.transit-api.transit-land.base-url=http://localhost:$MockPort",
        '--app.transit-api.transit-land.api-key=e2e-test-key',
        # Bus data counts as fresh for 30 s instead of 90 s, so the outage test in verify-e2e.ps1
        # (which waits 32 s) is deterministic
        '--app.transit-api.transit-land.max-age-seconds=30')
} else {
    $env:DATA_SOURCE_MODE = 'MOCK'
    $javaArgs = @('-jar', "`"$jar`"", "--server.port=$BackendPort")
}

$backend = Start-Process java -ArgumentList $javaArgs -WorkingDirectory (Split-Path $jar) -PassThru -WindowStyle Hidden
$pids += $backend.Id
Write-Host "Backend started (pid $($backend.Id)) in $($Mode.ToUpper()) mode on http://localhost:$BackendPort"

if ($Frontend) {
    $fe = Start-Process cmd -ArgumentList @('/c', 'npm run dev') -WorkingDirectory (Join-Path $root 'frontend') -PassThru -WindowStyle Hidden
    $pids += $fe.Id
    Write-Host "Frontend dev server starting (pid $($fe.Id)) on http://localhost:3000"
}

$pids | Set-Content $pidFile

Write-Host 'Waiting for the backend to become healthy...'
$healthy = $false
for ($i = 0; $i -lt 60; $i++) {
    if ($backend.HasExited) {
        & (Join-Path $PSScriptRoot 'stop-e2e.ps1')
        throw "The backend process exited during startup (exit code $($backend.ExitCode))."
    }
    try { Invoke-RestMethod "http://localhost:$BackendPort/api/v1/health" -TimeoutSec 2 | Out-Null; $healthy = $true; break }
    catch { Start-Sleep 2 }
}
if (-not $healthy) { & (Join-Path $PSScriptRoot 'stop-e2e.ps1'); throw 'Backend did not become healthy within 2 minutes.' }
Write-Host 'Backend is UP.' -ForegroundColor Green

if ($Mode -eq 'Live') { Write-Host 'Giving the first background Transit.land fetch a few seconds...'; Start-Sleep 8 }
$baseArg = if ($BackendPort -ne 8080) { " -Base http://localhost:$BackendPort" } else { '' }
Write-Host "`nReady. Verify with:  .\test-data\scripts\verify-e2e.ps1 -Mode $Mode$baseArg" -ForegroundColor Green
