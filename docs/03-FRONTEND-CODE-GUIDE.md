# Frontend Code Guide — Line by Line (Document 3 of 3)

> **Purpose:** Explain every frontend file, component, hook, and design decision. React 18 + TypeScript + Vite + Tailwind + React-Leaflet. Read this to master the client. Source root: `frontend/src/`.

## Directory map

```
frontend/src/
├── main.tsx                 # React entry / mount
├── App.tsx                  # router, providers, error boundary, lazy pages
├── index.css                # Tailwind + global styles
├── types/transit.types.ts   # all shared TypeScript types (mirror of backend DTOs)
├── context/TransitContext.tsx  # global state (useReducer store)
├── hooks/                   # useTransitData, useNotifications, useOfflineMode
├── services/apiService.ts   # axios instance + typed API methods
├── utils/formatters.ts      # pure display helpers (colors, labels, formatting)
├── pages/                   # DashboardPage, MapPage, RoutePlannerPage, Notifications, NotFound
└── components/              # AlertBanner, Layout/Header, MapView, NotificationPanel,
                             #   OfflineModeToggle, RouteSearchPanel, SubwayRouteView, VehicleList
```

**Data flow model:** `Component → dispatch action → TransitContext reducer → state → hooks read state → components re-render`. One-way data flow, no Redux.

---

## 1. Entry & shell

### `main.tsx`
```tsx
ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode><App /></React.StrictMode>
);
```
- Standard React 18 root mount. `!` is a TS non-null assertion (we know `#root` exists in `index.html`). `StrictMode` double-invokes effects in dev to surface impure code — a quality guard, dev-only.

### `App.tsx` — the application shell
```tsx
const DashboardPage    = lazy(() => import('./pages/DashboardPage'));
const MapPage          = lazy(() => import('./pages/MapPage'));
// ...
```
- **`React.lazy` + `Suspense` = code splitting.** Each page ships as a separate JS chunk, loaded on navigation. The heavy Leaflet map only downloads when you visit a map page → faster initial load. `PageLoader` is the Suspense fallback (a spinner).
- **`TransitProvider` wraps everything** so all pages share one global state instance.
- **`ErrorBoundary` (class component)** — the *only* class component in the app, because error boundaries **must** be classes (`getDerivedStateFromError` has no hook equivalent). It catches render errors anywhere below and shows a "Something went wrong" screen with a reset button, so one component crash doesn't white-screen the whole app.
- **`BrowserRouter` + `Routes`** define the routes: `/` dashboard, `/map`, `/routes` planner, `/notifications`, `*` → 404. The wrapping order is deliberate: Provider → Router → Header (always visible) → ErrorBoundary → Suspense → Routes.

---

## 2. Types (`types/transit.types.ts`)

- A single file of `interface`/`type` declarations that **mirror the backend DTOs 1:1** (`VehiclePosition`, `Alert`, `TransitResponse`, `RoutePlan`, etc.) plus frontend-only types (`TransitQuery`, `Notification`).
- **Why mirror manually?** No codegen in this project, so the contract is hand-kept. The payoff is end-to-end type safety: if the backend JSON shape and these types agree, the compiler catches mismatches at build time.
- Union string literal types (`type DataSource = 'LIVE'|'CACHED'|'STALE'|'MOCK'`) match the backend enums exactly and give autocompletion + exhaustiveness in `switch`/lookup objects.
- `Notification` is client-only (has `id`, `read`, a JS `Date`) — derived from `Alert`s as they arrive.

---

## 3. Global state (`context/TransitContext.tsx`)

**Why Context + `useReducer` instead of Redux?** The state is modest (one query, one response, notifications, a couple flags). `useReducer` gives Redux-style predictable transitions (action → reducer → new state) with zero extra dependencies. Redux would be over-engineering here — a good thing to articulate in an interview.

```tsx
interface TransitState {
  query: TransitQuery | null; data: TransitResponse | null;
  loading: boolean; error: string | null;
  offlineMode: boolean; notifications: Notification[];
}
```

**The reducer** (pure function, the single source of truth for transitions):
```tsx
case 'SET_QUERY':
  return { ...state, query: action.payload, data: null, error: null };  // clears stale data!
case 'FETCH_START':   return { ...state, loading: true, error: null };
case 'FETCH_SUCCESS': return { ...state, loading: false, data: action.payload };
case 'FETCH_ERROR':   return { ...state, loading: false, error: action.payload };
case 'ADD_NOTIFICATION': {
  const n = { id: crypto.randomUUID(), message: action.payload.message,
              type: action.payload.type, timestamp: new Date(), read: false };
  return { ...state, notifications: [n, ...state.notifications].slice(0, 20) };  // cap at 20
}
```
- **`SET_QUERY` clears `data`** — a deliberate bugfix: when the user switches Bus↔Subway, the old vehicle list must disappear immediately instead of lingering until the next fetch resolves.
- Every case returns a **new object** (`...state` spread) — React re-renders only on reference change, so immutable updates are mandatory.
- `ADD_NOTIFICATION` prepends (newest first) and **caps at 20** via `slice(0,20)` to bound memory. `crypto.randomUUID()` gives each a stable key.
- **Context guard:** `useTransitContext` throws if used outside the provider — fails fast with a clear message instead of a confusing null error.

