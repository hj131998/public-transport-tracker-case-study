# Backend Code Guide — Line by Line (Document 2 of 3)

> **Purpose:** Explain every backend class, why each implementation choice was made, and the design tradeoffs. Read top-to-bottom to master the Spring Boot BFF. Package root: `com.tracker`.

## Package map

```
com.tracker
├── TransportTrackerApplication      # main entry point
├── cache/          CacheService, CacheEntry, InMemoryCacheService
├── client/         data-source clients (Transit.land, MTA, mock) + proto parsing
│   └── proto/      GtfsRealtimeParser, MtaFeedRegistry, StopNameResolver
├── config/         AppConfig, WebClientConfig, WebConfig, OpenApiConfig
├── controller/     TransitController, RoutePlannerController, StopSearchController, HealthController
├── exception/      GlobalExceptionHandler (+ 2 custom exceptions)
├── filter/         RequestLoggingFilter
├── model/          DTOs (VehiclePosition, TransitResponse, Alert, ...) + enums
├── planner/        RouteStopIndex, RoutePlannerEngine, RouteOption
└── service/        TransitAggregatorService, TransitDataService, AlertService, RoutePlannerService
```

Request layering: **Controller → Aggregator → (DataService | AlertService | PlannerEngine) → (Cache | Clients) → External APIs**.

---

## 1. Application entry point

### `TransportTrackerApplication.java`
```java
@SpringBootApplication
@EnableScheduling
public class TransportTrackerApplication {
    public static void main(String[] args) {
        SpringApplication.run(TransportTrackerApplication.class, args);
    }
}
```
- `@SpringBootApplication` = `@Configuration` + `@EnableAutoConfiguration` + `@ComponentScan`. Scans `com.tracker.*` for beans.
- `@EnableScheduling` — **critical**: without it, the `@Scheduled` 60-second bus feed poll in `TransitLandFeedFetcher` never runs. This one annotation is what makes the background fetcher tick.

---

## 2. Configuration layer (`config/`)

### `AppConfig.java` — typed configuration
```java
@Data @Configuration @ConfigurationProperties(prefix = "app")
public class AppConfig { ... }
```
- `@ConfigurationProperties(prefix = "app")` binds the `app.*` block of `application.yml` into a strongly-typed object tree (`Cache`, `TransitApi`, `Cors`, `RateLimit`). **Why over `@Value` everywhere?** Type safety, IDE autocomplete, one place to see all tunables, and nested grouping. `@Value` is fine for one-off scalars but gets unwieldy for a config tree.
- `@Data` (Lombok) generates getters/setters — required because `@ConfigurationProperties` binds via setters.
- `dataSourceMode` default `"LIVE"` — the master switch for the fallback strategy (LIVE/CACHED/STALE/MOCK).
- Nested static classes (`Cache`, `TransitApi.ApiSource`, ...) mirror the YAML hierarchy exactly.

### `WebClientConfig.java` — the shared reactive HTTP client
```java
HttpClient httpClient = HttpClient.create()
    .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 30000)
    .doOnConnected(conn -> conn
        .addHandlerLast(new ReadTimeoutHandler(60, TimeUnit.SECONDS))
        .addHandlerLast(new WriteTimeoutHandler(30, TimeUnit.SECONDS)));
```
- **This class is the fix for the single biggest bug in the project.** The default Netty read timeout (10s) and default WebClient in-memory buffer (256KB) were both too small for Transit.land's ~10MB `trip_updates.json`. Symptoms were 200-OK-then-timeout and body-decode failures.
- `CONNECT_TIMEOUT_MILLIS = 30000` — how long to wait to establish a TCP connection.
- `ReadTimeoutHandler(60s)` — how long to wait for response bytes. Big feeds are slow to stream, so 60s.
- `MAX_BUFFER_SIZE = 16MB` (`maxInMemorySize`) — the whole JSON body is buffered in memory before decoding; 16MB comfortably holds the largest feed.
- Two beans: a reusable `ReactorClientHttpConnector` (the timeouts/connection config) and a `WebClient.Builder`. **Note:** clients that need per-client settings (Transit.land needs the `apikey` header + base URL + the 16MB codec) build their own `WebClient` from the shared *connector* rather than the builder — see `TransitLandFeedFetcher` and `MtaApiClient` constructors.

### `WebConfig.java` — CORS
- Implements `WebMvcConfigurer.addCorsMappings`. Allows the configured origins (default `http://localhost:3000`) to hit `/api/**` with GET/POST/PUT/DELETE/OPTIONS. `maxAge(3600)` caches the preflight for an hour. Origins come from `AppConfig` so they're env-driven.

