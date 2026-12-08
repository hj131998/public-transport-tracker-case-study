# Public Transport Tracker

Real-time public transport tracker for New York City (subway and bus) and seven other US cities (bus). A React single-page app talks to one Spring Boot **Backend-for-Frontend (BFF)** service that fetches live GTFS-Realtime data from the **MTA** and **Transit.land**, generates service alerts, plans routes between stops on the official MTA timetable, and keeps answering when the upstream APIs fail.

**Graded option: A, Resilience and Offline Mode** (in-memory cache with TTL, stale data on upstream failure, explicit degradation strategy). See [Design decisions](#design-decisions).

---

## Contents

1. [Features](#features)
2. [Quick start](#quick-start)
3. [Architecture](#architecture)
4. [Design decisions](#design-decisions)
5. [Resilience and offline mode](#resilience-and-offline-mode)
6. [Alerts](#alerts)
7. [Route planning](#route-planning)
8. [Sequence diagrams](#sequence-diagrams)
9. [Design patterns](#design-patterns)
10. [API](#api)
11. [Configuration](#configuration)
12. [Observability](#observability)
13. [Testing](#testing)
14. [Build, CI/CD and deployment](#build-cicd-and-deployment)
15. [Project structure](#project-structure)
16. [Known limitations and next steps](#known-limitations-and-next-steps)
17. [Tech stack](#tech-stack)

---

## Features

| Requirement | Implementation |
|-------------|----------------|
| City / route as input | `GET /api/v1/transit?city=NYC&route=L&mode=SUBWAY`; search panel in the UI |
| Real-time vehicle positions | Bus: GPS positions from Transit.land. Subway: MTA publishes no GPS, so each train is placed at the station it last passed, derived from its trip updates |
| Arrival predictions / ETAs | Subway: minutes to the next station from the MTA trip updates. Bus: delay and status text (`~4 min late`, `En route to next stop (live)`) |
| Disruptions and alerts | Rule-based alerts from vehicle data plus agency alerts from the Transit.land alerts feed |
| Route planning and alternatives | Stop-to-stop planner on the bundled MTA GTFS timetable: direct and one-transfer options, ranked, top 5 (`/api/v1/planner/plan`, Routes page) |
| Crowding / capacity | GTFS-Realtime occupancy status mapped to LOW / MEDIUM / HIGH |
| Graceful API failure | LIVE → CACHED → STALE → MOCK fallback chain, circuit breakers, retries |
| Conditional alerts | The four required messages, see [Alerts](#alerts) |
| Browser or Postman | React app, Swagger UI, Postman collections in `backend/postman/` |
| Offline mode with toggles | UI toggle pauses auto-refresh; server data-source mode `LIVE`, `CACHED`, `STALE`, `MOCK` |
| Cached / mock results when the API is unavailable | In-memory cache (30 s fresh, 5 min stale) and deterministic mock data |
| No third-party libraries for core logic, no DB | Cache, fallback chain, alert rules, ETA logic and route planner are hand-written; all data is in memory |
| Notifications | Alerts become in-app notifications (latest 20), Notifications page |

Additional: eight bus cities, stop-name autocomplete over about 12,900 stops, subway timeline view, structured JSON logging with end-to-end trace id, Prometheus metrics, deterministic end-to-end test kit with a mock feed server, multi-environment configuration, GitHub Actions deployment to Azure.

---

## Quick start

Prerequisites: **Java 17**, **Maven 3.9+**, **Node.js 20+**. Docker is optional.

### 1. Without internet: backend in MOCK mode + frontend

```bash
# terminal 1: backend (http://localhost:8080)
cd backend/transport-tracker-bff
DATA_SOURCE_MODE=MOCK mvn spring-boot:run          # PowerShell: $env:DATA_SOURCE_MODE='MOCK'; mvn spring-boot:run

# terminal 2: frontend (http://localhost:3000, proxies /api to :8080)
cd frontend
npm ci
npm run dev
```

Route planning and stop search work in this mode too: they use the bundled MTA timetable, not live data.

### 2. Live data

Same as above without `DATA_SOURCE_MODE` (defaults to `LIVE`). Needs internet. The MTA subway feeds need no key; a development Transit.land key is set as the default in `application.yml`; set `TRANSIT_LAND_API_KEY` to use your own.

### 3. Docker Compose (whole stack)

```bash
cd backend
docker compose up --build
```

| URL | Service |
|-----|---------|
| http://localhost:3000 | Frontend (nginx, proxies `/api` to the backend) |
| http://localhost:8080/swagger-ui.html | Backend API docs |
| http://localhost | Reverse proxy in front of both |

### 4. Full simulation with failures (recommended for review)

`test-data/` contains a mock feed server that imitates both upstream APIs (Transit.land JSON and MTA **protobuf**), with scripted scenarios: on-time and late trains, crowded buses, disruptions, agency alerts, and a switch to simulate outages. Needs Node.js and a built jar (`mvn -DskipTests package`).

```powershell
.\test-data\scripts\start-e2e.ps1 -Mode Live -Frontend   # mock feeds + backend (LIVE) + frontend
.\test-data\scripts\verify-e2e.ps1 -Mode Live            # 76 automated API checks, incl. outage and recovery
.\test-data\scripts\verify-route-planning.ps1            # 67 route-planning checks
.\test-data\scripts\stop-e2e.ps1
```

Things to try in the UI with that data: Dashboard → Bus → **B63** (all alert types), Subway → **7** (20 min late train), Routes → `times sq` to `times sq` (pick the 7 station). [`test-data/README.md`](test-data/README.md) lists every scenario and the expected result.

---

## Architecture

```mermaid
flowchart LR
    subgraph Browser
        UI["React SPA<br/>Context + useReducer<br/>30 s polling, Leaflet map"]
    end
    subgraph BFF["Spring Boot BFF :8080"]
        C["Controllers<br/>Transit, Planner, Stops, Health"]
        AG["TransitAggregatorService<br/>alerts + HATEOAS links"]
        DS["TransitDataService<br/>LIVE → STALE → MOCK"]
        CA["InMemoryCacheService<br/>TTL 30 s / stale 300 s / LRU"]
        MTA["MtaApiClient<br/>+ GtfsRealtimeParser"]
        TL["TransitLandFeedFetcher<br/>background, every 60 s"]
        PL["RoutePlannerEngine<br/>+ RouteStopIndex"]
        GT[("Static GTFS<br/>in memory")]
        MK["MockDataProvider"]
    end
    UI -- "/api/v1 (JSON)" --> C
    C --> AG --> DS
    C --> PL
    DS --> CA
    DS --> MTA
    DS --> TL
    DS --> MK
    PL --> GT
    PL --> TL
    MTA -- "protobuf, on cache miss" --> M[("MTA GTFS-RT")]
    TL -- "JSON, scheduled" --> T[("Transit.land")]
```

The two data sources are handled differently on purpose:

| | Bus (Transit.land) | Subway (MTA) |
|--|--|--|
| When fetched | In the background every 60 s (NYC; other cities on first request), whole city at once | On request, on a cache miss, one feed per line group |
| Format | GTFS-Realtime as JSON | GTFS-Realtime protobuf |
| Position | GPS | Last station passed, from trip updates |
| Delay | Trip-update delay joined to the vehicle by trip id | Delay on the next stop's arrival |
| Cost of one user request | In-memory lookup, no network call | At most one upstream call per route per 30 s |

Why: bus data covers hundreds of vehicles per city in one download, so fetching it once per minute and indexing it by route means 1,000 users cost the same upstream traffic as one. Subway feeds are split by line group and are small, so fetching on demand behind the cache is simpler.

**Request layering:** controller → aggregator → data service → cache / clients → external APIs. Configuration, error handling (`GlobalExceptionHandler`) and request logging (`RequestLoggingFilter`) are separate cross-cutting components.

### Main data structures and why

| Where | Structure | Why this one |
|-------|-----------|--------------|
| Cache | `LinkedHashMap` in access order + `ReentrantReadWriteLock` | Built-in LRU ordering (`removeEldestEntry`) with no library. Access order makes `get` a write, so reads take the write lock |
| Bus vehicle index | `ConcurrentHashMap<city, Map<route, List<VehiclePosition>>>` | Written by the scheduler thread, read by request threads; per-route lookup in constant time; a new snapshot replaces the old one in one `put` |
| Stop names / coordinates | `HashMap<stopId, String>`, `HashMap<stopId, double[]>` | Built once at startup, read-only afterwards; `double[]` is lighter than an object per stop |
| Route ↔ stop index | `Map<route, List<stop>>` and `Map<stop, Set<route>>` | Inverted index in both directions: "routes at this stop" and "stops on this route" are both direct lookups |
| Timetables | `Map<route, List<TripTimetable(stops, cumulative seconds)>>` | One representative trip per distinct stop pattern; any stop pair's ride time is one subtraction |
| Official transfers | `Map<station, Map<station, seconds>>`, returned as a sorted set | Constant-time lookup; sorted so tied results are identical on every run |
| Immutable models | Lombok `@Value @Builder`, Java records | Safe to share between threads and to cache |

---

## Design decisions

### Why Option A (resilience) and not B or C

The brief asks for exactly one of three options.

* **A, chosen.** A real-time tracker that depends on free third-party feeds fails visibly whenever an upstream API is slow, rate-limited or down. Availability under upstream failure is the risk that matters most to the user, so the core of the design is the fallback chain, the cache and the circuit breakers, and the UI always shows where the data came from.
* **B, Observability: not the graded option.** It does not change what the user sees during an outage. The basics are still in place because the service needs them to be operable: structured JSON logs with a trace id, health and readiness endpoints, Prometheus metrics. SLOs are not formalised.
* **C, Data reasoning: not the graded option.** A trustworthy ETA and routing model needs data the free feeds do not provide (MTA subway has no GPS; there is no bus timetable bundled) and a time-dependent routing algorithm, which is a much larger piece of work. The parts the product needed are implemented: subway ETAs from trip updates, delay handling, and the route planner described below, with its limits stated openly.

### Other decisions

| Decision | Reason | Trade-off |
|----------|--------|-----------|
| One BFF service instead of several microservices | The brief asks for one microservice; one deployable keeps latency and operations simple | Scaling out needs shared state (see limitations) |
| In-memory cache and indexes, no database | Brief says no DB; data is small and short-lived | State is lost on restart and not shared between instances |
| Static GTFS bundled and loaded at startup | Route planning and stop names work offline and answer in milliseconds | About 8 s startup and 100 MB heap; data must be refreshed by replacing the files |
| Background ingestion for bus | Upstream cost independent of user count; requests never wait for Transit.land when data is fresh | Up to 60–90 s old by design |
| Data source shown in every response (`dataSource`, `offline`, `warning`) | The user can tell live data from fallback data | Clients must handle four states |
| Server-side data-source mode (`DATA_SOURCE_MODE`) | Every degradation level can be reproduced on demand for demos and tests | It is a server setting, not per user |

---

## Resilience and offline mode

### Fallback chain (`TransitDataService`)

```mermaid
flowchart TD
    R["Request (city, route, mode)"] --> F{"Fresh cache<br/>&lt; 30 s?"}
    F -- yes --> CACHED["CACHED"]
    F -- no --> U["Call upstream<br/>BUS: Transit.land index · SUBWAY: MTA"]
    U -- "vehicles returned" --> LIVE["LIVE (and cache it)"]
    U -- "error, empty, breaker open,<br/>or bus data not fresh" --> S{"Stale cache<br/>&lt; 5 min?"}
    S -- yes --> STALE["STALE + warning"]
    S -- no --> MOCK["MOCK, offline = true"]
```

| Mechanism | Setting |
|-----------|---------|
| Fresh cache TTL | 30 s |
| Stale cache TTL | 300 s; expired entries evicted every 300 s |
| Cache size | 1,000 entries, least recently used evicted first |
| MTA circuit breaker `transitApi` | Window 10 calls, opens at 50 % failures, stays open 30 s, 2 trial calls |
| MTA retry | 3 attempts, 500 ms apart, on I/O and connection errors |
| Transit.land circuit breaker `transitLand` | Window 10, judged after 6 calls (2 fetch cycles), 50 %, 30 s open, 3 trial calls (one fetch cycle) |
| Bus data freshness | Fresh for 90 s after the last **successful** fetch; older data is never served as LIVE |
| Timeouts | MTA 10 s; Transit.land 60 s (large city feeds) |

### Data-source modes (`DATA_SOURCE_MODE`)

| Mode | Behaviour |
|------|-----------|
| `LIVE` (default) | Full chain above |
| `CACHED` | Fresh cache only, otherwise mock |
| `STALE` | Stale cache only, otherwise mock (to test degradation) |
| `MOCK` | Always mock data, no upstream calls |

---

## Alerts

`AlertService` evaluates the vehicles of the requested route. Agency alerts from the Transit.land alerts feed are added to the same list.

| Condition | Type / severity | Message |
|-----------|-----------------|---------|
| Any vehicle delayed **more than 15 min** | DELAY / HIGH | Significant delays - Plan accordingly |
| Any vehicle disrupted | DISRUPTION / HIGH | Service alert - Check alternative routes |
| Any vehicle with HIGH crowding | CROWDING / MEDIUM | Vehicle at capacity - Consider next service |
| Weather impact flag set | WEATHER / MEDIUM | Weather impact on schedule |
| Agency service alert for the route | DISRUPTION / MEDIUM | The agency's own text |

* **Disrupted**: a bus or train stopped at a station with more than 5 minutes of delay (subway trip updates: more than 5 minutes of delay).
* **Crowding** from GTFS-Realtime occupancy: FULL, STANDING_ROOM_ONLY, CRUSHED_STANDING_ROOM_ONLY → HIGH; FEW_SEATS_AVAILABLE → MEDIUM; otherwise LOW.
* In offline (MOCK) responses a single mock alert explains that sample data is shown.

---

## Route planning

`GET /api/v1/planner/plan?fromStopId=L03&toStopId=127` (Routes page). Stop ids come from the stop search (`/api/v1/stops/search?q=union`).

**Data loaded at startup** from `src/main/resources/gtfs-static/`: 1,488 subway stop rows, 11,425 bus stops, 20,309 trips, 563,533 stop-time rows (streamed, never held whole), 613 official walking transfers. Result: 29 subway routes, 1,485 indexed stop ids, one timetable per distinct stop pattern.

**Algorithm**

1. **Direct options**: routes serving both stops (intersection of the two route sets). Ride time from the timetable: departure offset at the destination minus offset at the origin, shortest over the route's stop patterns, in either direction. MTA platform ids (`127N`, `127S`) and the station id (`127`) are interchangeable.
2. **One-transfer options** (when there are fewer than 3 direct ones): for each route at the origin, every stop on it is a candidate transfer point unless it is a big detour (`origin→stop→destination` longer than 1.6× the straight line, or straight line + 1 km). From that stop the rider can reach the same stop, its official transfers (`transfers.txt`, with their minimum transfer time) or up to 10 stations within 300 m, nearest first. Any route there that reaches the destination gives an option `ride + walk + ride`. Only the fastest transfer point per pair of routes is kept.
3. **Score and rank**: `score = minutes + 5 × transfers + live delay + 10 if disrupted`; lowest first, ties broken by route id, top 5.
4. **Fallbacks**: no timetable entry → straight-line estimate at about 18 km/h; no official transfer time → 3 minutes walk.

**Buses**: no bus timetable is bundled, so bus routes and their stops are registered from the live vehicle feed as buses are seen; bus ride times use the straight-line estimate. Bus ↔ subway transfers work through the 300 m rule. Live delay and disruption are looked up by **exact** route id.

**Examples (from `test-data/route-planning/cases.json`)**

| From → To | Result |
|-----------|--------|
| Times Sq 1/2/3 (`127`) → Times Sq 7 (`725`) | Walking transfer, 3 min (official transfer time) |
| Van Cortlandt Park (`101`) → South Ferry (`142`) | 1 train direct, 58 min |
| Union Sq L (`L03`) → Times Sq 1/2/3 (`127`) | L then 2 or 3, transfer at 6 Av, about 9 min |
| Flushing (`701`) → Coney Island (`D43`) | 7 then FX, about 83 min; all options labelled subway |

**Performance** (measured locally, warm JVM, HTTP included): 11 ms median for direct trips, 12–25 ms median for one-transfer trips across the city.

---

## Sequence diagrams

Diagrams are Mermaid; they render on GitHub and in most IDEs.

### Track a route (`GET /api/v1/transit`)

```mermaid
sequenceDiagram
    autonumber
    participant UI as React app
    participant TC as TransitController
    participant AG as TransitAggregatorService
    participant DS as TransitDataService
    participant CA as Cache
    participant UP as MTA / Transit.land index
    participant AL as AlertService

    UI->>TC: GET /api/v1/transit?city=NYC&route=L&mode=SUBWAY (X-Trace-Id)
    TC->>AG: aggregate(city, route, mode)
    AG->>DS: fetchVehicles()
    DS->>CA: get(key)
    alt fresh entry
        CA-->>DS: vehicles (CACHED)
    else miss
        DS->>UP: fetch (circuit breaker, retry)
        alt success
            UP-->>DS: vehicles
            DS->>CA: put(key, vehicles)
        else failure
            DS->>CA: getStale(key)
            alt stale entry
                CA-->>DS: vehicles (STALE + warning)
            else nothing
                DS-->>DS: mock data (MOCK, offline)
            end
        end
    end
    DS-->>AG: FetchResult(vehicles, dataSource, offline, warning)
    AG->>AL: evaluate(vehicles)
    AL-->>AG: alerts
    AG-->>TC: TransitResponse + agency alerts + HATEOAS links
    TC-->>UI: 200 JSON
    Note over UI: re-polls every 30 s
```

### Bus ingestion (background, every 60 s)

```mermaid
sequenceDiagram
    autonumber
    participant SCH as Scheduler
    participant FF as TransitLandFeedFetcher
    participant CB as Circuit breaker (transitLand)
    participant TL as Transit.land
    participant IX as In-memory indexes

    SCH->>FF: fetchNycFeeds()
    FF->>CB: trip_updates.json
    CB->>TL: GET
    TL-->>FF: delays by trip id
    FF->>CB: vehicle_positions.json
    CB->>TL: GET
    TL-->>FF: vehicles
    FF->>FF: join delays, resolve stop names, map occupancy, flag disruptions
    FF->>CB: alerts.json
    CB->>TL: GET
    TL-->>FF: agency alerts
    alt vehicle fetch succeeded
        FF->>IX: replace route index, mark city fresh, register bus stops for the planner
    else failed or breaker open
        FF->>IX: keep last snapshot, NOT fresh (requests fall back to STALE / MOCK)
    end
```

### Plan a route (`GET /api/v1/planner/plan`)

```mermaid
sequenceDiagram
    autonumber
    participant UI as Routes page
    participant PC as RoutePlannerController
    participant PE as RoutePlannerEngine
    participant IX as RouteStopIndex
    participant SN as StopNameResolver
    participant FF as TransitLandFeedFetcher

    UI->>PC: GET /planner/plan?fromStopId=L03&toStopId=127
    PC->>PE: planRoute(from, to)
    PE->>IX: routes at origin and destination
    PE->>IX: ride times for shared routes (direct)
    opt fewer than 3 direct options
        PE->>IX: stops on each origin route, official transfers
        PE->>SN: coordinates (detour filter, stations within 300 m)
        PE->>IX: ride times for both legs
    end
    PE->>FF: live delay / disruption per route (exact id)
    PE->>PE: score, sort, top 5
    PE-->>UI: RouteOption[] (names, coordinates, minutes, score)
```

---

## Design patterns

| Pattern | Where |
|---------|-------|
| Backend-for-Frontend | One service shaped for the UI: one call returns vehicles, alerts and links |
| Facade | `TransitAggregatorService` hides data, alert and agency-alert sources behind one method |
| Fallback chain / graceful degradation | `TransitDataService.serveLive`: cache → upstream → stale → mock |
| Strategy (by configuration) | `DATA_SOURCE_MODE` selects LIVE / CACHED / STALE / MOCK behaviour |
| Circuit breaker, retry | Resilience4j around the MTA and Transit.land calls |
| Cache-aside | Service reads the cache, calls upstream on a miss, writes the result back |
| Adapter | `GtfsRealtimeParser` (protobuf) and `TransitLandFeedFetcher` (JSON) convert external formats into one domain model |
| Registry | `MtaFeedRegistry` maps a subway line to its MTA feed |
| Background ingestion | Scheduled fetch builds a read-optimised index; requests only read it |
| Inverted index | `RouteStopIndex` route → stops and stop → routes |
| Builder, immutable value objects | Lombok `@Value @Builder` models, Java records |
| Interceptor / filter | `RequestLoggingFilter` (trace id, latency), Axios request and response interceptors |
| Centralised error handling | `@RestControllerAdvice` returning RFC 7807 `ProblemDetail` |
| HATEOAS | `links` in `TransitResponse` (self, vehicles, alerts, alternatives) |
| Dependency injection | Constructor injection throughout; every service unit-tested with mocks |
| Error boundary, lazy loading | React `ErrorBoundary`, `React.lazy` + `Suspense` per page |

---

## API

Base URL `http://localhost:8080/api/v1`. OpenAPI: `/api-docs`; Swagger UI: `/swagger-ui.html`.

| Method and path | Parameters | Returns |
|-----------------|------------|---------|
| `GET /transit` | `city`, `route`, `mode` = `BUS` (default) or `SUBWAY` | `TransitResponse`: vehicles, alerts, data source, links |
| `GET /transit/{routeId}/vehicles` | `city`, `mode` | Vehicle positions |
| `GET /transit/{routeId}/alerts` | `city`, `mode` | Alerts |
| `GET /planner/plan` | `fromStopId`, `toStopId` | Ranked route options (stop-to-stop planner) |
| `GET /stops/search` | `q` (2+ characters), `limit` (default 10) | Matching stops with ids and coordinates |
| `GET /routes/plan` | `city`, `from`, `to` | Simplified plan from fixed route templates (primary + alternatives), journey time adjusted by the route's live delay. The real stop-to-stop planner is `/planner/plan` |
| `GET /routes/{routeId}/alternatives` | `city` | Simplified alternatives for a route (same templates) |
| `GET /health`, `GET /health/ready` | | Liveness; readiness with cache size |

Cities: `NYC` (bus and subway), `CHICAGO`, `PORTLAND`, `SF`, `BOSTON`, `PHILLY`, `DC`, `LA` (bus). Subway lines: 1–7, S, A, C, E, B, D, F, M, N, Q, R, W, L, G, J, Z, SIR.

Errors use RFC 7807 `ProblemDetail`: missing, blank or invalid parameters return **400** with the parameter name in `detail`.

**Example** `GET /api/v1/transit?city=NYC&route=L` in MOCK mode (one vehicle shown):

```json
{
  "routeId": "L",
  "city": "NYC",
  "dataSource": "MOCK",
  "cacheAgeSeconds": 0,
  "offline": true,
  "warning": "Mock mode - showing sample data",
  "vehicles": [
    {
      "vehicleId": "MOCK-V001",
      "lat": 40.7359,
      "lon": -73.9911,
      "nextStop": "14th St - Union Sq",
      "eta": "5 min",
      "crowding": "MEDIUM",
      "delayMinutes": 3,
      "disrupted": false,
      "nextStopLat": 0.0,
      "nextStopLon": 0.0
    }
  ],
  "alerts": [
    {
      "type": "DISRUPTION",
      "severity": "MEDIUM",
      "message": "Offline mode - showing cached schedule data",
      "generatedAt": "2026-11-30T09:15:02.418Z"
    }
  ],
  "links": {
    "self": { "href": "/api/v1/transit?city=NYC&route=L" },
    "vehicles": { "href": "/api/v1/transit/L/vehicles?city=NYC" },
    "alerts": { "href": "/api/v1/transit/L/alerts?city=NYC" },
    "alternatives": { "href": "/api/v1/routes/L/alternatives?city=NYC" }
  }
}
```

---

## Configuration

Twelve-factor style: everything is set through environment variables with sensible defaults (`backend/transport-tracker-bff/src/main/resources/application*.yml`).

| Variable | Default | Purpose |
|----------|---------|---------|
| `APP_ENV` | `dev` | Spring profile: `dev`, `staging`, `prod` |
| `DATA_SOURCE_MODE` | `LIVE` | `LIVE`, `CACHED`, `STALE`, `MOCK` |
| `TRANSIT_LAND_API_KEY` | development key | Transit.land API key |
| `TRANSIT_LAND_BASE_URL` | `https://transit.land/api/v2/rest` | Point at a mock server for testing |
| `TRANSIT_LAND_MAX_AGE_SECONDS` | `90` | How long bus data counts as fresh after a successful fetch |
| `CORS_ORIGINS` | `http://localhost:3000` | Allowed browser origins |
| `MTA_API_KEY` | none | Required by the `staging` and `prod` profiles (the MTA feeds themselves are free) |

Other settings (`app.cache.*`, `app.transit-api.*`, `resilience4j.*`) can be overridden the same way, e.g. `--app.transit-api.mta.base-url=http://localhost:9099`. Profiles: `dev` (debug logging), `staging` (keys from env), `prod` (keys and CORS from env, warning-level logging).

Frontend: `VITE_API_BASE_URL` (default `/api/v1`). The Docker image reads `BACKEND_URL` and `BACKEND_HOST` to know where to proxy `/api`.

---

## Observability

* **Structured logs**: JSON to stdout (Logstash encoder), with `traceId`, `city` and `routeId` on every line.
* **Trace id**: the browser sends `X-Trace-Id`; the backend creates one if missing, returns it in the response header and logs it.
* **Request log**: method, path, status, latency for every request.
* **Actuator**: `/actuator/health` (with circuit-breaker state), `/actuator/metrics`, `/actuator/prometheus`, `/actuator/circuitbreakers`, `/actuator/circuitbreakerevents`.
* **Prometheus**: scrape config in `backend/monitoring/prometheus.yml`; the staging compose file adds Prometheus and Grafana.

---

## Testing

| Suite | Count | How to run |
|-------|-------|-----------|
| Backend unit and integration (JUnit 5, Mockito, MockMvc, WireMock) | **286 tests**, 95.6 % instruction coverage (JaCoCo) | `cd backend/transport-tracker-bff && mvn test` |
| Frontend (Vitest, Testing Library) | **53 tests** | `cd frontend && npm test` |
| End-to-end API checks against the mock feed server | **76** (Live mode), **39** (Mock mode) | `test-data/scripts/verify-e2e.ps1` |
| Route-planning data set | **67 checks** | `test-data/scripts/verify-route-planning.ps1` |

Highlights:

* Tests on the real bundled GTFS (`RoutePlannerRealDataTest`, `RouteStopIndexInitTest`, `StopNameResolverInitTest`).
* Protobuf parser tests build real GTFS-Realtime messages.
* A concurrency test drives the cache from 8 threads and checks the LRU structure stays intact.
* Circuit-breaker test: once open, the Transit.land breaker stops calling the upstream.
* The E2E kit switches both upstreams off and checks LIVE → STALE → MOCK → recovery for subway and bus, and the circuit breaker opening and closing.
* The route-planning checks also assert invariants on every answer: the score formula, sort order, at most 5 options, unique routes, valid coordinates.

Coverage report: `backend/transport-tracker-bff/target/site/jacoco/index.html` after `mvn test`.

---

## Build, CI/CD and deployment

| Item | File |
|------|------|
| Backend image | `backend/transport-tracker-bff/Dockerfile`: Maven build stage, Java 17 JRE runtime, non-root user, container-aware JVM flags, health check, port 8080 |
| Frontend image | `frontend/Dockerfile`: Node build stage, nginx runtime; `nginx.conf.template` sets the backend address from `BACKEND_URL` |
| Local stack | `backend/docker-compose.yml` (+ `dev`, `staging`, `prod` overlays) |
| Jenkins | `backend/transport-tracker-bff/Jenkinsfile`: checkout, build, unit tests, code quality (SonarQube), security scan (OWASP dependency check), package, Docker build and push, deploy to dev, staging and prod (manual approval). The SonarQube and OWASP stages need those tools available on the Jenkins agent |
| GitHub Actions | `.github/workflows/deploy.yml`: on push to `main`, builds both images in Azure Container Registry and updates two Azure Container Apps (public frontend, internal-only backend) |
| Azure setup | `deploy/azure/setup.ps1` (one-time resources and deploy identity), steps in `deploy/azure/README.md` |

---

## Project structure

```
.
├── backend/
│   ├── transport-tracker-bff/            Spring Boot service
│   │   ├── src/main/java/com/tracker/
│   │   │   ├── controller/               REST endpoints
│   │   │   ├── service/                  aggregation, fallback chain, alerts, summary planner
│   │   │   ├── client/                   MTA client, Transit.land fetcher, mock data
│   │   │   │   └── proto/                GTFS-Realtime parser, MTA feed registry, stop names
│   │   │   ├── planner/                  stop-to-stop route planner and its index
│   │   │   ├── cache/                    in-memory TTL + LRU cache
│   │   │   ├── config/                   app properties, WebClient, CORS, OpenAPI
│   │   │   ├── exception/                RFC 7807 error handling
│   │   │   ├── filter/                   trace id and request logging
│   │   │   └── model/                    response models and enums
│   │   ├── src/main/resources/           application*.yml, logback, gtfs-static/
│   │   ├── src/test/java/                unit and integration tests
│   │   ├── Dockerfile, Jenkinsfile, pom.xml
│   ├── docker-compose*.yml, .env.template
│   ├── nginx/, monitoring/, wiremock/, postman/
├── frontend/                             React app (src/, Dockerfile, nginx.conf.template)
├── test-data/                            mock feed server, scenarios, E2E and route-planning checks
├── deploy/azure/                         Azure Container Apps setup
└── .github/workflows/deploy.yml          CI/CD to Azure
```

---

## Known limitations and next steps

| Area | Current behaviour | Next step |
|------|-------------------|-----------|
| Scaling | Cache, vehicle index and learned bus stops live in one JVM; the scheduler runs in every instance | Shared cache (e.g. Redis) and a single ingestion worker, or keep one replica |
| Route planner | Uses ride duration, not departure times, so waiting time is not modelled; at most one transfer; service calendar not applied | Time-dependent RAPTOR over all trips per stop pattern, more rounds, calendar filter |
| Bus routing | No bus timetable bundled: bus stops are learned from live vehicles and bus ride times are distance estimates | Load the MTA bus static GTFS |
| Subway position | MTA publishes no GPS for subway trains; position is the last station passed | Interpolate between stations from arrival times |
| Subway crowding | Not published in the MTA feeds, reported as LOW | Report it as unknown |
| Bus ETA | Delay and status text, not a predicted arrival time | Predict from trip-update arrival times; add machine-readable ETA fields |
| Weather alert | Rule implemented; no weather data source connected yet | Weather API per city |
| Offline toggle | Pauses auto-refresh in the browser; the data-source mode is a server setting | Per-request mode parameter |
| Other providers | TfL not integrated | New adapter behind the same domain model |
| BDD | Cucumber is on the classpath; scenarios not written yet | Gherkin scenarios for alerts and the fallback chain |
| Diagrams | Mermaid in this README rather than draw.io | Export to draw.io if required |

---

## Tech stack

| Layer | Technology |
|-------|------------|
| Backend | Java 17, Spring Boot 3.2 (Web MVC, WebFlux `WebClient`, Validation, Actuator, AOP), Resilience4j 2.2, GTFS-Realtime bindings (protobuf), springdoc-openapi, Lombok, Micrometer + Prometheus, Logstash logback encoder |
| Frontend | React 18, TypeScript 5 (strict), Vite 5, Tailwind CSS 3, React Router 6, Axios, Leaflet / react-leaflet, date-fns |
| Testing | JUnit 5, Mockito, AssertJ, MockMvc, WireMock, JaCoCo, Vitest, Testing Library, PowerShell + Node.js E2E kit |
| Delivery | Docker (multi-stage), Docker Compose, Jenkins, GitHub Actions, Azure Container Registry and Container Apps |
| Data | MTA GTFS-Realtime (subway), Transit.land GTFS-Realtime (bus), bundled MTA subway GTFS static and bus stop files |