---

## 4. Hooks (`hooks/`)

### `useTransitData.ts` — the fetch + polling engine
```tsx
const REFRESH_INTERVAL_MS = 30_000;
const fetch = useCallback(async () => {
  if (!state.query) return;
  dispatch({ type: 'FETCH_START' });
  try {
    const data = await transitApi.getTransitData(state.query.city, state.query.route, state.query.mode);
    dispatch({ type: 'FETCH_SUCCESS', payload: data });
    data.alerts.forEach(a => dispatch({ type: 'ADD_NOTIFICATION', payload: a }));
  } catch (err) {
    dispatch({ type: 'FETCH_ERROR', payload: (err as Error).message });
  }
}, [state.query, dispatch]);
```
- **`useCallback`** memoizes `fetch` so it's stable across renders (only changes when `query` changes) — important because it's a dependency of the effects below; without it the interval would reset every render.
- **Effect 1** — refetch whenever `query` changes (new search).
- **Effect 2** — sets up a `setInterval(fetch, 30s)` for auto-refresh, **skipped when `offlineMode` is on**, and cleaned up (`clearInterval`) on unmount or dependency change. `intervalRef` (a `useRef`) holds the timer id across renders without causing re-renders.
- On success it also fans each alert out into a notification. Exposes `{ data, loading, error, refetch }`.

### `useNotifications.ts`
- Thin selector over the context: returns `notifications`, computed `unreadCount` (filter `!read`), and `markRead`/`clearAll` dispatchers. Keeps notification logic out of components.

### `useOfflineMode.ts`
- Returns `offlineMode` + a `toggle` dispatcher. Used by both `Header` and `OfflineModeToggle` so the toggle is consistent wherever it appears.

**Why custom hooks at all?** They encapsulate stateful logic and give components a clean API (`const { data, loading } = useTransitData()`) without exposing dispatch/reducer internals. Reusable and independently testable.

---

## 5. API service (`services/apiService.ts`)

```tsx
const apiClient = axios.create({ baseURL: BASE_URL, timeout: 10000,
  headers: { 'Content-Type': 'application/json' } });

apiClient.interceptors.request.use(config => {
  config.headers['X-Trace-Id'] = crypto.randomUUID();  // trace seam
  return config;
});
apiClient.interceptors.response.use(res => res, (error: AxiosError) => {
  const message = (error.response?.data as {detail?: string})?.detail
    ?? error.message ?? 'An unexpected error occurred';
  return Promise.reject(new Error(message));
});
```
- **One configured axios instance** — base URL from `VITE_API_BASE_URL` (Vite env, falls back to `/api/v1`), 10s timeout.
- **Request interceptor** stamps a per-request `X-Trace-Id` — this is the frontend end of the distributed tracing that the backend's `RequestLoggingFilter` reads.
- **Response interceptor** normalizes errors: it pulls `.detail` out of the backend's RFC-7807 `ProblemDetail`, so every rejection is a clean `Error(message)` the UI can display directly.
- `transitApi` object groups typed methods. In practice `getTransitData` is the one the app uses (via `useTransitData`); the others (`getVehicles`, `getAlerts`, `planRoute`, `getAlternatives`, `checkHealth`) are available but unused — the planner page uses raw axios instead.

---

## 6. Utilities (`utils/formatters.ts`)

- A set of **pure functions** mapping domain values → Tailwind classes / labels / formatted strings: `crowdingColor/Bg/Label`, `alertBg/alertIcon`, `severityBadge`, `dataSourceBadge`, `formatDelay`, `formatDuration`.
- **Why centralize?** Consistency (crowding is always the same green/yellow/red everywhere) and testability (pure functions are trivial to unit test — see `formatters.test.ts`). They use object-literal lookups keyed by the union types, which TS checks for completeness.

---

## 7. Pages (`pages/`)