### `OpenApiConfig.java` — Swagger metadata
- Declares one `OpenAPI` bean with title/description/version/servers. Powers the `/swagger-ui.html` UI. Pure documentation; no runtime behavior.

---

## 3. Cache layer (`cache/`)

### `CacheService.java` — the interface
```java
public interface CacheService {
    <T> void put(String key, T value);
    <T> Optional<T> get(String key, Class<T> type);
    <T> Optional<T> getStale(String key, Class<T> type);
    void evict(String key);
    int size();
}
```
- **Why an interface?** Dependency inversion. Services depend on `CacheService`, not the concrete map. Swapping to Redis later means one new implementation, zero service changes.
- `get` vs `getStale` — the same entry can be "fresh" (within 30s TTL) or "stale-but-usable" (within 300s stale TTL). Two methods, two TTLs, one store. This is what enables the STALE fallback tier.
- `Class<T> type` parameter — used for a safe `type.cast()` on read, avoiding scattered unchecked casts.

### `CacheEntry.java` — a timestamped value
```java
@Getter public class CacheEntry<T> {
    private final T data;
    private final Instant createdAt = Instant.now();  // set in ctor
    public boolean isExpired(int ttlSeconds) { ... }
    public long ageSeconds() { ... }
}
```
- Immutable wrapper storing the value + creation time. `isExpired(ttl)` is parameterized so the *same* entry answers both "fresh?" (30s) and "stale?" (300s) depending on which TTL you pass. Generic `<T>` so it holds any cached type.

### `InMemoryCacheService.java` — LRU + TTL implementation
```java
this.store = new LinkedHashMap<>(maxSize, 0.75f, true) {
    @Override protected boolean removeEldestEntry(Map.Entry<...> eldest) {
        return size() > maxSize;
    }
};
```
- **Why `LinkedHashMap` with access-order = `true`?** It gives free **LRU** eviction. The third constructor arg `true` means "reorder on access", and overriding `removeEldestEntry` auto-evicts the least-recently-used entry once `size() > maxSize`. A plain `HashMap` has no ordering; a `TreeMap` orders by key not by access. This is the idiomatic Java LRU.
- **Why a `ReentrantReadWriteLock`?** `LinkedHashMap` is **not** thread-safe, and access-order mode mutates the map even on `get()`. Multiple request threads + the scheduler touch the cache concurrently. A read/write lock lets many readers in parallel but serializes writes — better throughput than `synchronized` when reads dominate (which they do).
- `get()` returns empty if the entry is missing OR older than `ttlSeconds` (30s). `getStale()` uses `staleTtlSeconds` (300s). `type.cast()` gives a checked cast.
- `@Scheduled(fixedDelayString = "...300}000")` `evictExpired()` — a janitor that periodically purges entries past the stale TTL so the map doesn't grow unbounded between LRU evictions. The `}000` suffix turns 300 into 300000ms.

---

## 4. Model layer (`model/`)

**Design theme:** DTOs are immutable value objects built with the Lombok builder pattern.

### `VehiclePosition.java`
```java
@Value @Builder
public class VehiclePosition {
    String vehicleId; double lat, lon; String nextStop, eta;
    CrowdingLevel crowding; int delayMinutes; boolean disrupted;
    double nextStopLat, nextStopLon;
}
```
- `@Value` (Lombok) = final fields + getters + all-args ctor + `equals`/`hashCode`/`toString`, and makes the class immutable. **Why immutable?** These flow through caches and across threads; immutability removes a whole class of concurrency bugs.
- `@Builder` — readable construction (`VehiclePosition.builder().vehicleId(..).lat(..).build()`), especially valuable with 10 fields where positional constructors are error-prone.
- `nextStopLat/Lon` were added specifically so the frontend can drop a "📍 next stop" marker on the map when a vehicle is selected.

### `TransitResponse.java` — the aggregated response
```java
@Value @Builder @JsonInclude(JsonInclude.Include.NON_NULL)
public class TransitResponse {
    String routeId, city; DataSource dataSource; int cacheAgeSeconds;
    boolean offline; String warning;
    @Singular List<VehiclePosition> vehicles;
    @Singular List<Alert> alerts;
    RoutePlan routePlan;
    Map<String, HateoasLink> links;
    @Value @Builder public static class HateoasLink { String href; }
}
```
- `@JsonInclude(NON_NULL)` — omit null fields from JSON (e.g. `routePlan` is always null now, so it disappears from the payload; keeps responses lean).
- `@Singular` — lets the builder add list items one at a time (`.vehicle(v)`) or a whole collection; generates immutable lists.
- `links` implements **HATEOAS** — the response tells the client what related actions exist (self / vehicles / alerts / alternatives) so the frontend isn't hardcoding URL shapes.
- `cacheAgeSeconds` is present but never populated (known cosmetic gap).

