# Public Transport Tracker: Frontend

React 18 + TypeScript (strict) + Vite + Tailwind CSS single-page app.

See the [root README](../README.md) for architecture and the API.

## Run

```bash
cd frontend
npm ci
npm run dev        # http://localhost:3000, proxies /api to http://localhost:8080
```

The backend must be running on port 8080 (see `../backend/README.md`).

## Test and build

```bash
npm test           # Vitest + Testing Library
npm run build      # type-check (tsc) + production build into dist/
npm run preview    # serve the production build locally
```

## Pages

| Route | Description |
|-------|-------------|
| `/` | Dashboard: route search (bus or subway), status badge, alerts, vehicle list, map, subway timeline |
| `/map` | Full-screen live map with a collapsible sidebar |
| `/routes` | Route planner: stop autocomplete, ranked route options, route map |
| `/notifications` | Notifications created from alerts (latest 20), mark read / clear |

## Structure

| Folder | Contents |
|--------|----------|
| `src/context` | `TransitContext`: global state with React Context + `useReducer` |
| `src/hooks` | `useTransitData` (fetch + 30 s auto-refresh), `useNotifications`, `useOfflineMode` |
| `src/services` | `apiService`: Axios instance, base URL `/api/v1`, 10 s timeout, `X-Trace-Id` header, error normalisation |
| `src/components` | Map (Leaflet), vehicle list, alert banner, subway timeline, search panel, offline toggle, notifications |
| `src/pages` | Lazy-loaded pages, wrapped in an `ErrorBoundary` in `App.tsx` |
| `src/types` | TypeScript types matching the backend JSON |
| `src/test` | Unit tests |

## Notes

* **Offline toggle** pauses the 30 s auto-refresh. Which data source the server uses (LIVE / CACHED / STALE / MOCK) is set on the backend with `DATA_SOURCE_MODE`; the UI shows it as a badge.
* **Docker:** `Dockerfile` builds the app and serves it with nginx. `nginx.conf.template` proxies `/api/` to `BACKEND_URL` (default `http://bff:8080`).
