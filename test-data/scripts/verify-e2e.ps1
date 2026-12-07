<#
.SYNOPSIS
  Runs the end-to-end API checks for the Public Transport Tracker against a running stack.

.DESCRIPTION
  Start the stack first with:  .\start-e2e.ps1            (mock feed server + backend in LIVE mode)
  Then run:                    .\verify-e2e.ps1

  Every expected value comes from test-data/mock-feed-server/scenarios.json and the bundled MTA
  GTFS static data, so the results are deterministic. Exits with code 1 if any check fails.

  -Mode Live  (default) full suite, needs the mock feed server
  -Mode Mock  backend started with DATA_SOURCE_MODE=MOCK: only checks that do not need live data
  -SkipDegradation  skips the ~35 s outage/recovery test
#>
param(
    [string]$Base = 'http://localhost:8080',
    [string]$Mock = 'http://localhost:9099',
    [ValidateSet('Live', 'Mock')][string]$Mode = 'Live',
    [switch]$SkipDegradation
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'   # Invoke-WebRequest progress bars garble the output
$script:Pass = 0
$script:Failures = @()

function Check([string]$Name, [bool]$Ok, [string]$Detail = '') {
    if ($Ok) { $script:Pass++; Write-Host "  PASS  $Name" -ForegroundColor Green }
    else { $script:Failures += "$Name  $Detail"; Write-Host "  FAIL  $Name  $Detail" -ForegroundColor Red }
}
function Section([string]$Title) { Write-Host "`n== $Title" -ForegroundColor Cyan }
function Api([string]$Path) { Invoke-RestMethod "$Base$Path" -TimeoutSec 30 }
# Windows PowerShell 5.1 returns a JSON array as ONE object; Invoke-WebRequest + ConvertFrom-Json then
# enumerating guarantees a real array (and a correct .Count, including 0 and 1 elements).
function ApiArray([string]$Path) {
    $json = (Invoke-WebRequest "$Base$Path" -UseBasicParsing -TimeoutSec 30).Content
    $parsed = $json | ConvertFrom-Json
    if ($null -eq $parsed) { return ,@() }
    return ,@($parsed | ForEach-Object { $_ })
}
function Status([string]$Path, [hashtable]$Headers = @{}) {
    try { return [int](Invoke-WebRequest "$Base$Path" -UseBasicParsing -Headers $Headers -TimeoutSec 30).StatusCode }
    catch { if ($_.Exception.Response) { return [int]$_.Exception.Response.StatusCode } else { return -1 } }
}
function Transit([string]$City, [string]$Route, [string]$Mode = 'BUS') {
    Api "/api/v1/transit?city=$City&route=$Route&mode=$Mode"
}
function Types($Response) { (@($Response.alerts) | ForEach-Object { $_.type } | Sort-Object) -join ',' }
function Plan([string]$From, [string]$To) { ApiArray "/api/v1/planner/plan?fromStopId=$From&toStopId=$To" }

# ───────────────────────────── preconditions ─────────────────────────────
Section 'Preconditions'
try { Api '/api/v1/health' | Out-Null; Check 'Backend reachable' $true } catch { Check 'Backend reachable' $false $Base; exit 1 }
if ($Mode -eq 'Live') {
    try { Invoke-RestMethod "$Mock/__health" -TimeoutSec 5 | Out-Null; Check 'Mock feed server reachable' $true }
    catch { Check 'Mock feed server reachable' $false $Mock; exit 1 }
}

# ───────────────────────────── health / platform ─────────────────────────────
Section 'Health, headers and CORS'
$h = Api '/api/v1/health'
Check 'GET /health is UP' ($h.status -eq 'UP')
$ready = Api '/api/v1/health/ready'
Check 'GET /health/ready is READY with cacheSize' ($ready.status -eq 'READY' -and $null -ne $ready.cacheSize)
$resp = Invoke-WebRequest "$Base/api/v1/health" -UseBasicParsing -Headers @{ 'X-Trace-Id' = 'e2e-trace-123' }
Check 'X-Trace-Id is echoed back' ($resp.Headers['X-Trace-Id'] -eq 'e2e-trace-123')
$resp = Invoke-WebRequest "$Base/api/v1/health" -UseBasicParsing
Check 'X-Trace-Id is generated when absent' (-not [string]::IsNullOrWhiteSpace($resp.Headers['X-Trace-Id']))
$resp = Invoke-WebRequest "$Base/api/v1/health" -UseBasicParsing -Headers @{ Origin = 'http://localhost:3000' }
Check 'CORS allows http://localhost:3000' ($resp.Headers['Access-Control-Allow-Origin'] -eq 'http://localhost:3000')
Check 'CORS rejects a foreign origin' ((Status '/api/v1/health' @{ Origin = 'http://evil.example' }) -eq 403)

Section 'Request validation'
Check 'missing route -> 400' ((Status '/api/v1/transit?city=NYC') -eq 400)
Check 'missing city -> 400' ((Status '/api/v1/transit?route=L') -eq 400)
Check 'blank route -> 400' ((Status '/api/v1/transit?city=NYC&route=') -eq 400)
Check 'invalid mode (PLANE) -> 400' ((Status '/api/v1/transit?city=NYC&route=L&mode=PLANE') -eq 400)
Check 'planner missing toStopId -> 400' ((Status '/api/v1/planner/plan?fromStopId=127') -eq 400)
Check 'routes/plan missing params -> 400' ((Status '/api/v1/routes/plan?city=NYC') -eq 400)

# ───────────────────────────── MOCK mode ─────────────────────────────
if ($Mode -eq 'Mock') {
    Section 'MOCK data-source mode'
    $r = Transit 'NYC' 'L'
    Check 'dataSource is MOCK and offline' ($r.dataSource -eq 'MOCK' -and $r.offline -eq $true)
    Check '3 deterministic mock vehicles' (@($r.vehicles).Count -eq 3 -and $r.vehicles[0].vehicleId -eq 'MOCK-V001')
    Check '1 mock alert (DISRUPTION)' ((Types $r) -eq 'DISRUPTION')
    Check 'warning says mock mode' ($r.warning -like '*Mock mode*')
    Check 'HATEOAS links present' (($r.links.PSObject.Properties.Name | Sort-Object) -join ',' -eq 'alerts,alternatives,self,vehicles')
    $plan = Api '/api/v1/routes/plan?city=NYC&from=Home&to=Work'
    Check 'mock route plan has 3-stop primary route' (@($plan.primaryRoute.stops).Count -eq 3 -and $plan.primaryRoute.stops[0].name -eq 'Home')
}

# ───────────────────────────── LIVE: bus ─────────────────────────────
if ($Mode -eq 'Live') {
    Section 'NYC bus - every alert path'
    $m15 = Transit 'NYC' 'M15'
    Check 'M15 LIVE/CACHED, online' (($m15.dataSource -in 'LIVE', 'CACHED') -and $m15.offline -eq $false)
    Check 'M15 has 4 vehicles (GPS-less bus ignored)' (@($m15.vehicles).Count -eq 4) "got $(@($m15.vehicles).Count)"
    Check 'M15 healthy -> 0 alerts' (@($m15.alerts).Count -eq 0) (Types $m15)
    $v = @($m15.vehicles) | Where-Object { $_.vehicleId -eq 'M15-002' }
    Check 'M15-002: 2 min late, MEDIUM crowding, stop name resolved' ($v.delayMinutes -eq 2 -and $v.crowding -eq 'MEDIUM' -and $v.nextStop -eq '1 AV/E 14 ST' -and $v.eta -eq '~2 min late')
    Check 'M15 links present' (($m15.links.PSObject.Properties.Name | Sort-Object) -join ',' -eq 'alerts,alternatives,self,vehicles')

    $b63 = Transit 'NYC' 'B63'
    Check 'B63 -> DELAY, DISRUPTION x2, CROWDING (4 alerts)' ((Types $b63) -eq 'CROWDING,DELAY,DISRUPTION,DISRUPTION') (Types $b63)
    $bus = @($b63.vehicles) | Where-Object { $_.vehicleId -eq 'B63-001' }
    Check 'B63-001: 18 min late, disrupted, HIGH crowding' ($bus.delayMinutes -eq 18 -and $bus.disrupted -eq $true -and $bus.crowding -eq 'HIGH')
    Check 'B63 agency detour alert text present' (@($b63.alerts | Where-Object { $_.message -like '*detoured via 4 Av*' }).Count -eq 1)

    $q58 = Transit 'NYC' 'Q58'
    Check 'Q58 -> exactly one CROWDING alert' ((Types $q58) -eq 'CROWDING') (Types $q58)
    $bx = Transit 'NYC' 'Bx12'
    Check 'Bx12 -> DISRUPTION x2 (vehicle + agency), no DELAY' ((Types $bx) -eq 'DISRUPTION,DISRUPTION') (Types $bx)
    $m1 = Transit 'NYC' 'M1'
    Check 'M1 -> single agency alert' ((Types $m1) -eq 'DISRUPTION' -and @($m1.vehicles).Count -eq 1)
    Check 'system-wide (route-less) agency alert never leaks onto a route' (@($m15.alerts + $m1.alerts | Where-Object { $_.message -like '*System-wide*' }).Count -eq 0)

    $again = Transit 'NYC' 'M15'
    Check 'second request within 30 s is CACHED' ($again.dataSource -eq 'CACHED')
    $m99 = Transit 'NYC' 'M99'
    Check 'unknown route M99 -> MOCK fallback, offline' ($m99.dataSource -eq 'MOCK' -and $m99.offline -eq $true -and $m99.warning -like '*Mock mode*')

    Section 'Other cities (bus)'
    $c22 = Transit 'CHICAGO' '22'
    Check 'CHICAGO 22 -> 2 vehicles, 0 alerts' (@($c22.vehicles).Count -eq 2 -and @($c22.alerts).Count -eq 0)
    $c36 = Transit 'CHICAGO' '36'
    Check 'CHICAGO 36 -> DELAY + DISRUPTION' ((Types $c36) -eq 'DELAY,DISRUPTION') (Types $c36)

    Section 'NYC subway (MTA protobuf path)'
    $l = Transit 'NYC' 'L' 'SUBWAY'
    Check 'L -> 2 trains, online' (@($l.vehicles).Count -eq 2 -and $l.offline -eq $false -and ($l.dataSource -in 'LIVE', 'CACHED'))
    Check 'L trains have headsign labels in both directions' ((@($l.vehicles | Where-Object { $_.vehicleId -like '*8 Av*' }).Count -eq 1) -and (@($l.vehicles | Where-Object { $_.vehicleId -like '*Canarsie*' }).Count -eq 1))
    Check 'L stop names resolved from stop IDs with direction tag' ((@($l.vehicles | Where-Object { $_.nextStop -like '*Bedford Av*`[N`]' }).Count -eq 1))
    Check 'L trains on time, map coordinates resolved' ((@($l.vehicles | Where-Object { $_.delayMinutes -eq 0 -and $_.lat -ne 0 -and $_.nextStopLat -ne 0 }).Count -eq 2))
    Check 'L -> only the agency "every 10 minutes" alert' ((Types $l) -eq 'DISRUPTION' -and $l.alerts[0].message -like '*every 10 minutes*')

    $one = Transit 'NYC' '1' 'SUBWAY'
    Check '1 -> 3 trains incl. one 12 min late and disrupted' (@($one.vehicles).Count -eq 3 -and @($one.vehicles | Where-Object { $_.delayMinutes -eq 12 -and $_.disrupted }).Count -eq 1)
    Check '1 -> DISRUPTION only (12 min is below the 15 min DELAY threshold)' ((Types $one) -eq 'DISRUPTION') (Types $one)
    $seven = Transit 'NYC' '7' 'SUBWAY'
    Check '7 -> DELAY + DISRUPTION (20 min late train)' ((Types $seven) -eq 'DELAY,DISRUPTION' -and @($seven.vehicles | Where-Object { $_.delayMinutes -eq 20 }).Count -eq 1) (Types $seven)
    $a = Transit 'NYC' 'A' 'SUBWAY'
    Check 'A -> one 6 min late train, DISRUPTION only' (@($a.vehicles).Count -eq 1 -and $a.vehicles[0].delayMinutes -eq 6 -and (Types $a) -eq 'DISRUPTION')
    $n = Transit 'NYC' 'N' 'SUBWAY'
    Check 'N -> one on-time train, 0 alerts' (@($n.vehicles).Count -eq 1 -and @($n.alerts).Count -eq 0)
    $c = Transit 'NYC' 'C' 'SUBWAY'
    Check 'C (feed has no C trains) -> MOCK fallback' ($c.dataSource -eq 'MOCK' -and $c.offline -eq $true)

    Section 'Sub-resources: vehicles / alerts'
    $veh = ApiArray '/api/v1/transit/B63/vehicles?city=NYC&mode=BUS'
    Check 'GET /transit/B63/vehicles returns 2 vehicles' ($veh.Count -eq 2)
    $al = ApiArray '/api/v1/transit/B63/alerts?city=NYC&mode=BUS'
    Check 'GET /transit/B63/alerts returns 4 alerts' ($al.Count -eq 4)
}

# ───────────────────────────── stop search ─────────────────────────────
Section 'Stop search (autocomplete for the planner)'
$s = ApiArray '/api/v1/stops/search?q=times%20sq&limit=10'
Check 'q="times sq" finds Times Sq stations' ($s.Count -ge 3 -and @($s | Where-Object { $_.name -like 'Times Sq*' }).Count -ge 3)
Check 'result has stopId, name, lat, lon' ($null -ne $s[0].stopId -and $null -ne $s[0].name -and $s[0].lat -ne 0)
Check 'limit is respected' ((ApiArray '/api/v1/stops/search?q=st&limit=3').Count -le 3)
Check 'query shorter than 2 chars -> empty' ((ApiArray '/api/v1/stops/search?q=a').Count -eq 0)
Check 'bus stops are searchable' ((ApiArray '/api/v1/stops/search?q=1%20AV%2FE%2014').Count -ge 1)
Check 'no match -> empty' ((ApiArray '/api/v1/stops/search?q=zzzzqqq').Count -eq 0)

# ───────────────────────────── route planner (static GTFS) ─────────────────────────────
Section 'Route planner - subway (deterministic MTA GTFS)'
$p = Plan '127' '725'
Check '127 -> 725 (Times Sq 1/2/3 to 7): transfers found' ($p.Count -ge 1 -and @($p | Where-Object { $_.type -ne 'TRANSFER' }).Count -eq 0)
Check '  ...using the official 3 min walk, not a long ride' ($p[0].travelMinutes -le 5) "got $($p[0].travelMinutes)"
Check '  ...includes a 7 option' (@($p | Where-Object { $_.routeId -like '* 7' -or $_.routeId -like '* 7X' }).Count -ge 1)

$p = Plan '101' '142'
Check '101 -> 142 (1 train end to end): exactly one DIRECT option' ($p.Count -eq 1 -and $p[0].type -eq 'DIRECT' -and $p[0].routeId -eq '1')
Check '  ...uses schedule time (58 min), not the geographic guess (77)' ($p[0].travelMinutes -ge 50 -and $p[0].travelMinutes -le 65) "got $($p[0].travelMinutes)"
$pp = Plan '101S' '142N'
Check 'platform-suffixed IDs (101S -> 142N) give the same time' ($pp.Count -eq 1 -and $pp[0].travelMinutes -eq $p[0].travelMinutes)

$p = Plan 'L03' '127'
Check 'L03 -> 127: best option is a short transfer, no detours' ($p.Count -ge 1 -and $p[0].type -eq 'TRANSFER' -and $p[0].travelMinutes -le 20 -and @($p | Where-Object { $_.travelMinutes -gt 45 }).Count -eq 0)
$p = Plan 'L03' 'R16'
Check 'L03 -> R16 (Union Sq to Times Sq N/Q/R/W): L then N/Q/R/W' ($p.Count -ge 1 -and $p[0].routeId -like 'L * *' -and $p[0].travelMinutes -le 12)
$p = Plan '701' 'D43'
Check '701 -> D43 (Flushing to Coney Island): 7 + express variants labelled SUBWAY' ($p.Count -ge 1 -and @($p | Where-Object { $_.mode -like '*BUS*' }).Count -eq 0)
Check '  ...one option per route pair, sorted by score' ((@($p | ForEach-Object { $_.routeId } | Select-Object -Unique).Count -eq $p.Count) -and (($p | ForEach-Object { $_.score }) -join ',' -eq (($p | ForEach-Object { $_.score } | Sort-Object { [int]$_ }) -join ',')))
Check 'same station (127 -> 127N) -> no options' ((Plan '127' '127N').Count -eq 0)
Check 'unknown stop -> no options' ((Plan 'ZZZ' '142').Count -eq 0)

if ($Mode -eq 'Live') {
    Section 'Route planner - bus stops & live data (needs the bus requests above to have run)'
    $p = Plan '401686' '401689'
    Check 'M15 stops 401686 -> 401689: DIRECT M15, mode BUS' ($p.Count -eq 1 -and $p[0].type -eq 'DIRECT' -and $p[0].routeId -eq 'M15' -and $p[0].mode -eq 'BUS')
    Check '  ...carries M15 live delay (max 4 min)' ($p[0].liveDelayMinutes -eq 4)
    $p = Plan '401687' 'L03'
    Check 'M15 bus stop -> L03 subway: BUS -> SUBWAY transfer' ($p.Count -ge 1 -and $p[0].routeId -like 'M15 * L' -and $p[0].mode -like 'BUS * SUBWAY')
    $p = Plan 'L03' '401689'
    Check 'L03 subway -> M15 bus stop: SUBWAY -> BUS transfer' ($p.Count -ge 1 -and $p[0].routeId -like 'L * M15' -and $p[0].mode -like 'SUBWAY * BUS')
    $p = Plan '308209' '308214'
    Check 'B63 stops: live delay 18 min + disrupted feed into the score' ($p.Count -eq 1 -and $p[0].liveDelayMinutes -eq 18 -and $p[0].disrupted -eq $true -and $p[0].score -eq ($p[0].travelMinutes + 18 + 10))
    # Regression: the old prefix lookup gave subway "B" the delay/disruption of bus "B63"
    $p = Plan 'D14' 'D15'
    $subwayB = @($p | Where-Object { $_.routeId -eq 'B' })[0]
    Check 'subway B (D14 -> D15) is NOT polluted by late bus B63: delay 0, not disrupted' ($null -ne $subwayB -and $subwayB.liveDelayMinutes -eq 0 -and $subwayB.disrupted -eq $false)
}

Section 'Legacy route endpoints'
$rp = Api '/api/v1/routes/plan?city=NYC&from=A&to=B'
Check 'GET /routes/plan returns primaryRoute with stops + alternatives' ($null -ne $rp.primaryRoute -and @($rp.primaryRoute.stops).Count -ge 2 -and @($rp.alternatives).Count -ge 1)
$alt = Api '/api/v1/routes/L/alternatives?city=NYC'
Check 'GET /routes/{id}/alternatives returns estimatedMinutes' ($alt.estimatedMinutes -gt 0)

# ───────────────────────────── graceful degradation ─────────────────────────────
if ($Mode -eq 'Live' -and -not $SkipDegradation) {
    Section 'Graceful degradation (simulated MTA + Transit.land outage, ~35-70 s)'
    Invoke-RestMethod "$Mock/__control?mta=down&transitland=down" | Out-Null
    # Let the 30 s fresh-cache TTL expire, and (start-e2e sets max-age 30 s) the bus snapshot age out
    Start-Sleep -Seconds 32

    $stale = Transit 'NYC' 'L' 'SUBWAY'
    Check 'subway outage + stale cache -> STALE with warning' ($stale.dataSource -eq 'STALE' -and $stale.warning -like '*outdated*' -and @($stale.vehicles).Count -eq 2)
    $never = Transit 'NYC' 'G' 'SUBWAY'
    Check 'subway outage + nothing cached -> MOCK, offline' ($never.dataSource -eq 'MOCK' -and $never.offline -eq $true)

    # Regression: the bus index keeps its last snapshot; it must NOT be served as LIVE
    $busStale = Transit 'NYC' 'M15'
    Check 'bus outage + stale cache -> STALE, not LIVE' ($busStale.dataSource -eq 'STALE' -and $busStale.warning -like '*outdated*' -and @($busStale.vehicles).Count -eq 4) "got $($busStale.dataSource)"
    $busNever = Transit 'NYC' 'M14'
    Check 'bus outage + nothing cached -> MOCK, offline (old snapshot not shown as LIVE)' ($busNever.dataSource -eq 'MOCK' -and $busNever.offline -eq $true) "got $($busNever.dataSource)"

    Invoke-RestMethod "$Mock/__control?mta=up&transitland=up" | Out-Null
    $back = Transit 'NYC' 'L' 'SUBWAY'
    Check 'subway recovery -> LIVE again' ($back.dataSource -eq 'LIVE' -and @($back.vehicles).Count -eq 2)

    # The Transit.land circuit breaker opened during the outage; it allows a probe after 30 s
    $busBack = $null
    for ($i = 0; $i -lt 25; $i++) {
        $busBack = Transit 'NYC' 'M15'
        if ($busBack.dataSource -in 'LIVE', 'CACHED') { break }
        Start-Sleep -Seconds 2
    }
    Check 'bus recovery -> LIVE again once the circuit breaker lets a probe through' ($busBack.dataSource -in 'LIVE', 'CACHED' -and @($busBack.vehicles).Count -eq 4) "got $($busBack.dataSource) after ~$($i*2)s"
    $cb = (Invoke-RestMethod "$Base/actuator/circuitbreakers" -TimeoutSec 10).circuitBreakers.transitLand
    Check 'transitLand circuit breaker is registered and CLOSED again' ($cb.state -eq 'CLOSED') "state=$($cb.state)"
}

# ───────────────────────────── summary ─────────────────────────────
Write-Host ''
if ($script:Failures.Count -eq 0) {
    Write-Host "ALL $($script:Pass) CHECKS PASSED" -ForegroundColor Green
    exit 0
}
Write-Host "$($script:Pass) passed, $($script:Failures.Count) FAILED:" -ForegroundColor Red
$script:Failures | ForEach-Object { Write-Host "  - $_" -ForegroundColor Red }
exit 1