### `Alert.java`, `RoutePlan.java`, `Route.java`, `Stop.java`
- All `@Value @Builder` immutable DTOs. `Alert` has `@Builder.Default Instant generatedAt = Instant.now()` so a timestamp is auto-set if not supplied. `RoutePlan`/`Route`/`Stop` form the DTO tree for the *legacy* planning path (`RoutePlannerService`) — not the active `RouteOption` path.

### `enums/`
- `TransitMode` {BUS, SUBWAY} — drives source dispatch. `DataSource` {LIVE, CACHED, STALE, MOCK} — surfaced to the UI badge. `CrowdingLevel` {LOW, MEDIUM, HIGH}, `AlertType` {DELAY, DISRUPTION, CROWDING, WEATHER}, `Severity` {LOW, MEDIUM, HIGH}. Enums (not strings) give compile-time safety and exhaustive `switch`.

### `planner/RouteOption.java`
```java
@Data public class RouteOption { String type; int transfers; ... int score; }
```
- **Why `@Data` (mutable) here and `@Value` (immutable) elsewhere?** The planner builds an option incrementally (set type, then legs, then coords, then score in a separate scoring pass), so mutability is convenient and the object never leaves a single thread. It carries origin/dest/transfer names + coordinates so the frontend can draw the route on a map, plus `score` (lower = better).

---

## 5. Controller layer (`controller/`)

### `TransitController.java` — main REST surface
```java
@RestController @RequestMapping("/api/v1") @Validated
public class TransitController {
    private final TransitAggregatorService aggregatorService;  // constructor-injected via @RequiredArgsConstructor
```
- `@RestController` = `@Controller` + `@ResponseBody` (return values serialize straight to JSON). `@RequestMapping("/api/v1")` versions the API at the path level.
- `@Validated` at class level + `@NotBlank`/`@RequestParam` on params enables bean validation; a blank `city` triggers a 400 handled by `GlobalExceptionHandler`.
- **Constructor injection** (via Lombok `@RequiredArgsConstructor` generating a ctor for the `final` field). Preferred over field `@Autowired` because it makes dependencies explicit, supports `final`, and is trivially testable.

Endpoints:
- `GET /transit?city&route&mode` → `aggregatorService.aggregate(...)` — **the one the frontend actually uses.** `mode` defaults to `BUS` via `@RequestParam(defaultValue="BUS")`. Spring auto-converts the string to the `TransitMode` enum.
- `GET /transit/{routeId}/vehicles`, `GET /transit/{routeId}/alerts` — lighter single-concern endpoints (exposed, not currently called by the UI).
- `GET /routes/plan`, `GET /routes/{routeId}/alternatives` — the **legacy** planning path that returns the mocked-ish `RoutePlan`. Superseded by `RoutePlannerController`.

### `RoutePlannerController.java` — the real planner API
```java
@RestController @RequestMapping("/api/v1/planner")
public ResponseEntity<List<RouteOption>> planRoute(
        @RequestParam @NotBlank String fromStopId,
        @RequestParam @NotBlank String toStopId) {
    return ResponseEntity.ok(plannerEngine.planRoute(fromStopId, toStopId));
}
```
- Thin controller — validates inputs, delegates to `RoutePlannerEngine`, returns ranked `RouteOption`s. This is what `RoutePlannerPage` on the frontend calls.

### `StopSearchController.java` — autocomplete
```java
@GetMapping("/search")
public ResponseEntity<List<StopResult>> searchStops(@RequestParam String q,
        @RequestParam(defaultValue = "10") int limit) {
    if (q == null || q.trim().length() < 2) return ResponseEntity.ok(List.of());
    return ResponseEntity.ok(stopNameResolver.searchStops(q.trim().toUpperCase(), limit));
}
```
- Guards against wasteful 1-char searches (returns empty until ≥2 chars). Delegates to `StopNameResolver.searchStops`. `StopResult` is a `record` (id, name, lat, lon) — records are perfect for immutable data carriers and give `equals`/`hashCode`/accessors for free.

### `HealthController.java`
- `/health` (liveness, always UP) and `/health/ready` (readiness, reports cache size). Complements Spring Actuator's own health endpoints; these are simple app-defined checks.

---

## 6. Service layer (`service/`) — the orchestration core

