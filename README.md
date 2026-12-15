# RepoSense

Search GitHub repositories and get them ranked by popularity and activity.

**Stack:** Spring Boot 3.5 (Java 21) · PostgreSQL (full-text search) · Caffeine cache · Flyway · React 19 + Vite · Docker

## How search works

`GET /api/repositories/search?keyword=...` is cache-first:

1. **Caffeine cache** (in memory, 10 min TTL), keyed by the normalized keyword.
2. **PostgreSQL full-text search** over name, description and language, using a generated,
   GIN-indexed `tsvector` column. Used when there are at least 5 matches synced in the last 24 h.
3. **GitHub Search API** otherwise. Results are upserted in one batch (unique on owner + name)
   and re-scored.

Score = `10·log10(stars+1) + 5·log10(forks+1) + freshness`, where freshness is up to 10 points
and decays with time since the last push.

GitHub rate limits return `503` with a `Retry-After` header; other GitHub failures return `502`.

## API

| Endpoint | Description |
|---|---|
| `GET /api/repositories/search?keyword=` | Cache-first search (above) |
| `GET /api/github/search?query=` | Always queries GitHub and refreshes stored rows |
| `GET /api/repositories?page=&size=` | All stored repositories by score (size ≤ 100) |
| `GET /api/repositories/top` | Top 10 by stars (cached) |
| `GET /api/repositories/ranked` | Top 10 by score (cached) |

## Running locally

Backend (needs a PostgreSQL database; Flyway creates the schema):

```bash
cd backend
export SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/reposense
export SPRING_DATASOURCE_USERNAME=postgres
export SPRING_DATASOURCE_PASSWORD=postgres
export GITHUB_TOKEN=ghp_...            # optional but recommended (higher rate limit)
./mvnw spring-boot:run
```

Frontend:

```bash
cd frontend
cp .env.example .env                    # points VITE_API_URL at http://localhost:8080
npm install
npm run dev
```

### Configuration

| Variable | Default | Purpose |
|---|---|---|
| `GITHUB_TOKEN` | – | GitHub token; without it search is limited to ~10 requests/min |
| `CORS_ALLOWED_ORIGINS` | localhost:5173/5174 and the Vercel frontend | Frontend origins allowed to call the API (`*` wildcards allowed) |
| `SHOW_SQL` | `false` | Log SQL statements |
| `VITE_API_URL` (frontend) | deployed backend | Backend base URL |

## Measuring search latency

Every search response says which layer answered and how long the backend took, in the
standard `Server-Timing` header (visible in the browser's dev tools, Network → Timing) and in
`X-Cache: HIT|MISS`. The frontend shows it under the search box.

The backend also records a Micrometer timer, `reposense.search`, tagged `source=cache|database|github`,
with p50/p95/p99 percentiles:

```bash
curl localhost:8080/actuator/metrics/reposense.search?tag=source:cache
curl "localhost:8080/actuator/metrics/reposense.search.percentile?tag=source:github&tag=phi:0.95"
curl "localhost:8080/actuator/metrics/cache.gets?tag=cache:repoSearch&tag=result:hit"
```

To get comparable numbers, run the benchmark script (Node 18+, no dependencies). It searches each
keyword once cold and then repeatedly, and prints p50/p95 per layer, the speedup and the hit rate:

```bash
node scripts/benchmark-search.mjs --url http://localhost:8080 --repeat 20 --json results.json
```

Restart the backend and run it again to measure the database layer as well: the restart empties
the in-memory cache, but Postgres keeps the rows.

## Tests

```bash
cd backend && ./mvnw test
```

Unit tests cover scoring, the GitHub client (with `MockRestServiceServer`), saving search results,
the search flow, cache behavior and the HTTP layer. The integration tests run against a real
PostgreSQL with Testcontainers and are skipped when Docker is not available. CI runs everything
on each push (`.github/workflows/ci.yml`).
