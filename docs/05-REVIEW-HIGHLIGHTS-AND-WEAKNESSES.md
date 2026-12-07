# Public Transport Tracker: Senior Review (Part 1: Highlights and Weaknesses)

Scope: backend (`backend/transport-tracker-bff`), frontend (`frontend/`), build and deploy files, measured against the original case study (`Public_Transport_Tracker_Updated_Case_Study.docx`).
The code guide (every class and method) is Part 2 and is not in this document.

All numbers below were measured on this codebase, not estimated, unless marked otherwise.

---

## 1. Verdict

**Overall: 6.5 / 10 as reviewed, about 7 / 10 after the fixes in section 10.** A well-structured, demo-ready BFF with real data, real algorithms and strong tests. As reviewed it had one real concurrency bug, one resilience annotation that did nothing, and a bus data path that presented stale data as live. All three are now fixed (section 10). The committed API key is deliberately left as is (local review only).

> **Before anything else: most of the work is not in git.** The route planner (`RoutePlannerEngine`, `RouteStopIndex`, `RouteOption`), `RoutePlannerController`, `StopSearchController` and **all 31 test files** are untracked; 9 more main files have uncommitted changes. Anyone who opens the GitHub repo sees no planner and **zero tests**. Commit and push this before the interview.

| Area | Score | One-line reason |
|------|:-----:|-----------------|
| Requirements coverage | 7.5 | Almost every functional item exists; weather, bus ETAs and BDD are partial or missing |
| Architecture | 7 | Clean BFF and layering, explicit degradation; single-node state, unused abstractions |
| Route and stop calculation | 6 | Real GTFS, official transfers, schedule times, fast; time-independent, max 1 transfer, weak bus model |
| Code quality | 6.5 | Readable and commented; untyped JSON parsing, presentation strings in the domain, dead code |
| Concurrency and correctness | 5 | Cache data race, no-op circuit breaker, stale-as-live bus data |
| Testing | 7.5 | 281 backend tests, 95.45% instruction coverage, real-data and E2E suites; no BDD, thin frontend tests |
| Security | 4 | API key committed, actuator open, error messages exposed, rate limit configured but not enforced |
| Observability | 7.5 | JSON logs, end-to-end trace id, Actuator, Prometheus, circuit-breaker health |
| DevOps | 7 | Good Dockerfiles, profiles, compose overlays, CI; Jenkins and prod compose reference things that do not exist |
| Frontend | 7 | TypeScript strict, lazy routes, ErrorBoundary, good UX; inconsistent API access, duplicate notifications |

How to read the score: 5 is "works for a demo", 7 is "solid mid-level implementation", 8 or more is "I would let this go to production with minor changes".

---

## 2. What was asked versus what exists

Traceability against the case study. Status: **Done**, **Partial**, **Missing**.

### 2.1 Functional scope

| Requirement | Status | Evidence / gap |
|-------------|:------:|----------------|
| Accept city/route as input | Done | `GET /api/v1/transit?city&route&mode`; UI `RouteSearchPanel` |
| Real-time data from MTA / TfL / Transit.land | Partial | MTA GTFS-RT protobuf (subway) and Transit.land JSON (bus, 8 cities). TfL not implemented (it was one of several examples) |
| Real-time vehicle locations | Done (bus) / Partial (subway) | Bus: GPS from Transit.land. Subway: MTA has no GPS, so position is **snapped to the last passed station** from TripUpdates |
| Arrival predictions and ETAs | Partial | Subway: real ETA in minutes (`next arrival - now`). Bus: no prediction, only a status text such as `~2 min late` or `En route to next stop (live)` |
| Disruptions and alerts | Done | Rule-based alerts (`AlertService`) plus agency alerts from the Transit.land alerts feed |
| Route planning and alternatives | Done | `RoutePlannerEngine` on real GTFS (direct + 1 transfer, ranked top 5). A second, synthetic planner also exists (see 5.3) |
| Crowding / capacity | Partial | From GTFS-RT occupancy where the feed provides it. Subway is always `LOW` (hard-coded), so the crowding alert can never fire for subway |
| Handle API failure gracefully | Done (subway) / Partial (bus) | LIVE → STALE → MOCK chain. Bus keeps serving its last snapshot labelled LIVE (see 4.4) |

### 2.2 Conditional alerts (exact messages required)

| Rule | Status | Notes |
|------|:------:|-------|
| Delay > 15 min → "Significant delays - Plan accordingly" | Done | Strictly greater than 15, HIGH severity |
| Disruption → "Service alert - Check alternative routes" | Done | Disruption is a heuristic: bus `STOPPED_AT` and delay > 5 min; subway delay > 5 min |
| Crowding high → "Vehicle at capacity - Consider next service" | Done (bus only) | Subway never reports crowding |
| Weather → "Weather impact on schedule" | **Partial** | Rule exists (`evaluate(vehicles, weatherImpact)`) but **nothing ever calls it with `true`**; there is no weather source |

### 2.3 Requirements and constraints

