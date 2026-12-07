# End-to-end test data

Deterministic data and scripts to validate the whole site: **browser → BFF → upstream feeds**, with no internet access and no API keys.

```
test-data/
├── mock-feed-server/
│   ├── scenarios.json     ← the test data (edit this to add/change scenarios)
│   └── server.js          ← fake Transit.land (JSON) + fake MTA (protobuf) server, no npm deps
└── scripts/
    ├── start-e2e.ps1      ← starts mock server + backend (+ optional frontend)
    ├── verify-e2e.ps1     ← 72 automated API checks (39 in Mock mode)
    └── stop-e2e.ps1
```

## Why it is reliable

* **Live data is generated relative to "now".** Timestamps and arrival times are rendered per request, so "2 minutes away" stays true forever.
* **The subway path is real.** The server emits genuine GTFS-Realtime **protobuf**, so `MtaApiClient` and `GtfsRealtimeParser` run unmodified.
* **Planner data is the bundled MTA GTFS** (stops, trips, stop_times, transfers), which never changes.
* **You can break it on purpose.** `GET http://localhost:9099/__control?mta=down` simulates an outage.

## Quick start

```powershell
# 1. build the backend once (the scripts use the jar)
cd backend/transport-tracker-bff ; mvn -DskipTests package ; cd ../..

# 2. start the stack  (-Frontend also starts http://localhost:3000)
.\test-data\scripts\start-e2e.ps1 -Mode Live -Frontend

# 3. run the automated checks (~40 s, includes a 32 s outage test; add -SkipDegradation to skip it)
.\test-data\scripts\verify-e2e.ps1 -Mode Live

# 4. clean up
.\test-data\scripts\stop-e2e.ps1
```

`-Mode Mock` starts the backend with `DATA_SOURCE_MODE=MOCK` (built-in sample data, no feed server) and `verify-e2e.ps1 -Mode Mock` runs the matching subset.

> Needs Node 18+ and Java 17. The first request after start is `LIVE`; repeating it within 30 s is `CACHED`.

---

## Scenario catalogue

### NYC buses — Dashboard → *Bus* → city **NYC**

| Route | What it demonstrates | Vehicles | Alerts you should see |
|-------|----------------------|:--------:|-----------------------|
| **M15** | Healthy route. Small delays (0/2/4 min), one bus `FEW_SEATS` → MEDIUM. A GPS-less bus at 0,0 is **ignored**. | 4 | **none** (banner hidden) |
| **B63** | Problem route: one bus **18 min late + stopped + full**, one on time. | 2 | 4: `DELAY`, `DISRUPTION`, `CROWDING`, plus agency detour (`DISRUPTION`) |
| **Q58** | Crowding only (`STANDING_ROOM_ONLY`). | 2 | 1: `CROWDING` |
| **Bx12** | Disrupted but **below** the 15 min DELAY threshold (7 min, stopped) + agency alert. | 1 | 2: `DISRUPTION` ×2, no `DELAY` |
| **M1** | Healthy bus; agency "stop relocated" notice only. | 1 | 1: `DISRUPTION` (agency) |
| **M99** | Unknown route → empty feed → falls through to **MOCK** fallback. | 3 (`MOCK-V00x`) | 1 mock alert, "Offline" badge, warning banner |

Exact fields worth checking: M15-002 → `~2 min late`, MEDIUM, next stop `1 AV/E 14 ST`; B63-001 → `~18 min late`, disrupted, HIGH; M15-004 is 150 s old → ETA reads `(~2 min ago)`.

### NYC subway — Dashboard → *Subway* → city **NYC**

| Line | Trains | Alerts |
|------|--------|--------|
| **L** | 2, both on time: `L → 8 Av` (next stop Bedford Av [N]) and `L → Canarsie-Rockaway Pkwy` | 1 agency ("every 10 minutes") |
| **1** | 3: on time ↑, on time ↓, and one **12 min late** (disrupted, under the DELAY threshold) | 1 `DISRUPTION` |
| **7** | 2: one **20 min late** (`+20 delay`), one on time | `DELAY` + `DISRUPTION` |
| **A** | 1 train **6 min late** (disrupted) | 1 `DISRUPTION` |
| **N** | 1, on time | none |
| **C** | Feed contains no C trains → **MOCK** fallback | 1 mock alert |

### Other cities — Dashboard → *Bus*
| City / Route | Expected |
|--------------|----------|
| CHICAGO **22** | 2 buses, no alerts |
| CHICAGO **36** | 1 bus, 20 min late + stopped → `DELAY` + `DISRUPTION` |

### Route Planner (page **Routes**) — deterministic subway data

Type the name in the box, pick the suggestion. The IDs below are what the API receives.

| From → To | IDs | Expected |
|-----------|-----|----------|
| Times Sq-42 St (1/2/3) → Times Sq-42 St (7) | `127` → `725` | 5 transfer options, **3 min** each (official walking transfer): 1→7, 1→7X, 2→7, 2→7X, 3→7 |
| Van Cortlandt Park-242 St → South Ferry | `101` → `142` | 1 **Direct** option, line 1, **≈58 min** (schedule time; was 77 before the fix) |
| 14 St-Union Sq (L) → Times Sq-42 St (1/2/3) | `L03` → `127` | L→1 / L→2 ≈14 min via **6 Av**, L→3 ≈16 min; nothing over 45 min |
| 14 St-Union Sq (L) → Times Sq-42 St (N/Q/R/W) | `L03` → `R16` | L→N / L→Q / L→R ≈**8 min** via 14 St-Union Sq, L→W ≈10 |
| Flushing-Main St → Coney Island-Stillwell Av | `701` → `D43` | 5 options, 7/7X → FX/Q/F…, all labelled **Subway** (no "Bus") |
| D14 → D15 (7 Av → next B/D stop) | `D14` → `D15` | Direct **B** and **D** with **no delay/disruption** even while bus B63 is 18 min late |
| any stop → itself (`127` → `127N`) | | "No routes found" |
| unknown ID | `ZZZ` → `142` | "No routes found" |