### `DashboardPage.tsx` — the primary screen
- Composes `RouteSearchPanel` + `OfflineModeToggle` + `AlertBanner` + a two-column grid: **vehicle list (left, scrollable)** and **map + optional subway timeline (right)**.
- **Local `selectedVehicle` state** — which vehicle is highlighted on the map/list.
- **Sync effect:**
```tsx
useEffect(() => {
  if (selectedVehicle && data) {
    const updated = data.vehicles.find(v => v.vehicleId === selectedVehicle.vehicleId);
    if (updated && (updated.lat !== selectedVehicle.lat || updated.nextStopLat !== selectedVehicle.nextStopLat))
      setSelectedVehicle(updated);        // re-point marker as the vehicle moves
    else if (!updated) setSelectedVehicle(null);  // vehicle gone from feed
  }
}, [data]);
```
  This keeps the selected vehicle's marker in sync as the 30s refresh brings new positions — a real bugfix (the marker used to freeze at the old spot while the bus moved away).
- **Mode-aware rendering:** `isSubwayMode` swaps the empty-state icon (🚇/🚌), shrinks the map and shows `SubwayRouteView` beneath it for subway, and passes `isSubway` into `VehicleList`/`MapView` so icons match.
- States handled: skeleton (loading, no data yet), error banner with retry, populated grid, and an empty "search to start" prompt. `MapView` is `lazy`-loaded here too.

### `MapPage.tsx` — full-screen map with collapsible sidebar
- A dedicated map-first layout: a toggleable left sidebar (`sidebarOpen` state, width animates to 0) holding search/alerts/vehicle list, and the map filling the rest. Same `selectedVehicle` pattern. Good for "just show me the map" usage.

### `RoutePlannerPage.tsx` — planner (self-contained)
- **Deliberately uses raw `axios`** (not `apiService`) and defines its own local `RouteOption`/`StopResult` types — it's a fairly independent feature.
- **`useStopSearch(query)` custom hook** with **debouncing:**
```tsx
useEffect(() => {
  if (query.length < 2) { setResults([]); return; }
  const timer = setTimeout(async () => {
    const res = await axios.get(`${API_BASE}/stops/search`, { params: { q: query, limit: 8 } });
    setResults(res.data);
  }, 300);
  return () => clearTimeout(timer);   // cancel previous timer on each keystroke
}, [query]);
```
  The 300ms debounce means we only call `/stops/search` after the user pauses typing, not on every keystroke — fewer requests, smoother UX. The cleanup `clearTimeout` cancels the in-flight timer when the query changes.
- `handlePlan` calls `GET /planner/plan?fromStopId&toStopId` and stores the ranked `RouteOption[]`. `swap()` swaps origin/destination.
- Sub-components: `DropdownList` (autocomplete results), `RouteOptionCard` (a ranked option with "Best" badge, mode icons, transfer/delay/disruption chips, the stop chain), `ModeIcon`/`ModeBadge` (🚇 Subway / 🚌 Bus, splits on `→` for transfers), and **`RouteMapView`** — a Leaflet map drawing the origin (A) → transfer (T) → destination (B) markers connected by a dashed `Polyline`, centered on the points' centroid.

### `NotificationsPage.tsx` / `NotFoundPage.tsx`
- Notifications page just renders `NotificationPanel` in a container. NotFound is a friendly 404 with a link home.

---

## 8. Components (`components/`)

### `Layout/Header.tsx`
- Sticky top nav: logo, page links (active link highlighted via `useLocation().pathname`), a Live/Offline toggle (from `useOfflineMode`), and a notification bell with an unread-count badge (from `useNotifications`, shows "9+" past 9). Present on every page (rendered in `App` outside `Routes`).

### `RouteSearchPanel.tsx` — the search form
- **Local form state** (`city`, `route`, `mode`) initialized from the current global query so the form remembers the last search.
- **Mode toggle** (Bus/Subway) — switching mode **clears the route** (`handleModeChange` sets route to '') because bus IDs (`M15`) and subway IDs (`L`) are different namespaces. Shows a subway caveat ("GPS not available") when SUBWAY is selected.
- `POPULAR_ROUTES` gives per-city, per-mode quick-pick chips; clicking one dispatches `SET_QUERY` immediately. Submit validates non-empty and dispatches `SET_QUERY` (uppercased city). **This is the component that kicks off the whole data flow.**

### `VehicleList.tsx`
- Renders the vehicle cards with client-side **sorting** (`sortBy`: eta | delay | crowding) via local state; each card shows id, next stop, ETA, delay (color-coded), a crowding chip, and a disrupted flag.
- `isSubway` prop swaps 🚌↔🚇 in both the icon and empty state. `onSelect` lifts the chosen vehicle up to the page (which then highlights it on the map). `selectedId` drives the selected styling. Cards are `<button>`s for accessibility/keyboard support.