| Requirement | Status | Evidence / gap |
|-------------|:------:|----------------|
| Browser or Postman | Done | React SPA; `backend/postman/*.postman_collection.json`; Swagger UI |
| Offline mode with toggles | Partial | UI toggle only **pauses auto-refresh**. Data-source mode (LIVE/CACHED/STALE/MOCK) is a server-wide env var, not a per-user toggle |
| Cached/mock results when API unavailable | Done | `TransitDataService` fallback chain |
| No 3rd-party libraries for core logic | Done, defensible | Cache, planner, alert rules, ETA logic are hand-written. Resilience4j (circuit breaker) and protobuf bindings are infrastructure, not core logic. Be ready to argue this |
| No DB | Done | Everything in memory |
| Route planning + notifications | Done | Planner page; in-app notifications (no browser push) |

### 2.4 Option A / B / C ("implement exactly ONE, document why you ignored the others")

`Documents/architecture_design.md` declares **Option A (Resilience & Offline)** with a rationale. The code also contains most of Option B (JSON logs, Actuator, Prometheus) and parts of Option C (ETA, planner). That is fine as bonus work, but be ready to explain: A is the graded option; B and C pieces exist because a real tracker needs them, not because they were chosen.

### 2.5 NFRs, documentation, build

| Item | Status | Evidence / gap |
|------|:------:|----------------|
| SOLID | Partial | SRP and DIP violations listed in 5.2 |
| 12-Factor | Partial | Config in env, logs to stdout, port binding: yes. Stateless processes: no (in-memory cache, indexes, scheduler per instance) |
| HATEOAS | Partial | Hand-built `links` map; values are not URL-encoded |
| Performance + benchmarks | Partial | Fast (numbers in 6) but no benchmark suite in the repo |
| Security / API key protection | **Missing** | Transit.land key committed in `application.yml` and `.env.template` |
| TDD | Partial | Strong unit tests, but they were written after the code, not test-first |
| BDD | **Missing** | Cucumber dependencies in `pom.xml`, zero feature files |
| OpenAPI / Swagger | Done | springdoc, `/swagger-ui.html` |
| README with design approach | Partial | Root `README.md` is a single heading; design lives in `Documents/` and `docs/` |
| Sequence diagram (draw.io) | Partial | `Documents/sequence_diagrams.md` uses Mermaid; no `.drawio` file in the repo |
| Design patterns documentation | Partial | Scattered across docs, no dedicated section |
| CI/CD scripts, Jenkins job | Done with caveats | `Jenkinsfile` (backend only, references SonarQube and Cucumber reports that do not exist); GitHub Actions `deploy.yml` |
| Docker, port 8080 | Done | Multi-stage, non-root, healthchecks |
| Multi-environment config (bonus) | Done | `application-{dev,staging,prod}.yml`, `docker-compose.{dev,staging,prod}.yml` |
| Monitoring (bonus) | Done | Prometheus config, Actuator |

---

## 3. Architecture at a glance

```
React SPA (Vite, TS)  ──/api/v1──►  Spring Boot BFF (:8080)  ──►  MTA GTFS-RT (protobuf, subway)
  Context + useReducer               Controller                      Transit.land GTFS-RT JSON (bus, 8 cities)
  30 s polling                       Aggregator (alerts, links)
  Leaflet map, timeline              TransitDataService (LIVE→STALE→MOCK)
  Route planner page                 InMemoryCacheService (TTL 30 s / stale 300 s / LRU 1000)
                                     TransitLandFeedFetcher (background, every 60 s, indexed by route)
                                     RoutePlannerEngine + RouteStopIndex (static GTFS in memory)
```

Two data paths, deliberately different:

| | Bus (Transit.land) | Subway (MTA) |
|--|--|--|
| When fetched | Background, every 60 s, whole city at once | On request (cache miss), one feed per line group |
| Format | JSON, parsed as `Map<String,Object>` | Protobuf `FeedMessage` |
| Position | Real GPS | Inferred: last passed station |
| Delay | TripUpdate delay joined by `tripId` | `arrival.delay` of the next stop |
| ETA | Status text only | Minutes to next stop |
| Cost per user request | O(1) map lookup, no network | One HTTP call per 30 s per route (cache) |

This split is the strongest architectural decision in the project and the one most worth explaining in an interview.

---

## 4. Deep dive: stop and path calculation (bus and metro)

### 4.1 What is loaded at startup (measured)

| Data | Rows | Structure | Why this structure |
|------|-----:|-----------|--------------------|
| `stops.txt` (subway) + 5 bus `stops_*.txt` | 1,489 subway rows + 11,425 bus stops | `HashMap<String,String>` names, `HashMap<String,double[]>` coords (`StopNameResolver`) | O(1) lookup by stop id on every vehicle and planner call. `double[]` is cheaper than an object per stop |
| `trips.txt` | 20,310 | `HashMap<tripId, routeId>` | Only needed while streaming `stop_times.txt`, read-only afterwards |
| `stop_times.txt` | 563,534 | Streamed line by line, grouped by consecutive `trip_id` | Never holds the whole file; turns 563k rows into a few hundred timetables |
| `transfers.txt` | 613 (all type 2) | `ConcurrentHashMap<station, Map<station, seconds>>` | Official walking transfers with minimum time |
| Result | 29 routes, 1,485 indexed stop ids | `routeStops: Map<route, List<stop>>`, `stopRoutes: Map<stop, Set<route>>`, `timetables: Map<route, List<TripTimetable>>` | Inverted index both ways: "which routes serve this stop" and "which stops does this route have" are both O(1) |