### `TransitAggregatorService.java` — the conductor
```java
public TransitResponse aggregate(String city, String routeId, TransitMode mode) {
    MDC.put("city", city); MDC.put("routeId", routeId);
    try {
        FetchResult result = transitDataService.fetchVehicles(city, routeId, mode);
        List<Alert> alerts;
        if (result.offline()) {
            alerts = mockDataProvider.getMockAlerts();
        } else {
            alerts = new ArrayList<>(alertService.evaluate(result.vehicles())); // conditional
            alerts.addAll(buildAgencyAlerts(city, routeId));                     // + real agency
        }
        return TransitResponse.builder()
            .city(city).routeId(routeId)
            .dataSource(result.dataSource()).offline(result.offline()).warning(result.warning())
            .vehicles(result.vehicles()).alerts(alerts)
            .links(buildLinks(city, routeId)).build();
    } finally { MDC.remove("city"); MDC.remove("routeId"); }
}
```
- **Single responsibility: orchestration.** It calls the data service for vehicles, then composes alerts from **two** sources (conditional + agency), then assembles the final DTO with HATEOAS links. It contains no fetching or parsing logic itself.
- **`MDC` (Mapped Diagnostic Context)** — puts `city`/`routeId` into the logging context so every log line during this request is tagged with them (great for tracing in structured JSON logs). The `finally` block **must** clean up MDC to avoid leaking context to the next request on a reused thread.
- If `offline` (mock tier), it short-circuits to mock alerts — no point deriving conditional alerts from mock vehicles.
- `buildAgencyAlerts` maps `TransitLandFeedFetcher.AgencyAlert` → the domain `Alert` (type DISRUPTION). `buildLinks` constructs the HATEOAS map.
- `planRoute(city, from, to)` here is the **legacy** path (delegates to `RoutePlannerService`, or mock plan when offline). Note it passes a stop where a routeId is semantically expected — a known smell in the unused path.

### `TransitDataService.java` — source dispatch + fallback chain
```java
public FetchResult fetchVehicles(String city, String routeId, TransitMode mode) {
    String modeStr = appConfig.getDataSourceMode().toUpperCase();
    String cacheKey = "transit:vehicles:" + city + ":" + routeId + ":" + mode;
    return switch (modeStr) {
        case "MOCK"   -> serveMock(city, routeId);
        case "CACHED" -> serveCachedOnly(cacheKey, city, routeId);
        case "STALE"  -> serveStaleOnly(cacheKey, city, routeId);
        default       -> serveLive(cacheKey, city, routeId, mode);
    };
}
```
- **Two-dimensional decision.** First dimension: the configured `dataSourceMode` (LIVE/CACHED/STALE/MOCK) picks the overall strategy via a `switch` expression. Second dimension (inside LIVE): the `TransitMode` picks the source.
- **`serveLive` is the heart of the resilience story:**
  1. Try **fresh cache** → return `CACHED`.
  2. Else fetch from the mode-appropriate source: `BUS → TransitLandFeedFetcher` (index lookup), `SUBWAY → MtaApiClient` (protobuf). A non-empty result is cached and returned as `LIVE`.
  3. On failure/empty → try **stale cache** → return `STALE` + a warning string.
  4. Last resort → **mock** + `offline=true`.
- **Why mode-based `switch` dispatch instead of the old "provider chain"?** Earlier iterations chained ordered `TransitDataProvider`s and asked each "do you support this?". That was replaced because for NYC the mode *deterministically* selects the source (buses are never in the MTA subway feed and vice-versa). Direct dispatch is simpler, faster, and removes ambiguous ordering. (`TransitLandClient`/`TransitDataProvider` remain as vestigial abstraction.)
- The `cacheKey` includes `mode` so bus and subway data for the same route never collide.
- `FetchResult` is a nested `record` bundling `(vehicles, dataSource, offline, warning)` — a clean multi-value return.

### `AlertService.java` — conditional (rule-based) alerts
```java
public List<Alert> evaluate(List<VehiclePosition> vehicles) {
    boolean hasDisruption   = vehicles.stream().anyMatch(VehiclePosition::isDisrupted);
    boolean hasHighCrowding = vehicles.stream().anyMatch(v -> v.getCrowding() == CrowdingLevel.HIGH);
    int maxDelay            = vehicles.stream().mapToInt(VehiclePosition::getDelayMinutes).max().orElse(0);
    checkDelay(maxDelay).ifPresent(alerts::add);
    checkDisruption(hasDisruption).ifPresent(alerts::add);
    checkCrowding(hasHighCrowding).ifPresent(alerts::add);
    return alerts;
}
```
- Turns raw vehicle telemetry into human alerts using thresholds: delay > 15 min → HIGH DELAY; any disrupted → HIGH DISRUPTION; any HIGH crowding → MEDIUM CROWDING.
- Each `check*` returns `Optional<Alert>` and is added only `ifPresent` — a clean way to conditionally emit without null checks. Streams give concise aggregation (`anyMatch`, `max`).
- The `evaluate(vehicles, weatherImpact)` overload shows extensibility (a weather rule) if external weather context were available.

