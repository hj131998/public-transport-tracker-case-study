# Public Transport Tracker — Architecture & Feature Guide (Document 1 of 3)

> **Purpose of this document:** A top-down, end-to-end explanation of the whole system — what it does, how the pieces fit together, and how data flows from external transit agencies all the way to the pixels on the user's screen. Use this to answer "big picture" interview questions. Documents 2 (Backend) and 3 (Frontend) go line-by-line inside each layer.

---

## 1. What the product is

A real-time public transport tracking web app for New York City. A user picks a **city + route + mode** (Bus or Subway) and sees:

- **Live vehicle positions** on a Leaflet map (real GPS for buses).
- **A subway timeline view** (trains grouped by direction with live ETAs and delays — because MTA subway feeds carry no GPS).
- **Service alerts** — both agency-published disruptions and app-derived conditional alerts (delay/crowding/disruption thresholds).
- **A route planner** — stop-to-stop journey planning with direct and 1-transfer options, ranked by a composite score.
- **Notifications** — alerts get pushed into a bell/notification center.
- **Offline / resilience behavior** — the app degrades gracefully through a cache → stale-cache → mock fallback chain and clearly labels the data source (LIVE / CACHED / STALE / MOCK).

The headline engineering theme is **resilience and graceful degradation** against unreliable third-party transit APIs.

---

## 2. High-level architecture

```mermaid
graph TB
    subgraph Client["Frontend — React + TypeScript + Vite"]
        UI[Pages & Components]
        CTX[TransitContext<br/>useReducer store]
        HOOK[useTransitData hook<br/>30s polling]
        API[apiService<br/>axios instance]
    end

    subgraph BFF["Backend — Spring Boot BFF Gateway"]
        CTRL[Controllers<br/>REST endpoints]
        AGG[TransitAggregatorService<br/>orchestrator]
        TDS[TransitDataService<br/>mode dispatch + fallback]
        ALS[AlertService<br/>conditional alerts]
        PLAN[RoutePlannerEngine<br/>+ RouteStopIndex]
        CACHE[(InMemoryCacheService<br/>LRU + TTL)]
        FETCH[TransitLandFeedFetcher<br/>@Scheduled 60s]
        MTA[MtaApiClient<br/>+ GtfsRealtimeParser]
    end

    subgraph External["External Data Sources"]
        TL[Transit.land REST API<br/>bus GTFS-RT JSON]
        MTAAPI[MTA GTFS-RT<br/>subway protobuf]
        STATIC[Static GTFS files<br/>bundled in resources]
    end

    UI --> CTX --> HOOK --> API -->|HTTP /api/v1| CTRL
    CTRL --> AGG
    AGG --> TDS
    AGG --> ALS
    CTRL --> PLAN
    TDS -->|BUS| FETCH
    TDS -->|SUBWAY| MTA
    TDS <--> CACHE
    FETCH -->|poll every 60s| TL
    MTA --> MTAAPI
    FETCH -.indexes stops.-> PLAN
    STATIC -.loaded at startup.-> PLAN
```

### The "BFF" (Backend-for-Frontend) pattern

The Spring Boot service is a **BFF gateway**, not a general microservice. Its job is to sit between one specific frontend and several messy upstreams, and to:

1. **Normalize** two very different data formats (Transit.land JSON, MTA protobuf) into a single clean `TransitResponse`.
2. **Shield** the frontend from upstream failures via caching + fallback.
3. **Enrich** raw feeds (join trip-update delays onto vehicle positions, resolve stop IDs to human names, derive alerts).
4. **Aggregate** multiple concerns (vehicles + alerts + HATEOAS links) into one call so the frontend makes one request per refresh.

**Why a BFF and not calling Transit.land directly from React?** Three reasons worth stating in an interview: (1) API keys stay server-side, (2) the 60-second background poll means 1000 concurrent users cause **zero** extra upstream calls — they all read the in-memory index, and (3) protobuf parsing and GTFS static joins are not something you want to ship to a browser.