Startup is 8.0 s; heap after load is 97 MB; process working set 353 MB.

### 4.2 Metro (subway) calculation, step by step

1. **Stop identity.** MTA platform ids carry a direction letter (`127N`, `127S`); the station is `127`. The index stores routes under both, so any of the three ids work. `RouteStopIndex.baseStopId` strips only `N`/`S`; no MTA parent station id ends in N or S, so this is unambiguous.
2. **Timetables.** For each route, one representative trip per **distinct stop pattern** is kept as cumulative seconds from the trip's first stop (`TripTimetable(baseIds, offsetsSeconds)`).
3. **Travel time A→B on route R** (`getTravelTime`): for every timetable of R where A appears before B, take `offset[B] - offset[A]`, round to minutes (minimum 1), return the **minimum**. Direction is implicit: a southbound trip answers north-to-south queries and vice versa. Unknown returns `-1`, and the engine falls back to a straight-line estimate.
4. **Direct options:** intersection of `routes(origin)` and `routes(dest)`; one option per shared route.
5. **One-transfer options** (only if fewer than 3 direct): for each origin route A that does not reach the destination, for every stop T on A:
   * skip T if it forces a detour: `dist(O,T) + dist(T,D) > max(1.6 × dist(O,D), dist(O,D) + 1 km)`;
   * connected stops = T itself + official `transfers.txt` partners + up to 10 stations within 300 m, **nearest first**;
   * for each route B at a connected stop that reaches D (and is not a direct option): `total = leg(A, O→T) + walk(T→T') + leg(B, T'→D)`;
   * keep only the **fastest T per (A, B) pair**, keep the best 10 pairs.
6. **Score and rank:** `score = travel + 5 × transfers + liveDelay + (disrupted ? 10 : 0)`, sort ascending, tie-break on route id (deterministic), return top 5.
7. **Walking time:** official `min_transfer_time` from `transfers.txt` (rounded up to minutes), otherwise a flat 3 minutes.

Worked examples (verified by `verify-route-planning.ps1`):

| Trip | Result | Why |
|------|--------|-----|
| `127 → 725` (Times Sq 1/2/3 → 7) | 5 transfers, 3 min each | Official transfer of 180 s, legs of 0 min |
| `101 → 142` (1 train end to end) | 1 direct, 58 min | Schedule time; the old straight-line guess was 77 |
| `L03 → 127` | L then 2/3 via 6 Av, 9 min | Detour filter removes the old 82 min "via Livonia Av" |
| `120 → 132` vs `132 → 120` | 10 min both ways | Needed the "distinct stop pattern" fix (see 7) |
| `H11 → 701` (Far Rockaway → Flushing) | No result | Needs two transfers; the engine supports one |

**Live subway position** (`GtfsRealtimeParser.parseFromTripUpdates`): for each TripUpdate of the line, the last stop with `arrival.time <= now` is "current", the first with `arrival.time > now` is "next". Position = coordinates of the current station. ETA = `ceil((next arrival - now)/60)`. If current and next resolve to the same station name (two platforms), the second future stop is used. Delay = next stop's `arrival.delay`; disrupted if delay > 5 min.

### 4.3 Bus calculation, step by step

1. **No static bus routes.** Only bus stop files are bundled (names and coordinates). There is no bus `trips.txt` or `stop_times.txt`.
2. **Route topology is learned from live data.** Every 60 s, for each bus vehicle, `TransitLandFeedFetcher` calls `routeStopIndex.addRoute(routeId, List.of(stopId))`. A bus route's "stop list" is therefore the set of stops where a vehicle happened to be seen, in arrival order, never pruned.
3. **Travel time:** no schedule exists, so it is always `max(2, ceil(haversine_km / 0.3))` minutes, a straight line at about 18 km/h.
4. **Bus ↔ subway and bus ↔ bus transfers:** proximity only (300 m, nearest first), walk time a flat 3 minutes.
5. **Live delay:** TripUpdate delay joined to the vehicle by `tripId`; the planner uses an **exact** route match, so subway `B` never inherits bus `B63` delays.

### 4.4 Strengths of the stop logic

* Real data end to end: official stations, official transfers, published schedule times.
* Inverted indexes make every lookup O(1); the whole planner answers in **11 to 25 ms median** (6).
* Direction-agnostic schedule lookup avoids storing two maps per route.
* Nearest-first proximity with one candidate per station, memoised per request.
* Detour ellipse prunes absurd transfers cheaply before any time calculation.
* One best transfer per route pair keeps the answer list varied and short.
* Deterministic output: sorted transfer sets and route-id tie-breaks give the same answer on every run and every restart.
* Covered by unit tests, real-data tests (`RoutePlannerRealDataTest`) and a 67-check dataset (`test-data/route-planning/cases.json`).

### 4.5 Weaknesses of the stop logic (what an interviewer will probe)

