<#
.SYNOPSIS
  Runs the route-planning test data (test-data/route-planning/cases.json) against a running backend.

.DESCRIPTION
  Start the stack first:   .\start-e2e.ps1 -Mode Live            (add -BackendPort 8081 if 8080 is taken)
  Then:                    .\verify-route-planning.ps1 [-Port 8081]

  Every case has its own expectations (route ids, modes, minute ranges, delay, ...). On top of that, EVERY
  non-empty answer is checked against structural invariants: score = travel + 5 per transfer + live delay
  + 10 if disrupted, options sorted by score, at most 5, unique route ids, DIRECT has no transfer stop,
  TRANSFER has one, sane NYC coordinates, known mode values.

  -Mode Live    (default) all cases; first warms the bus routes so their stops become plannable
  -Mode Static  only cases that need nothing but the bundled MTA GTFS (works with the backend in MOCK mode)
  -Group / -Id  run a subset (substring match on group name / exact case id)
  -ShowActual   print what the planner returned for every case (handy to refresh expectations)
#>
param(
    [int]$Port = 8080,
    [ValidateSet('Live', 'Static')][string]$Mode = 'Live',
    [string]$Group = '',
    [string]$Id = '',
    [switch]$ShowActual
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$Base = "http://localhost:$Port"
$Arrow = [string][char]0x2192
$casesFile = Join-Path $PSScriptRoot '..\route-planning\cases.json'
$data = Get-Content $casesFile -Raw -Encoding UTF8 | ConvertFrom-Json

$script:Pass = 0
$script:Failed = @()

# ───────────────────────────── helpers ─────────────────────────────

function Prop($Obj, [string]$Name) {
    $p = $Obj.PSObject.Properties[$Name]
    if ($p) { return $p.Value } else { return $null }
}
function Has($Obj, [string]$Name) { return $null -ne $Obj.PSObject.Properties[$Name] }

function Get-Plan([string]$From, [string]$To) {
    $uri = "$Base/api/v1/planner/plan?fromStopId=$([uri]::EscapeDataString($From))&toStopId=$([uri]::EscapeDataString($To))"
    $resp = Invoke-WebRequest $uri -UseBasicParsing -TimeoutSec 60
    # The API sends UTF-8 without a charset; Windows PowerShell 5.1 would decode it as Latin-1 and mangle the arrow.
    $text = [Text.Encoding]::UTF8.GetString($resp.RawContentStream.ToArray())
    $parsed = $text | ConvertFrom-Json
    if ($null -eq $parsed) { return ,@() }
    return ,@($parsed | ForEach-Object { $_ })
}

function Norm-Route([string]$Route) { return ($Route -replace "\s*$Arrow\s*", '>').Trim() }
function Norm-Mode([string]$Mode) { return (($Mode -replace "\s*$Arrow\s*", '>') -replace '\s', '') }
function In-Range($Value, $Range) { return ($Value -ge $Range[0] -and $Value -le $Range[1]) }

function Summarize($Opts) {
    if ($Opts.Count -eq 0) { return '(no options)' }
    return (($Opts | ForEach-Object {
        $t = if ($_.transferStop) { ' @' + $_.transferStop } else { '' }
        $d = if ($_.liveDelayMinutes -or $_.disrupted) { " delay=$($_.liveDelayMinutes)$(if ($_.disrupted) { '!' })" } else { '' }
        "$(Norm-Route $_.routeId) $($_.travelMinutes)m score=$($_.score)$d$t"
    }) -join ' | ')
}

$KnownModes = @('SUBWAY', 'BUS', 'SUBWAY>SUBWAY', 'SUBWAY>BUS', 'BUS>SUBWAY', 'BUS>BUS')

# Structural rules that must hold for ANY answer, whatever the stops are.
function Test-Invariants($Opts) {
    $f = @()
    if ($Opts.Count -gt 5) { $f += "more than 5 options ($($Opts.Count))" }
    $prev = -1
    $seen = @{}
    foreach ($o in $Opts) {
        $r = Norm-Route $o.routeId
        if ($seen.ContainsKey($r)) { $f += "duplicate route '$r'" }
        $seen[$r] = $true

        $expectedScore = $o.travelMinutes + (5 * $o.transfers) + $o.liveDelayMinutes + $(if ($o.disrupted) { 10 } else { 0 })
        if ($o.score -ne $expectedScore) { $f += "$r score $($o.score) != travel+transfers+delay+disruption = $expectedScore" }
        if ($o.score -lt $prev) { $f += "options not sorted by score ($r)" }
        $prev = $o.score

        if ($o.travelMinutes -lt 1) { $f += "$r travelMinutes < 1" }
        if (-not $o.originStop -or -not $o.destStop) { $f += "$r missing origin/dest name" }
        if ($KnownModes -notcontains (Norm-Mode $o.mode)) { $f += "$r unknown mode '$($o.mode)'" }

        if ($o.type -eq 'DIRECT') {
            if ($o.transfers -ne 0 -or $o.transferStop) { $f += "$r DIRECT must have 0 transfers and no transfer stop" }
        } elseif ($o.type -eq 'TRANSFER') {
            if ($o.transfers -ne 1 -or -not $o.transferStop) { $f += "$r TRANSFER must have 1 transfer and a transfer stop" }
            if ($r -notlike '*>*') { $f += "$r TRANSFER route id should contain two routes" }
            if ($o.transferLat -eq 0) { $f += "$r TRANSFER missing transfer coordinates" }
        } else { $f += "$r unknown type '$($o.type)'" }

        foreach ($pair in @(@($o.originLat, $o.originLon), @($o.destLat, $o.destLon))) {
            if ($pair[0] -lt 40 -or $pair[0] -gt 41.5 -or $pair[1] -lt -75 -or $pair[1] -gt -73) { $f += "$r coordinates outside NYC ($($pair -join ','))" }
        }
    }
    return $f
}

# The case's own expectations.
function Test-Expectations($Opts, $E) {
    $f = @()
    if (Prop $E 'none') {
        if ($Opts.Count -ne 0) { $f += "expected no options, got $($Opts.Count)" }
        return $f
    }
    if ($Opts.Count -eq 0) { return @('expected options, got none') }

    $routes = @($Opts | ForEach-Object { Norm-Route $_.routeId })
    $best = $Opts[0]
    $bestRoute = $routes[0]

    if (Has $E 'count') {
        $r = Prop $E 'count'
        if (-not (In-Range $Opts.Count $r)) { $f += "option count $($Opts.Count) not in [$($r[0])..$($r[1])]" }
    }
    foreach ($inc in @(Prop $E 'include')) {
        if ($inc -and $routes -notcontains $inc) { $f += "missing route '$inc'" }
    }
    if (Has $E 'best') {
        $allowed = @(Prop $E 'best')
        if ($allowed -notcontains $bestRoute) { $f += "best is '$bestRoute', expected one of [$($allowed -join ', ')]" }
    }
    if (Has $E 'slowestIs') {
        $slowest = ($Opts | Sort-Object { [int]$_.score } | Select-Object -Last 1)
        if ((Norm-Route $slowest.routeId) -ne (Prop $E 'slowestIs')) { $f += "slowest option is '$(Norm-Route $slowest.routeId)', expected '$(Prop $E 'slowestIs')'" }
    }
    if ((Has $E 'bestType') -and $best.type -ne (Prop $E 'bestType')) { $f += "best type $($best.type) != $(Prop $E 'bestType')" }
    if ((Has $E 'bestMode') -and (Norm-Mode $best.mode) -ne (Prop $E 'bestMode')) { $f += "best mode $(Norm-Mode $best.mode) != $(Prop $E 'bestMode')" }
    if (Has $E 'bestMinutes') {
        $r = Prop $E 'bestMinutes'
        if (-not (In-Range $best.travelMinutes $r)) { $f += "best travel $($best.travelMinutes) min not in [$($r[0])..$($r[1])]" }
    }
    if (Has $E 'bestScore') {
        $r = Prop $E 'bestScore'
        if (-not (In-Range $best.score $r)) { $f += "best score $($best.score) not in [$($r[0])..$($r[1])]" }
    }
    if ((Has $E 'bestDelay') -and $best.liveDelayMinutes -ne (Prop $E 'bestDelay')) { $f += "best live delay $($best.liveDelayMinutes) != $(Prop $E 'bestDelay')" }
    if ((Has $E 'bestDisrupted') -and [bool]$best.disrupted -ne [bool](Prop $E 'bestDisrupted')) { $f += "best disrupted=$($best.disrupted), expected $(Prop $E 'bestDisrupted')" }
    if (Has $E 'allMaxMinutes') {
        $max = Prop $E 'allMaxMinutes'
        foreach ($o in $Opts) { if ($o.travelMinutes -gt $max) { $f += "$(Norm-Route $o.routeId) takes $($o.travelMinutes) min (> $max)" } }
    }
    if ((Has $E 'transferAt') -and $best.transferStop -notlike "*$(Prop $E 'transferAt')*") { $f += "best transfers at '$($best.transferStop)', expected '*$(Prop $E 'transferAt')*'" }
    if (Has $E 'noMode') {
        $bad = Prop $E 'noMode'
        foreach ($o in $Opts) { if ((Norm-Mode $o.mode) -like "*$bad*") { $f += "$(Norm-Route $o.routeId) has mode $(Norm-Mode $o.mode) (must not contain $bad)" } }
    }
    if (Has $E 'perRoute') {
        foreach ($rp in (Prop $E 'perRoute').PSObject.Properties) {
            $match = @($Opts | Where-Object { (Norm-Route $_.routeId) -eq $rp.Name })
            if ($match.Count -eq 0) { $f += "route '$($rp.Name)' not offered"; continue }
            if ((Has $rp.Value 'delay') -and $match[0].liveDelayMinutes -ne $rp.Value.delay) { $f += "route $($rp.Name) delay $($match[0].liveDelayMinutes) != $($rp.Value.delay)" }
            if ((Has $rp.Value 'disrupted') -and [bool]$match[0].disrupted -ne [bool]$rp.Value.disrupted) { $f += "route $($rp.Name) disrupted=$($match[0].disrupted)" }
        }
    }
    return $f
}

function Report([string]$Name, [string[]]$Failures, [string]$Actual) {
    if ($Failures.Count -eq 0) {
        $script:Pass++
        Write-Host "  PASS  $Name" -ForegroundColor Green
    } else {
        $script:Failed += "$Name :: $($Failures -join '; ')"
        Write-Host "  FAIL  $Name" -ForegroundColor Red
        $Failures | ForEach-Object { Write-Host "          - $_" -ForegroundColor Red }
        if ($Actual) { Write-Host "          actual: $Actual" -ForegroundColor DarkYellow }
    }
}

# ───────────────────────────── preconditions ─────────────────────────────
try { Invoke-RestMethod "$Base/api/v1/health" -TimeoutSec 5 | Out-Null }
catch { Write-Host "Backend not reachable at $Base. Start it with start-e2e.ps1 (add -BackendPort $Port if needed)." -ForegroundColor Red; exit 1 }

$cases = @($data.cases)
if ($Mode -eq 'Static') { $cases = @($cases | Where-Object { $_.needs -eq 'static' }) }
if ($Group) { $cases = @($cases | Where-Object { $_.group -like "*$Group*" }) }
if ($Id) { $cases = @($cases | Where-Object { $_.id -eq $Id }) }
if ($cases.Count -eq 0) { Write-Host 'No cases selected.' -ForegroundColor Yellow; exit 1 }

if ($Mode -eq 'Live' -and ($cases | Where-Object { $_.needs -eq 'live' })) {
    Write-Host 'Warming bus routes so their stops are known to the planner: ' -NoNewline
    foreach ($route in $data.warmup) {
        try { Invoke-WebRequest "$Base/api/v1/transit?city=NYC&route=$route&mode=BUS" -UseBasicParsing -TimeoutSec 60 | Out-Null; Write-Host "$route " -NoNewline } catch { Write-Host "$route(FAILED) " -NoNewline -ForegroundColor Red }
    }
    Write-Host ''
}

# ───────────────────────────── run the cases ─────────────────────────────
$lastGroup = ''
foreach ($c in $cases) {
    if ($c.group -ne $lastGroup) { Write-Host "`n== $($c.group)" -ForegroundColor Cyan; $lastGroup = $c.group }
    try {
        $opts = Get-Plan $c.from $c.to
        $failures = @()
        $failures += Test-Expectations $opts $c.expect
        if ($opts.Count -gt 0) { $failures += Test-Invariants $opts }
        $name = "$($c.id)  $($c.title)  [$($c.from) -> $($c.to)]"
        Report $name $failures (Summarize $opts)
        if ($ShowActual -and $failures.Count -eq 0) { Write-Host "          $(Summarize $opts)" -ForegroundColor DarkGray }
    } catch {
        Report "$($c.id)  $($c.title)" @("request failed: $($_.Exception.Message)") ''
    }
}

# ───────────────────────────── cross-case properties ─────────────────────────────
if (-not $Id -and -not $Group) {
    Write-Host "`n== Properties that must hold across requests" -ForegroundColor Cyan

    # Reversing a trip finds the same lines, in similar time.
    foreach ($pair in @(@('127', '132'), @('101', '142'), @('D16', 'D20'), @('R16', 'R20'), @('L01', 'L08'), @('120', '132'))) {
        $a = Get-Plan $pair[0] $pair[1]; $b = Get-Plan $pair[1] $pair[0]
        $f = @()
        $ra = @($a | ForEach-Object { Norm-Route $_.routeId } | Sort-Object); $rb = @($b | ForEach-Object { Norm-Route $_.routeId } | Sort-Object)
        if (($ra -join ',') -ne ($rb -join ',')) { $f += "different lines each way: [$($ra -join ' ')] vs [$($rb -join ' ')]" }
        elseif ($a.Count -gt 0) {
            $tolerance = [Math]::Max(3, [Math]::Ceiling(0.2 * $a[0].travelMinutes))
            if ([Math]::Abs($a[0].travelMinutes - $b[0].travelMinutes) -gt $tolerance) { $f += "best time differs too much: $($a[0].travelMinutes) vs $($b[0].travelMinutes) min" }
        }
        Report "symmetry  $($pair[0]) <-> $($pair[1])" $f (Summarize $a)
    }

    # Asking twice gives the same answer (no hidden randomness in tie-breaking).
    $first = Summarize (Get-Plan 'R01' 'D43'); $second = Summarize (Get-Plan 'R01' 'D43')
    Report 'repeatable  R01 -> D43 gives identical results twice' @($(if ($first -ne $second) { "results differ between calls" })) $first

    # Platform ids behave exactly like their parent station.
    $parent = Summarize (Get-Plan '101' '142'); $platform = Summarize (Get-Plan '101S' '142N')
    Report 'platform ids  101S -> 142N equals 101 -> 142' @($(if ($parent -ne $platform) { "differs from parent-station result" })) $platform
}

# ───────────────────────────── summary ─────────────────────────────
Write-Host ''
if ($script:Failed.Count -eq 0) {
    Write-Host "ALL $($script:Pass) ROUTE-PLANNING CHECKS PASSED" -ForegroundColor Green
    exit 0
}
Write-Host "$($script:Pass) passed, $($script:Failed.Count) FAILED" -ForegroundColor Red
$script:Failed | ForEach-Object { Write-Host "  - $_" -ForegroundColor Red }
exit 1