---

## 3. The two data sources (and why they're handled so differently)

| Aspect | Buses (Transit.land) | Subway (MTA GTFS-RT) |
|---|---|---|
| Format | JSON REST | Binary protobuf |
| GPS coordinates | ✅ Real lat/lon per vehicle | ❌ None — feeds carry only stop-arrival predictions |
| API key | Required (`apikey` header) | Free, no key |
| How we fetch | Background scheduler polls every 60s, indexes in memory | On-demand per request, parsed live |
| How we show it | Markers on a map | A timeline/route diagram (position inferred from stop times) |
| Feed granularity | One feed per city | One feed **per line group** (e.g. ACE, BDFM, L…) |

This asymmetry is the single most important design fact of the project. **Subway trains are placed on the map/timeline by inference**: we read each train's `TripUpdate` (list of upcoming stop arrival times), find the first stop whose arrival time is in the future, and conclude the train is between the previous stop and that one.

---

## 4. Core features and their end-to-end flows

### 4.1 Feature: Track a route (the main dashboard flow)

```mermaid
sequenceDiagram
    participant U as User
    participant RSP as RouteSearchPanel
    participant CTX as TransitContext
    participant HK as useTransitData
    participant API as apiService (axios)
    participant C as TransitController
    participant AGG as TransitAggregatorService
    participant TDS as TransitDataService
    participant CACHE as CacheService
    participant SRC as Feed source (bus/subway)
    participant ALS as AlertService

    U->>RSP: pick city + route + mode, submit
    RSP->>CTX: dispatch SET_QUERY
    CTX-->>HK: state.query changes
    HK->>API: getTransitData(city, route, mode)
    API->>C: GET /api/v1/transit?city&route&mode
    C->>AGG: aggregate(city, route, mode)
    AGG->>TDS: fetchVehicles(city, route, mode)
    TDS->>CACHE: get(cacheKey)
    alt cache hit
        CACHE-->>TDS: cached vehicles (CACHED)
    else cache miss
        TDS->>SRC: fetch (BUS=index lookup / SUBWAY=protobuf)
        SRC-->>TDS: vehicles
        TDS->>CACHE: put(cacheKey, vehicles)
    end
    TDS-->>AGG: FetchResult(vehicles, dataSource, offline, warning)
    AGG->>ALS: evaluate(vehicles) -> conditional alerts
    AGG->>AGG: + agency alerts + HATEOAS links
    AGG-->>C: TransitResponse
    C-->>API: 200 JSON
    API-->>HK: data
    HK->>CTX: dispatch FETCH_SUCCESS + ADD_NOTIFICATION per alert
    CTX-->>U: re-render map / list / alerts
```

**Key points for interview:**
- The frontend fires this again automatically every **30 seconds** (polling in `useTransitData`), unless offline mode is on.
- The backend's own fresh-cache TTL is **30 seconds**, and the bus background poll is **60 seconds** — so the numbers are intentionally layered.
- `dataSource` (LIVE/CACHED/STALE/MOCK) is surfaced all the way to a badge in the UI so the user always knows how trustworthy the data is.

### 4.2 Feature: Bus tracking with real GPS

The background `TransitLandFeedFetcher` runs on a `@Scheduled(fixedDelay = 60_000)` loop. On each tick it fetches **three** feeds for NYC and builds three in-memory indexes:

```mermaid
sequenceDiagram
    participant SCH as Scheduler (every 60s)
    participant F as TransitLandFeedFetcher
    participant TL as Transit.land API
    participant IDX as In-memory indexes

    SCH->>F: fetchAllFeeds("NYC")
    F->>TL: GET trip_updates.json
    TL-->>F: delays per trip
    F->>F: build delayByTripId map
    F->>TL: GET vehicle_positions.json
    TL-->>F: vehicles w/ GPS
    F->>F: join delay by tripId, resolve stop names, map crowding
    F->>IDX: cityVehicleIndex[NYC][routeId] = [vehicles]
    F->>TL: GET alerts.json
    TL-->>F: agency alerts
    F->>IDX: cityAlertIndex[NYC][routeId] = [alerts]
    Note over F,IDX: user requests now read IDX with O(1) lookup, no network
```