| # | Weakness | Impact | Better approach |
|---|----------|--------|-----------------|
| P1 | **Time-independent.** No departure time, no waiting, no headways. Travel time is ride duration only | A 3 min transfer onto a line that runs every 20 min looks great | Real RAPTOR/CSA over departure times |
| P2 | **Service day ignored.** The first trip per pattern in the file is kept; the file starts with Saturday trips | Weekday times may be off by a few minutes | Filter by `calendar.txt` for today |
| P3 | **Maximum one transfer** | `H11 → 701` returns nothing | Second round, or RAPTOR rounds k ≤ 2 |
| P4 | **Bus topology learned from live vehicles** | Incomplete, unordered, grows forever, empty after restart until fetched; buses can be routed "backwards" | Load bus static GTFS (trips, stop_times) |
| P5 | **Bus time is a straight line at 18 km/h** | Ignores road network, traffic, stop dwell | Bus schedule times, or GTFS `shape_dist_traveled` |
| P6 | **Flat 3 min walk for proximity transfers** | 290 m and 20 m cost the same | `distance / 1.2 m/s + buffer` |
| P7 | **Subway live delay never reaches the planner** | The vehicle index used by the planner holds only the bus feed | Feed MTA TripUpdates into the same per-route delay index |
| P8 | **Not really "RAPTOR-style"** | The comment oversells it: it is route-set intersection plus one-transfer enumeration | Rename, or describe it honestly in the interview |
| P9 | **Nearby search is a linear scan** of every indexed stop | Fine at 1.5k stops, grows with learned bus stops | Grid / geohash buckets for O(1) neighbourhood |
| P10 | `stop_times.txt` parsing **assumes rows are grouped by `trip_id`** | True for MTA's file, not guaranteed by GTFS | Group by key, or sort first |
| P11 | **Two "strip direction" helpers disagree**: `baseStopId` strips only N/S, `getRoutesForStop` and `StopNameResolver` strip any last character | Harmless today (no bus id collisions, verified: 0 of 11,425) but fragile | One shared helper |
| P12 | `hasDirectConnection` is unused and wrong (`"101".startsWith("1")` matches) | Dead, misleading code | Delete |
| P13 | `routeStops` merges all patterns of a route into one list (both directions) | Order inside the list is not travel order | Keep per-pattern lists only |

---

## 5. Highlights and weaknesses by dimension

### 5.1 Architecture

**Highlights**
* **BFF pattern**, one deployable as the brief asked ("ONE microservice"); the frontend makes one call per screen.
* **Explicit degradation chain** with the source visible to the user: `DataSource` = LIVE / CACHED / STALE / MOCK, plus `offline` and `warning` in every response.
* **Four server modes** (`DATA_SOURCE_MODE`) make every degradation level reproducible on demand. Excellent for demos and tests.
* **Ingestion decoupled from requests** for bus: one upstream fetch per city per minute regardless of user count. Protects quota and latency.
* **Clear package layering**: controller → service → client/cache/planner → model; config, filter and exception handling isolated.
* **Static GTFS in memory**: no database, fast queries, honours the "no DB" constraint.
* **Container-ready**: env-driven config, healthchecks, profiles per environment.

**Weaknesses**
* **Stateful single node.** Cache, vehicle index and learned bus topology live in the JVM. Two replicas (as `docker-compose.prod.yml` sets) give inconsistent answers and double the upstream polling. Each new pod is cold.
* **Scheduler runs in every instance**; needs leader election or an external job to scale.
* **Unused abstractions.** `TransitDataProvider` (interface) and `TransitLandClient` exist, but `TransitDataService` calls the concrete `MtaApiClient` and `TransitLandFeedFetcher` directly. The design document describes a provider chain that the code does not use.
* **Design documents do not match the code.** `Documents/architecture_design.md` shows four services on ports 8080 to 8083; the code is one service. `docs/01-04` describe the planner before this session's fixes ("proximity transfers only").
* **Synchronous cold path.** First request for a city with no data triggers three HTTP calls with 60 s timeouts each, on the request thread.

### 5.2 Design and coding standards

**Highlights**
* Immutable value objects with Lombok `@Value @Builder`; Java records for small types (`FetchResult`, `AgencyAlert`, `TripTimetable`).
* RFC 7807 `ProblemDetail` errors; 400s for missing, blank and invalid parameters.
* Constructor injection everywhere (`@RequiredArgsConstructor`), so classes are easy to unit test.
* Constants named for the business rules (`SIGNIFICANT_DELAY_MINUTES`, `TRANSFER_PENALTY_MINUTES`, `PROXIMITY_METERS`).
* Defensive parsing of messy feeds: snake_case and camelCase keys, missing fields, protobuf with unknown MTA extensions.
* Consistent naming, small controllers, Javadoc explaining the "why" in most non-trivial methods.