### `RoutePlannerService.java` — legacy planner (kept, unused by UI)
- Builds a `RoutePlan` (primary + alternatives) using live vehicle delays to estimate journey time. It's the older, coarser planner that predates `RoutePlannerEngine`. Documented here for completeness; the active planner is in the `planner/` package.

---

## 7. Client layer (`client/`) — talking to the outside world

### `TransitDataProvider.java` — the (now vestigial) provider interface
```java
public interface TransitDataProvider {
    List<VehiclePosition> fetchVehicles(String city, String routeId);
    boolean supports(String city);
}
```
- Was the contract for the old provider-chain design (`@Order`ed beans, `supports()` negotiation). `MtaApiClient` and `TransitLandClient` still implement it, but `TransitDataService` now dispatches by mode directly, so `supports()` isn't used for routing anymore.

### `TransitLandFeedFetcher.java` — the background bus engine (most important client)

**Constructor** builds a *dedicated* `WebClient`:
```java
this.webClient = WebClient.builder()
    .clientConnector(connector)                 // shared timeouts from WebClientConfig
    .baseUrl(baseUrl)
    .defaultHeader("apikey", apiKey)            // Transit.land wants the key as a header
    .codecs(c -> c.defaultCodecs().maxInMemorySize(16 * 1024 * 1024))  // 16MB for big feeds
    .build();
```
- Reuses the shared connector (timeouts) but adds base URL, the `apikey` header, and the 16MB buffer. **This per-client codec is essential** — the global builder isn't used here, so the buffer size must be set explicitly.

**In-memory indexes** (the whole point of this class):
```java
ConcurrentHashMap<String, Map<String, List<VehiclePosition>>> cityVehicleIndex;  // city -> route -> vehicles
ConcurrentHashMap<String, Map<String, List<AgencyAlert>>>     cityAlertIndex;    // city -> route -> alerts
ConcurrentHashMap<String, Instant>                            lastFetchTime;
```
- **Why `ConcurrentHashMap`?** The scheduler thread writes these while request threads read them simultaneously. `ConcurrentHashMap` gives lock-free reads and safe concurrent writes. Inner vehicle lists are `Collections.synchronizedList` because they're appended to during a build.
- `CITY_FEED_KEYS` maps city → Transit.land Onestop feed ID (`NYC → f-mta~nyc~rt~bustime`). NYC has a separate alerts feed (`f-mta~nyc~rt~alerts`).

**The scheduled poll:**
```java
@Scheduled(fixedDelay = 60_000, initialDelay = 5_000)
public void fetchNycFeeds() { fetchAllFeeds("NYC"); }
```
- `fixedDelay` (not `fixedRate`) → waits 60s **after** the previous run finishes, preventing overlap if a fetch is slow. `initialDelay = 5_000` lets the app finish starting before the first fetch.

**`fetchAllFeeds` — order matters:**
```java
Map<String,Integer> delayByTripId = fetchTripUpdates(feedKey, city);            // 1. delays first
Map<String,List<VehiclePosition>> vehicleIndex = fetchAndIndexVehicles(..., delayByTripId); // 2. enrich
Map<String,List<AgencyAlert>> alertIndex = fetchAndIndexAlerts(alertFeedKey, city);        // 3. alerts
```
- Trip updates are fetched **first** because vehicle enrichment needs the `tripId → delay` map to join delays onto vehicles. This ordering is a deliberate data-dependency.
- `@CircuitBreaker(name="transitApi")` wraps the whole thing — repeated upstream failures trip the breaker (config in `application.yml`: 50% failure rate over a 10-call window, 30s open).

**`fetchTripUpdates`** — parses `trip_updates.json` into `tripId → delaySeconds`. Note the **defensive key handling**: it checks both `tripUpdate` and `trip_update`, both `tripId` and `trip_id`, because Transit.land's JSON casing has varied. `extractDelayFromStopTimeUpdates` walks stop updates and takes the first departure/arrival delay found.

