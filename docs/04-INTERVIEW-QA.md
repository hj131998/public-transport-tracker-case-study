# Interview Q&A — Public Transport Tracker (Document 4 of 4)

> **Purpose:** A curated question bank an interviewer is likely to throw at you, with model answers grounded in *this* project's actual code. Organized as: (A) Project & Architecture, (B) Backend / Java concepts, (C) Frontend / React concepts, (D) System design & scaling, (E) Curveballs & behavioral. Answers are written the way you'd say them out loud — concise, then deeper if pushed.

---

## A. Project & Architecture

**Q1. Give me a 60-second overview of the project.**
It's a real-time NYC public transport tracker. A Spring Boot BFF gateway aggregates two very different upstreams — Transit.land (bus GTFS-RT as JSON, with real GPS) and MTA GTFS-RT (subway, protobuf, no GPS) — normalizes them into a single clean response, and a React + TypeScript frontend renders live vehicles on a map, a subway timeline, service alerts, and a stop-to-stop route planner. The engineering theme is resilience: the backend degrades gracefully through cache → stale-cache → mock with a circuit breaker, and always labels the data source so the user knows how fresh it is.

**Q2. Why did you choose a BFF (Backend-for-Frontend) pattern?**
Three concrete reasons. First, the two upstreams have completely different formats (JSON vs binary protobuf) and quirks — normalizing that in the browser would be painful and would expose API keys. Second, a single background poll every 60 seconds fills in-memory indexes, so 1000 concurrent users cause zero extra upstream calls — they all read memory. Third, protobuf parsing and GTFS static-data joins belong on the server. The BFF is tailored to exactly one frontend's needs, not a general-purpose API.

**Q3. Walk me through what happens when a user searches for bus route M15.**
The `RouteSearchPanel` dispatches `SET_QUERY` to the context. `useTransitData` sees the query change and calls `GET /api/v1/transit?city=NYC&route=M15&mode=BUS`. `TransitController` delegates to `TransitAggregatorService.aggregate()`, which calls `TransitDataService.fetchVehicles()`. Since mode is BUS and we're in LIVE mode, it checks the fresh cache; on miss it reads `TransitLandFeedFetcher`'s in-memory index (`cityVehicleIndex["NYC"]["M15"]`), caches the result, and returns it as LIVE. The aggregator then adds conditional alerts (from `AlertService`) plus real agency alerts, attaches HATEOAS links, and returns one `TransitResponse`. The frontend renders the map + list and pushes alerts into notifications.

**Q4. Why are buses and subway handled so differently?**
Because the data is fundamentally different. Transit.land's bus feed carries real GPS lat/lon, so buses go on the map as markers. MTA's subway GTFS-RT has *no* GPS in its vehicle entities — it only has `TripUpdate` stop-arrival predictions. So for subway we *infer* position: find the last stop whose arrival time is in the past (current) and the first in the future (next), and place the train there. We render that as a timeline grouped by direction, not as map dots.

**Q5. How does the resilience / fallback chain work?**
Inside `serveLive` in `TransitDataService`: try fresh cache (return CACHED), else call the live source (return LIVE and cache it), else try stale cache (return STALE plus a warning), else mock data (offline flag). On top of that, a Resilience4j `@CircuitBreaker` trips after a 50% failure rate over a 10-call window and stays open 30s, and `@Retry` gives transient errors up to 3 attempts. The `DATA_SOURCE_MODE` env var (LIVE/CACHED/STALE/MOCK) also lets you force any tier for testing.

**Q6. What's the single most important design fact of the system?**
The GPS asymmetry: buses have real coordinates, subway trains don't. Almost every design divergence — the mode toggle, the separate `MtaApiClient` vs `TransitLandFeedFetcher`, the map vs timeline UI, the position-inference algorithm — flows from that one fact.

**Q7. Why a scheduled background poll instead of fetching on each user request (for buses)?**
The Transit.land bus feed is one big payload per city (~10MB for trip_updates). Fetching it per user request would be slow and would multiply upstream load with traffic. Instead one `@Scheduled(fixedDelay=60s)` job fetches and indexes it; user requests are O(1) map lookups. It decouples user traffic from upstream traffic entirely.