**Weaknesses**
* **SRP:** `TransitLandFeedFetcher` (465 lines) does HTTP, JSON parsing, enrichment, indexing, freshness tracking, scheduling and planner registration.
* **DIP:** services depend on concrete clients instead of the interface they already have.
* **Untyped JSON:** Transit.land responses parsed as `Map<String,Object>` with `@SuppressWarnings("unchecked")` casts; typed DTOs with Jackson would be safer and shorter.
* **Presentation in the domain:** `eta` is a display string (`"Next: 1 Av (2 min)"`, `"~2 min late"`). The frontend sorts it with `localeCompare`, so `"12 min"` sorts before `"5 min"`. No machine-readable arrival time exists.
* **Inconsistent mapping:** `MANY_SEATS_AVAILABLE` → MEDIUM in `GtfsRealtimeParser`, → LOW in `TransitLandFeedFetcher`. The MTA VehiclePosition path returns a raw stop id as `nextStop`, the TripUpdate path a resolved name.
* **Comment / code drift:** `parseFeed` Javadoc describes `CodedInputStream.setDiscardUnknownFields`; the code does `mergeFrom(...).buildPartial()`.
* **Dead or half-wired code:** `RoutePlannerService` (synthetic routes with `0,0` coordinates and a stop called "Transfer Point", still served by `/routes/plan` and `/routes/{id}/alternatives`), `TransitLandClient`, `hasDirectConnection`, `getAvailableRoutes`, `app.rate-limit` config, `cacheAgeSeconds` (always 0), frontend `RouteAlternatives` component.
* Raw generics in the cache path (`cacheService.get(key, List.class)` then unchecked cast).

### 5.3 Correctness and concurrency (ordered by severity)

The three **High** items are **fixed**; see section 10 for the before/after evidence.

| Sev | Issue | Where | Why it matters | Fix |
|-----|-------|-------|----------------|-----|
| **High (fixed)** | **Data race in the cache.** `LinkedHashMap` in access order is modified by `get()` (it moves the entry). `get` and `getStale` run under the **read** lock, so concurrent readers mutate the map at the same time | `InMemoryCacheService.get/getStale` | JDK Javadoc: "in access-ordered linked hash maps, merely querying the map with get is a structural modification". Can corrupt the list under load | Take the write lock in `get`, or use `ConcurrentHashMap` with approximate LRU |
| **High (fixed)** | **Circuit breaker on a private method does nothing.** Spring AOP proxies cannot intercept private methods or calls from inside the same object | `TransitLandFeedFetcher.fetchAllFeeds` | Transit.land calls are unprotected; config suggests otherwise | Move the call into a public method of another bean |
| **High (fixed)** | **Stale bus data shown as LIVE.** `lastFetchTime` is updated even when the fetch fails, and the vehicle index is only replaced when non-empty | `TransitLandFeedFetcher.fetchAllFeeds` | After an outage, hours-old positions are served with `dataSource=LIVE`; bus never reaches STALE | Record success time only on success; check snapshot age before serving |
| Medium | Request thread blocked up to 3 × 60 s on a cold city | `TransitDataService.fetchFromTransitLand` | Thread-pool exhaustion under load | Short timeouts, async warm-up, return MOCK immediately |
| Medium | Weather rule never triggered | `TransitAggregatorService` | Required alert never appears | Add a weather provider, or document it as a stub |
| Medium | Subway crowding hard-coded LOW | `GtfsRealtimeParser.extractTrainPosition` | Crowding alert impossible for subway | Say "unknown" instead of LOW |
| Low | Notifications re-added on every 30 s poll | `useTransitData` | Duplicates until the 20 cap | De-duplicate by type + message |
| Low | HATEOAS hrefs built by string concatenation | `TransitAggregatorService.buildLinks` | Broken links for ids with `&` or spaces | `UriComponentsBuilder` |

### 5.4 Security

* **Committed secret:** Transit.land API key as the default in `application.yml` and in `.env.template` (also in git history). Rotate it, remove defaults, inject from a secret store.
* **Actuator exposed without auth:** `prometheus`, `metrics`, `circuitbreakers`, `health` with `show-details: always`. `backend/nginx/nginx.conf` proxies `/actuator/` and Swagger to the internet.
* `server.error.include-message: always` leaks exception text to clients.
* `app.rate-limit.requests-per-minute` is configured but **not enforced** anywhere.
* `X-Trace-Id` is accepted from the client unvalidated and written to logs (log injection, unbounded length).
* CORS is configurable (good); with `*` it is acceptable only because no credentials are used.
* Positives: non-root containers, backend internal-only in the Azure design, no secrets in the GitHub workflow, least-privilege service principal scoped to one resource group.

### 5.5 Testing

**Highlights (measured)**
* Backend: **281 tests, 0 failures, 95.47% instruction coverage, 77.12% branch coverage** (JaCoCo).
* Real-data planner tests against the bundled GTFS, including regression tests for each planner bug fixed.
* Deterministic E2E kit: mock feed server emitting real protobuf; **76 API checks (Live), 39 (Mock)**, including a simulated outage of both upstreams: LIVE → STALE → MOCK → recovery for subway and bus, and the bus circuit breaker opening and closing.
* Route-planning dataset: **67 checks** with structural invariants (score formula, sort order, unique routes, coordinates in NYC).
* Frontend: **53 tests** (reducer, VehicleList, AlertBanner, formatters).