**`fetchAndIndexVehicles`** — the enrichment step:
- Extracts `routeId`, lat/lon (skips 0,0), joins delay by `tripId`, resolves `stopId → name` via `StopNameResolver`, resolves next-stop coords, maps `occupancyStatus → CrowdingLevel`, computes an ETA string, and flags `disrupted` (STOPPED_AT + delay > 5 min). Builds a `VehiclePosition` and files it under its route.
- **Side effect worth noting:** `routeStopIndex.addRoute(routeId, List.of(stopId))` — this is how *bus* stops get registered into the planner's index at runtime (buses have no bundled static route data, so coverage is live-data-dependent).

**`fetchAndIndexAlerts`** — extracts alert header/description text (via `extractTranslationText`, which digs into the GTFS `translation[].text` structure), finds affected `routeId`s from `informedEntity`, and indexes each alert per route (or under `"__ALL__"` if route-agnostic).

**Public lookups** (`getVehiclesForRoute`, `getAlertsForRoute`) are O(1) map reads with case-insensitive and prefix-match fallbacks. `hasFreshData` compares `lastFetchTime` against a 90s max-age so `TransitDataService` can trigger an on-demand fetch if the scheduler data is stale.

**`AgencyAlert`** — a nested `record(message, header, fetchedAt)` for real agency advisories.

### `MtaApiClient.java` — subway protobuf client
```java
if (!feedRegistry.isSubwayRoute(routeId)) return List.of();   // buses never here
String feedPath = feedRegistry.getFeedPath(routeId);          // e.g. nyct%2Fgtfs-l
URI feedUri = URI.create(baseUrl + "/Dataservice/mtagtfsfeeds/" + feedPath);
byte[] feedBytes = webClient.get().uri(feedUri)
    .accept(MediaType.APPLICATION_OCTET_STREAM)
    .retrieve().bodyToMono(byte[].class)
    .timeout(Duration.ofSeconds(timeoutSeconds)).block();
List<VehiclePosition> vehicles = parser.parseFromTripUpdates(feedBytes, routeId);
if (vehicles.isEmpty()) vehicles = parser.parse(feedBytes, routeId);  // fallback
```
- **The `%2F` encoding subtlety** (a classic interview gotcha): MTA expects a literal `%2F` in the path. `WebClient.uri(String)` would double-encode it to `%252F`. Building an absolute `URI.create(baseUrl + ...)` preserves the pre-encoded `%2F` and also avoids a `localhost:80` fallback that a relative URI would cause.
- Fetches raw protobuf **bytes** (`bodyToMono(byte[].class)`), not JSON. `@CircuitBreaker` + `@Retry(maxAttempts=3)` guard the call.
- **Primary strategy `parseFromTripUpdates`** (positions inferred from stop times, since subway VehiclePosition entities lack GPS), with a **fallback** to standard VehiclePosition parsing if trip-update parsing yields nothing.

### `MockDataProvider.java`
- Returns hardcoded NYC vehicles/alerts/route-plan for the MOCK tier and offline fallback. Keeps the UI demonstrable with the external APIs completely down.

### `TransitLandClient.java`
- Thin `TransitDataProvider` wrapper that reads from `TransitLandFeedFetcher`'s index. **Vestigial** — `TransitDataService` calls the fetcher directly now, so this bean isn't wired into the request path. Kept as reference for the provider abstraction.

---

## 8. Protobuf & GTFS parsing (`client/proto/`)

### `MtaFeedRegistry.java` — route → feed mapping
```java
private static final Map<String, Integer> ROUTE_TO_FEED = Map.ofEntries(
    Map.entry("1",1), ... Map.entry("A",16), Map.entry("B",21), Map.entry("L",31), ...);
```
- **Why does this exist?** MTA doesn't publish one subway feed — it publishes one **per line group** (1234567S share a feed; ACE share one; BDFM; NQRW; L; G; JZ; SIR). To fetch train `L` you must hit the `gtfs-l` feed. This registry maps each route letter/number to its feed.
- `getFeedPath` returns `"nyct%2F" + feedName` (pre-encoded slash). `isSubwayRoute` lets `MtaApiClient` reject bus routes early. `Map.ofEntries` gives an immutable, allocation-once lookup.