When a user asks for route `M15`, `TransitDataService` (BUS branch) just reads `cityVehicleIndex["NYC"]["M15"]` — instant, no upstream call.

### 4.3 Feature: Subway tracking (no GPS → timeline)

```mermaid
sequenceDiagram
    participant TDS as TransitDataService (SUBWAY)
    participant MTA as MtaApiClient
    participant REG as MtaFeedRegistry
    participant P as GtfsRealtimeParser
    participant SNR as StopNameResolver

    TDS->>MTA: fetchVehicles("NYC", "L")
    MTA->>REG: getFeedPath("L") -> nyct%2Fgtfs-l
    MTA->>MTA: HTTP GET protobuf bytes
    MTA->>P: parseFromTripUpdates(bytes, "L")
    loop each TripUpdate for route L
        P->>P: find first future stop = NEXT stop
        P->>SNR: resolve(stopId) -> station name
        P->>P: compute ETA, delay, direction (N/S), coords
    end
    P-->>MTA: List<VehiclePosition> (positioned at current stop)
    MTA-->>TDS: vehicles
```

The frontend then renders these in `SubwayRouteView` (a two-column timeline split by direction), **not** as random map dots.

### 4.4 Feature: Route planner

```mermaid
sequenceDiagram
    participant U as User
    participant RPP as RoutePlannerPage
    participant SS as /stops/search
    participant RPC as RoutePlannerController
    participant ENG as RoutePlannerEngine
    participant RSI as RouteStopIndex

    U->>RPP: type origin -> autocomplete
    RPP->>SS: GET /stops/search?q=canal
    SS-->>RPP: matching stops (id, name, coords)
    U->>RPP: pick origin + dest, Find Routes
    RPP->>RPC: GET /planner/plan?fromStopId&toStopId
    RPC->>ENG: planRoute(from, to)
    ENG->>RSI: getRoutesForStop(from), getRoutesForStop(to)
    ENG->>ENG: Round 0 — direct routes (set intersection)
    alt fewer than 3 direct
        ENG->>ENG: Round 1 — 1-transfer via proximity
    end
    ENG->>ENG: score each option, sort, take top 5
    ENG-->>RPC: List<RouteOption>
    RPC-->>RPP: ranked options
    RPP->>RPP: render cards + Leaflet route map
```

**Algorithm summary (RAPTOR-style, simplified):** Round 0 finds direct routes by intersecting the route-sets of the two stops. Round 1 (only if <3 direct results) looks for a single transfer using geographic proximity (stops within 300m of a candidate transfer point). Each option is scored: `travelMinutes + transfers×5 + liveDelayMinutes + (disrupted ? 10 : 0)`; lower is better. Only 0–1 transfers are supported by design.

### 4.5 Feature: Alerts (two sources merged)

- **Conditional alerts** (`AlertService`) — derived from the vehicle data itself: max delay > 15 min → HIGH delay alert; any disrupted vehicle → disruption alert; any HIGH crowding → crowding alert.
- **Agency alerts** — real advisories pulled from the Transit.land alerts feed and indexed by route.

Both are merged in `TransitAggregatorService.aggregate()` and returned in one list. In the UI they collapse into a count-badged, scrollable `AlertBanner`, and each also becomes a `Notification`.

### 4.6 Feature: Offline / resilience

The `dataSourceMode` config (`LIVE | CACHED | STALE | MOCK`) plus the runtime fallback chain give layered degradation:

```mermaid
flowchart LR
    A[Request] --> B{Fresh cache?}
    B -->|yes| C[Return CACHED]
    B -->|no| D[Call live source]
    D -->|success| E[Return LIVE + cache it]
    D -->|fail/empty| F{Stale cache?}
    F -->|yes| G[Return STALE + warning]
    F -->|no| H[Return MOCK + offline flag]
```