**Q8. What are the known limitations you'd disclose upfront?**
Route planner does only 0–1 transfers by design. Bus route-planning coverage is live-data-dependent (only stops with currently-active buses get indexed at runtime; subway loads fully from static GTFS at startup). `cacheAgeSeconds` is always 0 so the "updated Ns ago" label is cosmetic. The in-memory cache is per-instance (no Redis), so horizontal scaling would need externalizing. And the Transit.land Routing API was evaluated but abandoned because it only had 2025 schedule data.

---

## B. Backend & Java Concepts

**Q9. Why constructor injection instead of `@Autowired` field injection?**
Constructor injection makes dependencies explicit and required, allows `final` fields (immutability), and makes the class trivially unit-testable without a Spring container — you just `new` it with mocks. Field injection hides dependencies and needs reflection to test. Lombok's `@RequiredArgsConstructor` generates the constructor from `final` fields, so there's no boilerplate cost.

**Q10. Why did you use `LinkedHashMap` for the cache instead of `HashMap` or `TreeMap`?**
I needed LRU eviction. `LinkedHashMap` with the access-order constructor flag (`new LinkedHashMap<>(size, 0.75f, true)`) reorders entries on every access, and overriding `removeEldestEntry` auto-evicts the least-recently-used entry when size exceeds the cap. `HashMap` has no ordering; `TreeMap` orders by key, not by access. So `LinkedHashMap` is the idiomatic Java LRU cache.

**Q11. `LinkedHashMap` isn't thread-safe — how did you handle concurrency?**
A `ReentrantReadWriteLock`. Reads take the read lock (many can proceed in parallel), writes take the write lock (exclusive). I used a read/write lock rather than plain `synchronized` because reads dominate and this lets concurrent readers through. Note a subtlety: in access-order mode even `get()` mutates the map's internal order, but I still treat `get` as a read under the read lock — acceptable here because the ordering churn is benign and the alternative (write-locking every read) would kill throughput.

**Q12. Where else did you use concurrent collections and why?**
`TransitLandFeedFetcher` uses `ConcurrentHashMap` for the city→route→vehicles indexes because the scheduler thread writes them while request threads read them simultaneously. `ConcurrentHashMap` gives lock-free reads and safe concurrent writes without a global lock. The inner vehicle lists are `Collections.synchronizedList` since they're appended during a build. `StopNameResolver`, by contrast, uses plain `HashMap` — it's written only during single-threaded startup (`@PostConstruct`) then read-only, so no synchronization is needed.

**Q13. Explain `@Value` vs `@Data` (Lombok) and where you used each.**
`@Value` makes an immutable class: final fields, getters only, all-args constructor, `equals`/`hashCode`/`toString`. I used it for all DTOs (`VehiclePosition`, `TransitResponse`, `Alert`) because they cross threads and caches — immutability removes concurrency bugs. `@Data` is the mutable version (getters + setters). I used it only for `RouteOption` in the planner, which is built incrementally in one thread and never shared, so mutability is convenient there.

**Q14. What does `@Builder` give you and why use it?**
A fluent builder for object construction. With 10-field DTOs like `VehiclePosition`, positional constructors are error-prone (swap two doubles and it compiles fine but is wrong). `.builder().vehicleId(..).lat(..).build()` is self-documenting. `@Singular` extends it so you can add list elements one at a time and get immutable lists.