**Bus stops and live data** (works only after the bus routes were requested at least once, because bus stops are learned from live vehicles):

| From → To | IDs | Expected |
|-----------|-----|----------|
| 1 AV/E 11 ST → 1 AV/E 20 ST | `401686` → `401689` | Direct **M15** (Bus), ≈3 min, live delay **+4 min** |
| 1 AV/E 14 ST (bus) → 14 St-Union Sq | `401687` → `L03` | **Bus → Subway** transfer, M15 → L, ≈5 min |
| 14 St-Union Sq → 1 AV/E 20 ST (bus) | `L03` → `401689` | **Subway → Bus** transfer, L → M15, ≈7 min |
| 5 AV/UNION ST → 5 AV/UNION ST | `308209` → `308214` | Direct **B63**, `+18 min delay`, **Disrupted** badge, score = travel + 18 + 10 |

### Stop search

| Query | Expected |
|-------|----------|
| `times sq` | several stations named *Times Sq…* (IDs `127`, `127N`, `127S`, `725`, `R16`, `902`…) |
| `a` (1 char) | empty list |
| `1 AV/E 14` | the M15 bus stop `401687` |
| `zzzzqqq` | empty list |

### Error handling

| Request | Expected |
|---------|----------|
| `/api/v1/transit?city=NYC` (no route) | **400** |
| `/api/v1/transit?city=NYC&route=` (blank) | **400**, detail names `route` |
| `/api/v1/transit?city=NYC&route=L&mode=PLANE` | **400**, detail names `mode` |
| `Origin: http://evil.example` | **403** |
| `Origin: http://localhost:3000` | allowed, `Access-Control-Allow-Origin` echoed |
| header `X-Trace-Id: abc` | echoed on the response; generated when absent |

### Graceful degradation (automated in `verify-e2e.ps1`, or by hand)

```powershell
Invoke-RestMethod "http://localhost:9099/__control?mta=down"   # simulate outage
# wait > 30 s so the fresh cache expires, then in the UI pick Subway → L and press Refresh
```

| Step | Badge in the UI |
|------|-----------------|
| L requested earlier, outage on, cache older than 30 s | **⚠ STALE** + "Data may be outdated – live feed unavailable" |
| Line **G** (never requested) during the outage | **○ OFFLINE** (mock data) |
| `…/__control?mta=up`, refresh | **● LIVE** again, then **◎ CACHED** within 30 s |

Subway is used for this demo on purpose: bus data is held in an in-memory index that keeps serving the last good snapshot.

---

## Manual UI walkthrough (http://localhost:3000)

| # | Page | Steps | Expect |
|---|------|-------|--------|
| 1 | Dashboard | Bus → NYC → click **M15** | badge `● LIVE`, "Vehicles 4", list + map with 4 markers, no alert banner |
| 2 | Dashboard | click a vehicle card | map flies to it, next-stop pin appears, popup shows next stop / ETA / delay / capacity |
| 3 | Dashboard | click **B63** | red "Service Alerts 4" bar; expand it → DELAY, DISRUPTION, CROWDING, agency detour, severity chips |
| 4 | Dashboard | click **↺ Refresh** immediately | badge switches to `◎ CACHED` |
| 5 | Dashboard | type `M99`, Track | `○ OFFLINE` badge and mock-mode warning |
| 6 | Dashboard | Subway → **7** | train list with `+20 delay`, timeline view below the map, DELAY alert |
| 7 | Notifications | after steps 1–6 | alerts from the searches are listed (capped at 20); mark read / clear |
| 8 | Dashboard | **⏸ Go Offline** | auto-refresh stops; **↺ Switch to Live** resumes it |
| 9 | Routes | From `times sq`, To `times sq` (pick the `725` entry) | transfer cards, "Best" tag on the first, dashed route line on the map after clicking a card |
| 10 | Routes | swap button | origin/destination swap and results clear |
| 11 | any | open `/does-not-exist` | Not-found page |
| 12 | Dashboard | stop the backend, press Refresh | red error bar with **Retry** |

The map tiles come from OpenStreetMap, so the browser needs internet for the background map (the data does not).

## Editing the data

Add a bus by copying a route block in `scenarios.json` (`transitLand → f-mta~nyc~rt~bustime → routes`). Use real stop IDs from `backend/transport-tracker-bff/src/main/resources/gtfs-static/` so names resolve. Add a train under `mta.trips` with stop IDs and `offsetSeconds` (negative = already passed). `delaySeconds` must be ≥ 0. Restart the mock server (or the stack) to reload.

Buses you add are also registered with the route planner, so their stop IDs become plannable.

## Known limits of this data set

* Delay/disruption for **subway** lines in the planner is always 0: the only live vehicle index comes from the bus feed. Bus routes do get live delay.
* Bus stops are only plannable after their route has been fetched once (bus static GTFS has stops but no route-to-stop mapping).
* Notifications are appended on every auto-refresh (every 30 s), so the same alert can appear repeatedly; the list is capped at 20.