### `MapView.tsx` — the Leaflet map
- **Leaflet + Vite icon fix:** the top-of-file `delete ..._getIconUrl` + `mergeOptions({...unpkg urls})` works around Leaflet's broken default-marker paths under Vite's bundler (a well-known gotcha).
- **Custom `divIcon` markers** — vehicles render as emoji-in-a-circle (🚌/🚇) whose border/scale reflects selected/disrupted/normal state. This gives styled, state-aware markers instead of Leaflet's default pin.
- **`FlyToSelected`** — a tiny child component using the `useMap()` hook to `map.flyTo()` the selected vehicle. A `prevRef` guards against re-flying to the same vehicle on every render (only animates when the selection actually changes).
- **Next-stop marker:** when a vehicle is selected and has next-stop coords, it drops a pulsing 📍 marker at the destination stop with an ETA popup — visualizing where the vehicle is heading. Each vehicle marker has a popup with id/next-stop/ETA/delay/crowding/disruption. The `.replace(/\s*\[[NS]\]$/,'')` strips the internal `[N]`/`[S]` direction tag from the display name.
- Center defaults to the first vehicle, or NYC (`40.7128,-74.006`) when empty.

### `SubwayRouteView.tsx` — the subway timeline (no-GPS solution)
- **This is the UI half of the "subway has no GPS" story.** Instead of a map, it renders a **two-column vertical timeline** split by direction.
- **Direction grouping:** filters trains by the `[N]`/`[S]` suffix the backend appended to `nextStop`; falls back to splitting "unknown" trains in half. Left column = Manhattan-bound (N), right = Brooklyn-bound (S).
- Each `TrainEntry` is a timeline dot (color = status via `getStatusColor`: green on-time / amber minor / red significant / dark disrupted) plus the station, a `DelayBadge`, the ETA string, the train id, and an optional crowding indicator. A footer legend explains the dot colors.
- Sub-components (`DirectionPanel`, `TrainEntry`, `DelayBadge`, `CrowdingIndicator`) keep the render readable and each concern isolated.

### `AlertBanner.tsx`
- **Collapsible, count-badged, scrollable** alert list (a specific UX request — alerts used to fill the screen). Header shows "Service Alerts" + a red count badge and a chevron; clicking toggles `expanded`. When open, alerts render in a `max-h-48 overflow-y-auto` scroll area, each color-coded by type with a severity chip. Returns null when there are no alerts.

### `OfflineModeToggle.tsx`
- Shows the **data-source badge** (LIVE/CACHED/STALE/MOCK via `dataSourceBadge`), an optional "Updated Ns ago" (from `cacheAgeSeconds` — currently always 0, so usually hidden), any backend `warning` string, and a Live/Offline toggle button. This is the component that makes the resilience state visible to the user.

### `NotificationPanel.tsx`
- The full notifications view: header with unread count + "Clear all", then a list of notifications (click to `markRead`, unread ones are full-opacity with a dot). Uses `date-fns` `formatDistanceToNow` for relative timestamps ("5 minutes ago"). Empty state when none.

---

## 9. Styling & build

- **Tailwind CSS** utility classes throughout (`index.css` pulls in Tailwind layers; a `brand-*` color scale is defined in the Tailwind config). No CSS-in-JS, no separate stylesheets per component — styling lives in the markup.
- **Vite** for dev server + build. `import.meta.env.VITE_*` exposes env vars to the client. Lazy imports produce separate chunks.

---

## 10. Interview quick-reference (frontend)

- **"How is state managed?"** → React Context + `useReducer` (Redux-style transitions, no external lib). `TransitContext` holds query/data/loading/error/offline/notifications.
- **"How does live refresh work?"** → `useTransitData` polls `GET /transit` every 30s via `setInterval`, paused in offline mode, and pushes alerts into notifications.
- **"How do you show subway trains with no GPS?"** → `SubwayRouteView` renders a direction-split timeline using ETAs/delays; the backend infers position and tags direction with `[N]`/`[S]`.
- **"How is the map done?"** → React-Leaflet with custom emoji `divIcon` markers, a `flyTo` on selection, and a pulsing next-stop marker; includes the Vite icon-path workaround.
- **"How do you avoid spamming the search API?"** → 300ms debounce in `useStopSearch` with `clearTimeout` cleanup.
- **"How are errors handled?"** → axios response interceptor normalizes backend `ProblemDetail` into `Error(detail)`; a class `ErrorBoundary` catches render crashes; per-page error banners with retry.
- **"Why code splitting?"** → `React.lazy` + `Suspense` per route so the heavy Leaflet bundle loads only when needed.
- **"How is tracing wired?"** → axios request interceptor sets `X-Trace-Id`; backend filter reads/echoes it and tags all logs.