**Q15. How does the GTFS-RT protobuf parsing work, and what was tricky?**
MTA extends standard GTFS-RT with NYC-specific proto2 *group-encoded* extensions. A strict `FeedMessage.parseFrom()` throws "end-group tag did not match" on them. My `parseFeed` tries the strict parse first, and on failure falls back to `newBuilder().mergeFrom(bytes).buildPartial()` — `buildPartial` tolerates missing required fields and skips unknown extensions instead of throwing. That required pinning `protobuf-java` to 3.25.3 (over the bindings' bundled 3.16.1) for the discard-unknown-fields capability.

**Q16. Explain the `%2F` URL encoding issue with the MTA client.**
MTA's endpoint expects a literal `%2F` (encoded slash) in the path: `.../mtagtfsfeeds/nyct%2Fgtfs-l`. If I pass that to `WebClient.uri(String)`, it double-encodes the `%` to `%25`, producing `%252F`, and MTA 404s. The fix was to build an absolute `URI.create(baseUrl + "/Dataservice/mtagtfsfeeds/" + feedPath)` — `URI.create` on a full URL preserves the already-encoded `%2F` as-is, and using an absolute URI also avoids a localhost:80 fallback that a relative URI would trigger.

**Q17. Why WebFlux `WebClient` if the app serves over MVC (blocking)?**
`WebClient` is the modern, non-deprecated HTTP client in Spring (RestTemplate is in maintenance mode). I use it for the outbound upstream calls but `.block()` on the result because the surrounding code is a scheduled job / MVC request, which is fine to block. It also gave me fine-grained control over timeouts (Netty read/write/connect) and the in-memory buffer size, which I needed for the large feeds.

**Q18. Tell me about the biggest bug you debugged.**
Trip-updates fetches would log "200 OK" then fail with a decode/timeout error. Root cause was two defaults being too small for the ~10MB feed: WebClient's default in-memory codec buffer is 256KB, and Netty's default read timeout is ~10s. I raised the codec `maxInMemorySize` to 16MB and set an explicit 60s `ReadTimeoutHandler`. The subtle part was that each client builds its own `WebClient`, so the buffer had to be set per-client, not just globally.

**Q19. How does the circuit breaker actually help here?**
Without it, if Transit.land goes down, every scheduled fetch (and any on-demand fetch) keeps hammering a dead endpoint, piling up slow failing calls and threads. The `@CircuitBreaker(name="transitApi")` opens after 50% of calls in a 10-call window fail, then short-circuits for 30s (fast-failing instead of waiting on timeouts), then half-opens to test recovery with 2 trial calls. Combined with the cache/stale/mock fallback, the user still sees data.

**Q20. What is `MDC` and why did you use it?**
Mapped Diagnostic Context — a thread-local map that the logging framework merges into every log line. `RequestLoggingFilter` puts a `traceId` (and the aggregator puts `city`/`routeId`) into MDC so all logs for a single request are tagged with them. Critical detail: you must clear MDC in a `finally` block, because servlet threads are pooled and reused — otherwise you leak one request's context into the next.

**Q21. How is error handling centralized?**
A `@RestControllerAdvice` class (`GlobalExceptionHandler`) with `@ExceptionHandler` methods, ordered specific → generic. It returns `ProblemDetail` (RFC 7807 problem+json), the Spring 6 standard: status, detail, a type URI, and a timestamp. Validation errors map to 400, upstream issues to 503 with a `retryAfterSeconds`, and a catch-all to 500. Controllers stay clean — no try/catch clutter.

**Q22. Why enums for `TransitMode`, `DataSource`, etc., instead of strings?**
Compile-time safety and exhaustiveness. A `switch` on `TransitMode` forces me to handle BUS and SUBWAY; a typo like `"SUBAY"` won't compile. Strings would push those errors to runtime. Enums also serialize cleanly to/from JSON and document the allowed set in one place.

**Q23. Explain the `switch` expression in `TransitDataService.fetchVehicles`.**
It's a Java 14+ switch *expression* (arrow syntax, returns a value) over the data-source mode: MOCK/CACHED/STALE each map to a dedicated serve method, `default` is LIVE. It's cleaner than if/else chains and, combined with the inner `switch` on `TransitMode`, gives a clear two-dimensional dispatch: strategy first, then source.

**Q24. Why `@Scheduled(fixedDelay)` and not `fixedRate`?**
`fixedDelay` waits N ms *after the previous run finishes*, so a slow fetch can't overlap with the next one. `fixedRate` fires every N ms regardless, which could stack up overlapping fetches if one runs long. For a potentially slow ~10MB download, `fixedDelay` is the safe choice. `initialDelay=5s` also lets the app finish booting before the first fetch.

**Q25. How does `Optional` improve the alert logic?**
Each `check*` method in `AlertService` returns `Optional<Alert>` and the caller does `.ifPresent(alerts::add)`. This expresses "maybe an alert, maybe not" without null checks or sentinel values, and reads declaratively. It's a good example of using `Optional` as a return type (its intended use) rather than for fields.

**Q26. What Java Streams did you use and why?**
`AlertService` uses `anyMatch` (any disrupted/high-crowding vehicle) and `mapToInt(...).max()` (worst delay) — concise aggregation over the vehicle list. The planner uses `stream().filter().count()` and `.limit(5).toList()`. Streams make these one-liners and express intent (filter/map/reduce) more clearly than manual loops, though I kept the hot parsing loops as plain `for` loops where readability/perf favored it.

**Q27. Why is `TransitResponse` annotated `@JsonInclude(NON_NULL)`?**
To omit null fields from the JSON. `routePlan` is always null now (planning moved to a dedicated endpoint), so it just disappears from the payload rather than sending `"routePlan": null`. Keeps responses lean and avoids the frontend having to handle explicit nulls.

**Q28. What is HATEOAS and where is it here?**
Hypermedia As The Engine Of Application State — the response includes links to related actions. `TransitResponse.links` is a map (`self`, `vehicles`, `alerts`, `alternatives`) of hrefs, built in `buildLinks`. It lets the client discover related endpoints from the response instead of hardcoding URL construction, loosening client-server coupling.

---

## C. Frontend & React Concepts

**Q29. Why Context + `useReducer` instead of Redux?**
The state is modest — one query, one response, notifications, two flags. `useReducer` gives the same predictable action→reducer→state model as Redux with zero extra dependencies or boilerplate. Redux (or Redux Toolkit) would be over-engineering for this scope. If the app grew to many slices with complex middleware needs, I'd reconsider.

**Q30. Walk me through your state flow.**
One-way: a component dispatches an action → the `transitReducer` (a pure function) computes a new immutable state → hooks (`useTransitData`, `useNotifications`) read that state → components re-render. For example, `RouteSearchPanel` dispatches `SET_QUERY`, which the reducer applies (also clearing stale `data`), which `useTransitData`'s effect observes and triggers a fetch.

**Q31. Why does `SET_QUERY` clear `data`?**
It's a deliberate UX fix. When the user toggles Bus↔Subway or changes routes, the old vehicle list should vanish immediately rather than linger on screen until the next fetch resolves — which would briefly show buses under a "Subway" header. Clearing `data` in the reducer makes the switch feel instant and correct.

**Q32. Explain `useCallback` in `useTransitData` — why is it needed?**
`fetch` is a dependency of two `useEffect`s (the query-change effect and the interval effect). If `fetch` were recreated on every render, those effects would re-run every render — the interval would be torn down and rebuilt constantly. `useCallback` memoizes `fetch` so its identity only changes when `state.query` changes, keeping the effects stable.

**Q33. How does the 30-second auto-refresh work and how is it cleaned up?**
A `useEffect` sets `setInterval(fetch, 30000)` and stores the id in a `useRef`. It's skipped when `offlineMode` is on. The effect's cleanup function calls `clearInterval` on unmount or when dependencies change, so we never leak timers or stack multiple intervals. `useRef` holds the id across renders without triggering re-renders.

**Q34. Why `useRef` for the interval id and the `flyTo` guard?**
`useRef` gives a mutable box whose `.current` persists across renders but doesn't cause a re-render when changed — perfect for non-render state like a timer id or "the last vehicle I flew to." In `MapView`, `prevRef` prevents re-animating to the same selected vehicle on every render; the map only flies when the selection actually changes.

**Q35. Why is `ErrorBoundary` a class component when everything else is functional?**
Error boundaries *must* be class components — React only exposes the error-catching lifecycle (`getDerivedStateFromError` / `componentDidCatch`) to classes; there's no hook equivalent. It wraps the routed pages so a render crash in one component shows a friendly fallback with a reset button instead of white-screening the app.

**Q36. Explain code splitting in this app.**
`App.tsx` uses `React.lazy(() => import('./pages/...'))` for each page, wrapped in `<Suspense fallback={<PageLoader/>}>`. Vite bundles each lazily-imported page as a separate chunk, downloaded only when you navigate to it. The heavy React-Leaflet map is also lazy-loaded, so the initial dashboard load doesn't pay for Leaflet until a map is shown.

**Q37. How does the stop-search autocomplete avoid spamming the API?**
The `useStopSearch` hook debounces: on each keystroke it sets a 300ms `setTimeout` to fire the request, and the effect's cleanup `clearTimeout`s the previous one. So the request only fires after the user pauses typing. It also short-circuits for queries under 2 characters. Result: one request per typing pause instead of one per keystroke.

**Q38. How are errors surfaced to the user on the frontend?**
The axios response interceptor normalizes every failure: it extracts `.detail` from the backend's `ProblemDetail` and rejects with a clean `Error(message)`. `useTransitData` catches that and dispatches `FETCH_ERROR`, and pages show an error banner with a Retry button. Render-time crashes are separately caught by the `ErrorBoundary`.

**Q39. How did you solve the "subway has no GPS" problem on the UI side?**
Instead of a map, `SubwayRouteView` renders a two-column vertical timeline split by direction. The backend infers each train's position from stop-arrival times and tags the direction as `[N]`/`[S]` in the stop name; the component groups trains by that suffix and shows each as a color-coded timeline dot (green/amber/red/dark for on-time/minor/significant/disrupted) with ETA, delay badge, and crowding.

**Q40. What was the Leaflet + Vite gotcha?**
Leaflet's default marker images resolve via a mechanism that breaks under Vite's bundler, so markers render broken. The fix at the top of `MapView` deletes `L.Icon.Default.prototype._getIconUrl` and `mergeOptions` with explicit unpkg CDN URLs for the icon images. I also use custom `divIcon`s (emoji-in-a-circle) for the actual vehicle markers, which sidesteps the issue and gives state-aware styling.

**Q41. How does the selected-vehicle marker stay in sync as data refreshes?**
`DashboardPage` has a `useEffect` on `data`: when new data arrives, it finds the selected vehicle by `vehicleId` in the fresh list and, if its position changed, updates the selection so the marker moves with the vehicle; if the vehicle disappeared from the feed, it clears the selection. Without this the marker used to freeze at the old spot while the bus drove away.

**Q42. Why keep TypeScript types that mirror the backend DTOs by hand?**
There's no schema codegen in this project, so the contract is hand-maintained in `transit.types.ts`. The benefit is end-to-end type safety: components consuming `TransitResponse` are checked at compile time. The cost is discipline — if the backend changes a field, I update the type. For a larger system I'd generate these from the OpenAPI spec.

**Q43. What are the custom hooks and what do they encapsulate?**
`useTransitData` (fetch + 30s polling + push alerts to notifications), `useNotifications` (notifications list, unread count, mark-read/clear), and `useOfflineMode` (offline flag + toggle). They hide the dispatch/reducer plumbing behind a clean API, keep components declarative, and are independently testable.

**Q44. How is styling handled?**
Tailwind CSS utility classes inline in the markup — no CSS-in-JS or per-component stylesheets. A `brand-*` color scale is defined in the Tailwind config for consistency. Display-to-style mapping (crowding colors, alert backgrounds, data-source badges) is centralized in pure functions in `formatters.ts` so the visual language is consistent and unit-testable.

---

## D. System Design & Scaling

**Q45. The cache is in-memory — how would you scale this to multiple instances?**
Today each instance has its own `InMemoryCacheService` and its own background poll, so N instances make N times the upstream calls and have inconsistent caches. To scale horizontally I'd (1) externalize the cache to Redis behind the same `CacheService` interface — one new implementation, no service changes — and (2) move the background fetch to a single leader (scheduled lock via ShedLock, or a dedicated ingestion service) that writes to shared Redis, so upstream load stays constant regardless of instance count.

**Q46. How would you add a new city or a new agency?**
For a Transit.land city, add its feed key to `CITY_FEED_KEYS` and (if it has one) to `CITY_ALERT_FEED_KEYS`, plus popular routes on the frontend. For a brand-new agency with a different API, I'd add a new client and slot it into `TransitDataService`'s dispatch. The `CacheService` interface and DTO model wouldn't change — the normalization boundary is the point of the BFF.

**Q47. What are the failure modes and how are they handled?**
Upstream slow/down → circuit breaker + retry + stale/mock fallback. Malformed protobuf → lenient partial parse, else propagate to fallback. Oversized payload → 16MB buffer + 60s timeout. Bad user input → bean validation → 400 ProblemDetail. Render crash → ErrorBoundary. Stale data → surfaced via the data-source badge and warning string.

**Q48. How do you observe the system in production?**
Spring Actuator exposes health/metrics/prometheus/circuitbreakers; Micrometer ships metrics to Prometheus (there's a `prometheus.yml` and monitoring compose). Logs are structured JSON (Logstash encoder) with a `traceId` on every line, so you can trace one request end-to-end. The `X-Trace-Id` is generated on the frontend and flows through.

**Q49. Where are the performance-sensitive spots and how did you handle them?**
The per-request path must be fast, so bus lookups are O(1) map reads against a pre-built index rather than network calls. Static GTFS is loaded once at startup into `HashMap`s for O(1) stop resolution. The planner caps work (checks every 3rd stop as a transfer candidate, limits nearby-stop scans, returns top 5) to keep it bounded. The expensive I/O (feed downloads) is off the request path in the scheduler.

**Q50. How would you test this properly (given tests were removed)?**
Unit-test the pure logic first: `AlertService` thresholds, `RoutePlannerEngine` scoring, `GtfsRealtimeParser` against captured protobuf fixtures, cache TTL/LRU behavior. Use WireMock (already a dependency) to stub Transit.land/MTA for integration tests of the fallback chain. Cucumber (also present) for BDD of the key flows. On the frontend, React Testing Library for components and reducer unit tests for `transitReducer`.

---

## E. Curveballs & Behavioral

**Q51. If you had more time, what would you improve first?**
Externalize the cache to Redis and make the background poll leader-elected — that's the real blocker to horizontal scaling. Then fix `cacheAgeSeconds` so the "updated Ns ago" is truthful, and reinstate the test suite that was dropped during the mode-toggle refactor.

**Q52. Why did you abandon the Transit.land Routing API?**
I evaluated its OTP `plan` endpoint for better bus routing. But it returned 500s for 2026 dates because its schedule data only covered 2025 — it wasn't serving live-relevant routing. Rather than ship something that silently fails, I kept the internal algorithm, which works off data I control. Knowing when to *not* adopt a dependency is part of the job.

**Q53. There's some unused code in the repo — why?**
A few pieces are intentional scaffolding kept for reference: the `TransitDataProvider`/`TransitLandClient` abstraction from an earlier provider-chain design, and a parallel `RoutePlannerService`/`RoutePlan` path. The active planner is `RoutePlannerEngine`. In a code review I flagged all of it and split it into "safe to delete now" vs "confirm intent first" rather than mass-deleting — because some looked like deliberate fallbacks.

**Q54. What tradeoff are you least happy with?**
The route planner's 0–1 transfer limit and its live-data dependency for buses. A true multi-modal, multi-transfer planner would need full static GTFS for buses loaded into the index (like subway) and a proper time-dependent RAPTOR. It was a scoping decision to ship something working; I can clearly articulate the path to the "real" version.

**Q55. How did you keep the frontend and backend contracts in sync without codegen?**
Discipline plus a single source of truth on each side — the backend DTOs and the mirrored `transit.types.ts`. It's documented in the code guides. The honest answer is: for this scale it's fine, but the scalable answer is to generate the TS types from the OpenAPI spec that SpringDoc already produces, which removes the manual drift risk.

**Q56. Explain a decision where you chose the simpler option deliberately.**
Direct mode-based dispatch in `TransitDataService` over the earlier ordered provider-chain. For NYC, the mode deterministically selects the source (a bus is never in the subway feed), so negotiating "which provider supports this?" added indirection with no benefit. I collapsed it to a `switch` on mode — simpler, faster, and easier to reason about. Simplicity was the right call once the domain made the choice deterministic.

---

## F. Rapid-fire concept checks (know these cold)

- **`fixedDelay` vs `fixedRate`** — delay waits after completion (no overlap); rate fires on a fixed cadence regardless.
- **`@Value` vs `@Data`** — immutable vs mutable Lombok DTO.
- **Constructor vs field injection** — explicit/final/testable vs hidden/reflection.
- **`ConcurrentHashMap` vs `HashMap` + lock** — CHM for lock-free reads under concurrent writes; plain HashMap when write-once-at-startup.
- **`Optional` best use** — return type for "maybe a value," not fields.
- **Circuit breaker states** — closed → open (fast-fail) → half-open (trial) → closed.
- **`useCallback`/`useMemo`/`useRef`** — memoize function / memoize value / persistent mutable box (no re-render).
- **`React.lazy` + `Suspense`** — route-level code splitting.
- **Debounce** — delay an action until input settles (300ms here) to cut request volume.
- **Immutable reducer updates** — always return a new object so React detects the change.
- **RFC 7807 `ProblemDetail`** — standard problem+json error body.
- **HATEOAS** — responses carry links to related actions.
- **GTFS-RT** — the realtime transit spec; `VehiclePosition`, `TripUpdate`, `Alert` entities in a protobuf `FeedMessage`.