A **Resilience4j circuit breaker** wraps the upstream calls (`@CircuitBreaker(name="transitApi")`) so repeated failures trip the breaker instead of hammering a dead API, and `@Retry` gives transient errors up to 3 attempts.

---

## 5. Request → Response translation summary (domain view)

This is the "what do we keep from each upstream response" table interviewers love:

| Upstream field | Kept as | Notes |
|---|---|---|
| `vehicle.position.latitude/longitude` | `VehiclePosition.lat/lon` | Buses only; subway = 0 |
| `vehicle.trip.routeId` | index key | Groups vehicles by route |
| `tripUpdate.stopTimeUpdate[].departure/arrival.delay` | `delayMinutes` | Joined by `tripId` |
| `vehicle.stopId` | `nextStop` (resolved to name) | Via `StopNameResolver` |
| `vehicle.occupancyStatus` | `crowding` (LOW/MED/HIGH) | Mapped enum |
| `alert.headerText/descriptionText.translation[].text` | `Alert.message` | First translation |
| `alert.informedEntity[].routeId` | alert index key | Which routes are affected |
| static GTFS `stops.txt` | stop name + coords | Bundled, loaded at startup |
| static GTFS `trips.txt` + `stop_times.txt` | route↔stop index + travel times | For the planner |

Everything else in the upstream payloads is discarded.

---

## 6. Deployment & operational features

- **Containerized**: `Dockerfile` for the BFF, multiple `docker-compose.*.yml` (dev/staging/prod) wiring the BFF + frontend (+ nginx + Prometheus monitoring).
- **Observability**: Spring Actuator endpoints (`health`, `metrics`, `prometheus`, `circuitbreakers`), Micrometer → Prometheus, structured JSON logging via Logstash encoder, and a per-request trace ID (`X-Trace-Id`) propagated frontend → backend → logs (MDC).
- **API docs**: SpringDoc/Swagger UI at `/swagger-ui.html`.
- **Config via env vars**: `DATA_SOURCE_MODE`, `TRANSIT_LAND_API_KEY`, `CORS_ORIGINS`, etc., with sane defaults in `application.yml`.

---

## 7. Known, deliberate limitations (say these before you're asked)

1. **Route planner supports only 0–1 transfers** — multi-transfer trips are out of scope.
2. **Bus route planning is live-data-dependent** — only stops that currently have an active bus get indexed into `RouteStopIndex` at runtime, so bus planning coverage depends on live traffic. Subway route/stop data is fully loaded from static GTFS at startup.
3. **`cacheAgeSeconds` is always 0** in the response — the UI's "Updated Ns ago" is therefore effectively cosmetic.
4. **Transit.land Routing API was evaluated and abandoned** — its OTP plan endpoint only had 2025 schedule data and returned 500s for 2026 dates, so all planning uses the internal algorithm.
5. **In-memory cache only** — no Redis; state is per-instance. Fine for a single-node demo, would need externalizing to scale horizontally.
6. There is some **intentionally-unused scaffolding** (a parallel `RoutePlannerService`/`RoutePlan` path, `TransitLandClient` provider) kept for reference; the active planner is `RoutePlannerEngine`.

---

## 8. Technology stack at a glance

**Backend:** Java 17, Spring Boot 3.2.5 (Web MVC + WebFlux `WebClient`), Resilience4j, Micrometer/Prometheus, SpringDoc, Lombok, MobilityData GTFS-realtime protobuf bindings (protobuf 3.25.3).

**Frontend:** React 18, TypeScript, Vite, Tailwind CSS, React Router (lazy-loaded routes), React-Leaflet + Leaflet, axios, date-fns. State via Context + `useReducer` (no Redux).

See **Document 2** for the backend line-by-line and **Document 3** for the frontend line-by-line.