### `StopNameResolver.java` — ID → name + coordinates
```java
@PostConstruct public void init() {
    loadStops("/gtfs-static/stops.txt");                 // subway
    loadStops("/gtfs-static/bus/stops_manhattan.txt");   // + 4 more boroughs
    ...
}
```
- **`@PostConstruct`** — runs once after the bean is constructed, loading all static GTFS `stops.txt` files (subway + 5 boroughs of buses) from the classpath into two `HashMap`s: `stopNames` (id → name) and `stopCoords` (id → [lat,lon]).
- **Why load at startup into a Map?** Stop data is static and read constantly (every vehicle resolution, every search). Loading once into an in-memory `HashMap` gives O(1) lookups with no per-request I/O. `HashMap` (not `ConcurrentHashMap`) is safe here because it's written only during single-threaded startup, then read-only.
- `resolve(stopId)` tries exact match, then strips the direction suffix (`L06N → L06`), then falls back to the raw ID — robust against the parent/child platform ID scheme (`101` parent, `101N`/`101S` platforms).
- `searchStops(query, limit)` powers autocomplete: case-insensitive contains-match, collects 3× the limit, then sorts (prefix matches first, then shorter names = more relevant), returns top `limit`. The `StopResult` record is built with coordinates so the frontend can map the chosen stop.
- The CSV parser reads the header to find `stop_id/stop_name/stop_lat/stop_lon` column indices (robust to column reordering), strips quotes from bus names, and skips 0,0 coordinates.

### `GtfsRealtimeParser.java` — protobuf → domain (the trickiest file)

**The core problem:** MTA extends standard GTFS-RT with NYC-specific proto2 **group-encoded extensions** (`nyct_trip_descriptor`, etc.). Standard `FeedMessage.parseFrom()` throws *"end-group tag did not match"* on these.

**The fix — lenient parsing:**
```java
private FeedMessage parseFeed(byte[] feedBytes) throws InvalidProtocolBufferException {
    try {
        return FeedMessage.parseFrom(feedBytes, ExtensionRegistryLite.getEmptyRegistry());
    } catch (InvalidProtocolBufferException e) {
        return FeedMessage.newBuilder()
            .mergeFrom(feedBytes, ExtensionRegistryLite.getEmptyRegistry())
            .buildPartial();   // tolerates missing required fields + unknown extensions
    }
}
```
- First try a strict parse; on failure, `mergeFrom().buildPartial()` parses as much as it can and skips unrecognized extension fields without throwing. `buildPartial` (vs `build`) is key because proto2 has *required* fields that partial/extension-heavy feeds may omit. This is why `pom.xml` pins protobuf **3.25.3** (has the discard-unknown-fields capability) over the bindings' bundled 3.16.1.