**Weaknesses**
* **No BDD** although the brief asks for it and Cucumber is already a dependency.
* Tests written after the code (TDD is claimed in docs but not evidenced in history).
* Frontend gaps: no tests for `MapPage`, `RoutePlannerPage`, `useTransitData` polling, or `apiService` interceptors.
* No concurrency test for the cache (it would have exposed the race), no contract tests against real feed samples.
* The planning dataset was never shown to fail on a broken planner (the mutation check did not complete).

### 5.6 Observability

* Structured JSON logs (logstash encoder) with MDC keys `traceId`, `city`, `routeId`.
* Trace id created in the browser (`X-Trace-Id`), echoed by the backend, present in every log line.
* Actuator health and readiness, Prometheus endpoint, Resilience4j circuit-breaker health and events.
* Gaps: no custom business metrics (fallback rate per source, feed age, planner latency histogram), no SLOs written down (the brief's Option B asks for them).

### 5.7 DevOps

* Multi-stage Dockerfiles, non-root user, container-aware JVM flags, healthchecks. Images: backend 444 MB, frontend 75 MB.
* Profiles per environment, compose overlays, Prometheus config, GitHub Actions deploy to Azure Container Apps.
* `Jenkinsfile` references a SonarQube server, a Cucumber HTML report and an OWASP plugin that do not exist in this repo; the backend-only pipeline would fail at those stages.
* `docker-compose.prod.yml` mounts `nginx/nginx.prod.conf` and `nginx/certs`, **neither exists**; it also sets `replicas: 2` despite in-memory state.

### 5.8 Frontend

**Highlights**
* React 18 + TypeScript strict + Vite + Tailwind; lazy-loaded pages with `Suspense`; `ErrorBoundary` with retry.
* Global state with `Context + useReducer` (no Redux, appropriate for the state size).
* Polling every 30 s with interval cleanup on unmount and query change; paused by the offline toggle.
* Axios instance with base URL, 10 s timeout, trace-id interceptor and error normalisation.
* Leaflet map with selection fly-to and next-stop highlight; dedicated subway timeline view because there is no GPS.
* Route planner with debounced stop autocomplete and a route map.

**Weaknesses**
* `RoutePlannerPage` uses raw `axios`, bypassing the shared client (no trace id, no error normalisation) and redefines its own types.
* Offline toggle only pauses polling; it does not request cached data from the server.
* Duplicate notifications on every poll; ETA sorted as text.
* `DashboardPage` `useEffect` has missing dependencies; `crypto.randomUUID` requires a secure context (HTTPS or localhost).
* Unused `RouteAlternatives` component.

---

## 6. Performance (measured on this laptop, warm JVM, HTTP included)

| Planner request | Median | Max |
|-----------------|-------:|----:|
| Direct, short (`L08 → L03`) | 11 ms | 11 ms |
| Direct, full line (`101 → 142`) | 11 ms | 17 ms |
| Walking transfer only (`127 → 725`) | 11 ms | 13 ms |
| One transfer, short (`L03 → 127`) | 12 ms | 13 ms |
| One transfer, long (`101 → D43`) | 25 ms | 33 ms |
| One transfer, long (`701 → D43`) | 16 ms | 68 ms |
| No answer (`H11 → 701`) | 15 ms | 16 ms |

| Runtime | Value |
|---------|------:|
| Startup (GTFS load included) | 8.0 s |
| Heap used after load | 97 MB |
| Process working set | 353 MB |

These are honest "benchmarks" you can quote. They are not a load test: no concurrency, single machine.

---

## 7. Changes made during the review sessions (know these, you will be asked "why")

| Change | Reason |
|--------|--------|
| Nearby stops: nearest first, one per station, cap 10 (was the first 5 found in hash order) | `127 → 725`, 27 m apart, returned nothing |
| `transfers.txt` loaded and used, with official walking times | Comment claimed it; code never loaded it |
| Cumulative schedule per stop pattern; any stop pair has a time | Times existed only for adjacent stops; `101 → 142` was 77 min, now 58 |
| One timetable per distinct stop pattern (was one per terminal) | An overnight pattern hid the daytime 3 train: 23 min north vs 10 south, now 10 both ways |
| Detour filter, fastest transfer per route pair, scan every stop (was every 3rd) | `L03 → 127` offered an 82 min detour |
| Exact route match for live delay in the planner | Subway `B` inherited bus `B63` delay through prefix matching |
| `FX`, `6X`, `7X`, `GS`, `FS` detected as subway | They were labelled BUS |
| Sorted transfer sets (`TreeSet`) | Tied answers changed between restarts |
| 400 instead of 500 for blank params and invalid enums | Spec requires 400 on bad input |
| Live Map shows subway icons | `MapPage` never passed `isSubway` |
| nginx config templated, `.dockerignore` files, GitHub Actions deploy | Azure deployment |

---

## 8. What would raise the score to 8+ (priority order)

0. Commit and push the planner, the two new controllers and the tests (see the note in section 1).
1. ~~Fix the cache race~~ done.
2. Secure or hide Actuator; set `include-message: never`. (Key rotation skipped by choice.)
3. ~~Make the circuit breaker real; record bus freshness only on success~~ done.
4. Delete or clearly deprecate `RoutePlannerService` and the other dead code; align the design documents with the single-service reality.
5. Machine-readable ETA (`etaSeconds`, `arrivalTime`) next to the display text.
6. Add departure-time awareness and calendar filtering to the planner, or rename it honestly and state the limit.
7. A handful of Cucumber scenarios for the alert rules and the fallback chain (cheap, closes a stated requirement).
8. Externalise state (Redis) or pin to one replica explicitly, and document why.

---

## 9. Facts worth memorising

* 29 subway routes, 1,485 indexed stop ids, 11,425 bus stops, 613 official transfers, 563,534 stop-time rows streamed at startup.
* Cache: 30 s fresh, 300 s stale, LRU 1,000 entries, ReadWriteLock.
* Bus fetch every 60 s; data "fresh" for 90 s.
* Circuit breaker: window 10, 50% failure, 30 s open, 2 half-open calls; retry 3 × 500 ms on IO errors.
* Alert thresholds: delay > 15 (DELAY), stopped and delay > 5 (DISRUPTION), occupancy FULL / STANDING_ROOM / CRUSHED (CROWDING).
* Planner score: `travel + 5 × transfers + liveDelay + 10 if disrupted`; proximity 300 m; detour 1.6× or +1 km; top 5.
* Tests: 286 backend (95.59% instructions, 77.71% branches), 53 frontend, 76 E2E checks, 67 route-planning checks.
* Circuit breakers: `transitApi` (MTA, annotation on a public method) and `transitLand` (bus, programmatic, window 10, min 6 calls, 50%, 30 s open, 3 half-open calls = one fetch cycle).

---

## 10. Fixes applied after the review (with evidence)

Each fix started with a test that **failed on the old code**, then the fix, then the full suite (286 tests) and the E2E kit (76 checks) passed.

### 10.1 Cache data race (`InMemoryCacheService`)

* **Change:** `get()` and `getStale()` take the **write** lock instead of the read lock; class Javadoc explains why.
* **Evidence:** `InMemoryCacheServiceConcurrencyTest` runs 8 threads × 200,000 reads over 64 keys, then walks the map's internal linked list. On the old code it failed in both completed runs: **129** and **49** entries walked for a map of **64** (duplicated / lost nodes). After the fix it passes.
* **Trade-off to explain:** reads are now serialised. At this scale (one lookup per request, microseconds under the lock) that costs nothing measurable; the alternative (`ConcurrentHashMap` with approximate LRU) is more code for no visible gain. Keeping `ReadWriteLock` still lets `size()` run concurrently.

### 10.2 Circuit breaker that never ran (`TransitLandFeedFetcher`)

* **Change:** removed `@CircuitBreaker` from the private `fetchAllFeeds`. Every Transit.land HTTP call now goes through one helper, `downloadFeed()`, which uses `circuitBreaker.executeSupplier(...)` from an injected `CircuitBreakerRegistry`. Own instance `transitLand` in `application.yml`, separate from MTA's `transitApi`, so one provider's outage does not block the other.
* **Why programmatic:** Spring AOP proxies only intercept public methods called from another bean; this call is private and from inside the class. Programmatic use also lets the three feed calls be guarded individually.
* **Config reasoning:** one fetch = 3 calls, so `minimumNumberOfCalls: 6` judges two fetch cycles, and `permittedNumberOfCallsInHalfOpenState: 3` is exactly one probe cycle.
* **Evidence:** `openCircuitBreaker_stopsCallingTransitLand` (two fetches against a failing upstream): old code made **6** HTTP calls, fixed code **3**. In the E2E outage the actuator recorded `CLOSED_TO_OPEN`, then 30 s later `OPEN_TO_HALF_OPEN` and `HALF_OPEN_TO_CLOSED`, with **46** calls rejected without touching the network.

### 10.3 Stale bus data served as LIVE (`TransitLandFeedFetcher`, `TransitDataService`)

* **Change in the fetcher:** each feed fetch returns `null` on failure. The freshness timestamp (renamed `lastSuccessfulFetch`) moves **only** when the vehicle fetch succeeded. A successful empty feed replaces the snapshot; a failed alert fetch keeps the previous alerts instead of wiping them (a second bug found while fixing this one). Freshness window is configurable: `app.transit-api.transit-land.max-age-seconds` (default 90).
* **Change in the service:** if the city is still not fresh after the on-demand fetch, `fetchFromTransitLand` throws `TransitApiException`, so the normal chain runs: stale cache with a warning, then mock.
* **Evidence:** three fetcher tests and one service test failed on the old code (freshness refreshed by a failure, alerts wiped, empty feed ignored, old snapshot returned as LIVE and cached). E2E now switches off both upstreams: bus `M15` becomes **STALE** with the warning, never-cached `M14` becomes **MOCK**, and both recover to LIVE once the breaker lets a probe through.
* **Trade-off to explain:** while a city is not fresh, every bus request for it attempts a fetch. The circuit breaker is what keeps that from hammering a dead upstream.

---

## 11. RAPTOR: what the real algorithm does and what we are missing

### 11.1 RAPTOR in one paragraph

RAPTOR (Round-bAsed Public Transit Optimized Router, Delling, Pajor and Werneck, Microsoft Research, 2012) answers "leaving stop S at time τ, how do I reach T earliest, for each number of transfers". It needs no graph and no priority queue. Data: **routes = trip patterns** (trips with an identical stop sequence), each with its trips sorted by departure; for each stop, the routes serving it; footpaths between nearby stops. Round *k* keeps `arrival[k][stop]`. In each round it takes the stops improved in the previous round, collects the routes through them, and scans each route **once** from the earliest improved stop: at each stop it "hops on" the **earliest trip it can still catch** (`et(route, stop)` with a binary search), then propagates that trip's arrival times to later stops. After the scan it relaxes footpaths. Round *k* = at most *k−1* transfers. It stops when a round improves nothing. Result: a **Pareto set** (earliest arrival for 0, 1, 2… transfers). Cost per query is linear in the timetable size scanned, typically milliseconds for a city.

### 11.2 Gap analysis

| # | Real RAPTOR | Ours today | Effect | Fix | Effort |
|---|-------------|------------|--------|-----|--------|
| R1 | **Time-dependent**: input is a departure time, output is an arrival time | No departure time. Uses the shortest ride duration over representative trips | Ignores waiting. At 01:00 the G runs about every 10 min, and the 42 St shuttle (GS) not at all, yet both look the same as at 08:00 | Keep **every** trip per pattern as sorted primitive `int[]` arrays; add `departureTime` to the API | M |
| R2 | **Earliest catchable trip** `et(r, p)` per route and stop | Not modelled | No "wait 4 min for the next train" | Binary search over the departures at that stop in the pattern | S (once R1 exists) |
| R3 | **Routes are trip patterns** (one fixed stop order) | Route `L` = one merged list of all its patterns, both directions | Scan order is not travel order, so a correct RAPTOR scan is impossible on this structure | Index per pattern: the data has **218** distinct (route, stop pattern) combinations | S |
| R4 | **K rounds**, transfers bounded by K (usually 3 to 5) | Hard-coded round 0 (direct) and round 1 (one transfer) | `H11 → 701` (Far Rockaway → Flushing) has no answer | Loop over rounds with a "marked stops" set | M |
| R5 | **Service calendar**: only trips running on the query date | Ignored; the first trip per pattern happens to be a Saturday trip | Wrong service day. Also the bundled feed is valid **2026-05-26 to 2026-09-07**, so on today's date a calendar-aware planner would find **no** service | Filter by `calendar.txt` + `calendar_dates.txt` (3 service ids, 4 exception rows); fall back to the matching weekday when the feed is expired, and say so | S |
| R6 | **Footpaths precomputed** with walking time from distance | Nearby stops found per request by a linear scan; flat 3 min for non-official transfers | Wasted work per query; 20 m and 290 m cost the same | Precompute once at load: `transfers.txt` + stops ≤ 300 m, `time = distance / 1.2 m/s + 60 s` | S |
| R7 | **Pareto output** on (arrival time, transfers) | One ad-hoc score: `travel + 5·transfers + delay + 10·disrupted` | Can rank a dominated option above a better one | Compute the Pareto set, then apply the score only to order it for display | S |
| R8 | **Pruning**: local (stop already reached earlier) and target (cannot beat best arrival at T) | Detour ellipse only | Fine now, matters with K > 2 | Comes with R4 | S |
| R9 | **Real-time RAPTOR**: apply each trip's live delay to its stop times | One number per route (max delay of any vehicle) added to the score | One late bus penalises every bus on the route; subway live delays never reach the planner | Feed MTA TripUpdates and Transit.land delays into per-trip offsets | M |
| R10 | Needs **bus static GTFS** (trips, stop_times) | Bus topology learned from live vehicle positions; times from straight-line distance | Bus legs are unordered and approximate, and empty after a restart | Load MTA bus GTFS per borough (much larger than subway; check memory first) | L |

Effort: S = under half a day, M = about a day, L = several days.

### 11.3 Recommended order if you implement it

1. **R3 + R1 + R2**: per-pattern timetables with all trips, `et()` lookup, and a departure time on the API. This alone makes it a genuine time-dependent planner.
2. **R4 + R8**: the round loop with marked stops and pruning. At this point the name "RAPTOR" is accurate.
3. **R5 + R6**: calendar filter and precomputed footpaths (both small).
4. **R7**: Pareto output, score only for display order.
5. **R9**, then **R10**: live delays, then bus static data.

**Memory check for step 1 (estimate):** 563,533 stop-time rows × (stop index + time as two `int`s) ≈ 4.5 MB of primitive arrays, small next to the current 97 MB heap. Using objects per row instead would cost roughly ten times more, which is why RAPTOR implementations use flat arrays.

### 11.4 How to describe the current planner honestly in the interview

"It's a **two-round, time-independent** planner on real GTFS. Round 0 intersects the routes at both stops; round 1 enumerates one transfer through official transfers or stations within 300 m, pruned by a detour ellipse. Ride times come from the published schedule. It doesn't model departure time or waiting, so it answers 'how long is the ride', not 'when will I arrive'. Turning it into real RAPTOR means indexing per trip pattern with all trips sorted by departure, adding the earliest-catchable-trip lookup, and looping rounds over marked stops. I scoped it this way because the brief graded Option A, resilience, and the planner had to be fast and correct on real data first."
