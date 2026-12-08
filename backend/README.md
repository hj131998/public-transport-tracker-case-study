# Public Transport Tracker: Backend (BFF)

Spring Boot 3.2 service (Java 17) on port 8080. Aggregates MTA GTFS-Realtime (subway) and Transit.land (bus) data, generates alerts, plans routes on static GTFS, and degrades gracefully when upstream APIs fail.

See the [root README](../README.md) for architecture, design decisions, the full API and configuration.

## Run

```bash
cd backend/transport-tracker-bff
mvn spring-boot:run                          # LIVE mode, real feeds (needs internet)
DATA_SOURCE_MODE=MOCK mvn spring-boot:run    # built-in sample data, no network needed
```

PowerShell: `$env:DATA_SOURCE_MODE='MOCK'; mvn spring-boot:run`

* API: http://localhost:8080/api/v1
* Swagger UI: http://localhost:8080/swagger-ui.html
* Health: http://localhost:8080/api/v1/health

## Test

```bash
mvn test        # JUnit 5 + Mockito + MockMvc + WireMock; JaCoCo report in target/site/jacoco/index.html
mvn package     # tests + runnable jar in target/
```

## Docker

```bash
cd backend
docker compose up --build        # backend :8080, frontend :3000, reverse proxy :80
```

| File | Purpose |
|------|---------|
| `docker-compose.yml` | Base stack: `bff`, `frontend`, `nginx` reverse proxy |
| `docker-compose.dev.yml` | Adds a WireMock container (`wiremock/`) |
| `docker-compose.staging.yml` | Adds Prometheus (`monitoring/prometheus.yml`) and Grafana |
| `docker-compose.prod.yml` | Resource limits, TLS proxy; expects `nginx/nginx.prod.conf` and `nginx/certs/` to be supplied per environment |
| `.env.template` | Environment variables for compose (copy to `.env`) |
| `postman/` | Postman collections for the BFF and the upstream APIs |

## Resilience

| Condition | Response |
|-----------|----------|
| Fresh cache (< 30 s) | `dataSource: CACHED` |
| Upstream healthy | `dataSource: LIVE`, cached for 30 s |
| Upstream failing, cache younger than 5 min | `dataSource: STALE` + `warning` field |
| Upstream failing, nothing cached | `dataSource: MOCK`, `offline: true` |
| Circuit breaker open | Upstream not called; falls straight to stale cache / mock |