**`parseFromTripUpdates` — the position-inference algorithm (subway's whole trick):**
```java
for (StopTimeUpdate stu : stopUpdates) {
    long arrivalTime = stu.hasArrival() ? stu.getArrival().getTime() : 0;
    if (arrivalTime > nowEpoch) {
        if (!foundNext)        { nextStopId = stu.getStopId(); ...; foundNext = true; }
        else if (second==null) { secondStopId = stu.getStopId(); break; }
    } else {
        currentStopId = stu.getStopId();   // still in the past = last passed
    }
}
```
- For each train's `TripUpdate` (a list of upcoming stop arrival times), it finds the boundary between past and future arrivals: the **last past stop = current position**, the **first future stop = next stop**. The train is placed at the current stop's coordinates.
- **Same-station edge case:** if current and next resolve to the *same* station name (different N/S platform), it uses the **second** future stop for the ETA so the UI doesn't say "Next: [where you already are]".
- Builds a human label via `buildTrainLabel` (route + headsign + short trip id, e.g. `"L → 8 Av #136200"`), derives direction from the stop-ID suffix (N/S), and sets both current coords and next-stop coords (for the map marker).
- `getHeadsign(routeId, direction)` is a hardcoded lookup of each line's terminal stations per direction (from static GTFS `trip_headsign`) — turns `"L" + "N"` into `"8 Av"`.

**`parse` (standard path)** builds a `tripId → delay` index from TripUpdate entities, then maps VehiclePosition entities, joining delays. Used as the fallback when trip-update parsing is empty. `mapOccupancy` maps GTFS-RT `OccupancyStatus` → `CrowdingLevel`; `isDisrupted` flags STOPPED_AT + delay > 5 min.

---

## 9. Cross-cutting concerns

### `filter/RequestLoggingFilter.java`
```java
@Component @Order(1)
public class RequestLoggingFilter extends OncePerRequestFilter {
    protected void doFilterInternal(req, res, chain) {
        String traceId = req.getHeader("X-Trace-Id");
        if (traceId == null || traceId.isBlank()) traceId = UUID.randomUUID().toString();
        MDC.put("traceId", traceId);
        res.setHeader("X-Trace-Id", traceId);
        try { chain.doFilter(req, res); }
        finally { log.info("method={} uri={} status={} latencyMs={}", ...); MDC.clear(); }
    }
}
```
- **Distributed tracing seam.** Reuses the frontend-supplied `X-Trace-Id` (or mints one), stamps it into the MDC so *every* log line for the request carries it, echoes it back in the response header, and logs method/uri/status/latency once per request. `OncePerRequestFilter` guarantees it runs exactly once even with forwards. `@Order(1)` = runs early. `MDC.clear()` in `finally` prevents context leaking across pooled threads.

### `exception/GlobalExceptionHandler.java`
```java
@RestControllerAdvice
public class GlobalExceptionHandler {
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidation(...) { ... }   // 400
    @ExceptionHandler(Exception.class)
    public ProblemDetail handleGeneric(...) { ... }       // 500
}
```
- `@RestControllerAdvice` centralizes exception handling across all controllers — no try/catch clutter in endpoints.
- Returns **`ProblemDetail`** (RFC 7807 "problem+json"), the Spring 6 standard error format: `status`, `detail`, a `type` URI, plus a custom `timestamp`. The frontend's axios interceptor reads `.detail` from this.
- Handlers for validation (400), missing params (400), illegal args (400), the two custom exceptions (404 / 503 with `retryAfterSeconds`), and a catch-all (500). Ordered from specific → generic. `RouteNotFoundException`/`TransitApiException` are defined but not currently thrown (kept for the error contract).

---

## 10. Configuration file (`application.yml`) highlights

- `app.data-source-mode: ${DATA_SOURCE_MODE:LIVE}` — env-overridable master switch.
- `app.cache`: ttl 30s / stale-ttl 300s / max-size 1000 — the two-tier cache tuning.
- `app.transit-api.mta.base-url` + `timeout-seconds: 10`; `transit-land.base-url` + `api-key` (env-overridable) + `timeout-seconds: 60`.
- `resilience4j.circuitbreaker.transitApi`: sliding window 10, 50% failure threshold, 30s open, 2 half-open calls. `retry.transitApi`: 3 attempts, 500ms wait, retries IOException / WebClientRequestException.
- `management.endpoints`: exposes health/info/metrics/prometheus/circuitbreakers for observability.

---

## 11. Build & dependencies (`pom.xml`) — why each matters

- **spring-boot-starter-web** (MVC controllers) **+ webflux** (`WebClient` for non-blocking upstream calls — the app serves via MVC but calls out via reactive `WebClient`).
- **validation** (`@NotBlank` etc.), **actuator** (health/metrics), **aop** (needed by Resilience4j annotations).
- **resilience4j-spring-boot3 + reactor** — circuit breaker/retry.
- **micrometer-registry-prometheus** — metrics scraping.
- **springdoc-openapi** — Swagger UI.
- **logstash-logback-encoder** — structured JSON logs (with the MDC trace/city/route tags).
- **lombok** — `@Value`/`@Builder`/`@Data`/`@Slf4j` boilerplate reduction.
- **org.mobilitydata:gtfs-realtime-bindings** — the compiled protobuf classes; explicitly excludes its bundled `protobuf-java` and **overrides to 3.25.3** for `discardUnknownFields` support (the MTA extension fix).
- Test scope: spring-boot-starter-test, reactor-test, Cucumber (BDD), WireMock (mock upstream HTTP in integration tests). *(Tests were removed during the mode-toggle refactor and are pending a rewrite.)*

---

## 12. Interview quick-reference (backend)

- **"Walk me through a request."** → `TransitController.getTransitData` → `TransitAggregatorService.aggregate` → `TransitDataService.fetchVehicles` (cache → source → stale → mock) → `AlertService.evaluate` + agency alerts → `TransitResponse`.
- **"How do you handle upstream failure?"** → Fresh cache → stale cache (with warning) → mock (offline flag), all wrapped by a Resilience4j circuit breaker + retry.
- **"Why is subway different from bus?"** → MTA subway GTFS-RT has no GPS, so we infer position from `TripUpdate` stop-arrival times and render a timeline; buses have real GPS from Transit.land and go on a map.
- **"How do 1000 users not hammer the API?"** → A single `@Scheduled` 60s background poll fills in-memory route indexes; all user reads are O(1) map lookups, zero extra upstream calls.
- **"Biggest bug you fixed?"** → Default WebClient 256KB buffer + 10s Netty read timeout couldn't handle the ~10MB `trip_updates.json`; fixed with a 16MB codec + 60s read timeout.
- **"Why LinkedHashMap for cache?"** → access-order mode + `removeEldestEntry` = idiomatic LRU; guarded by a `ReadWriteLock` for concurrent access.
