# RepoSense

Search GitHub repositories and get them ranked by popularity and activity.

**Stack:** Spring Boot 3.5 (Java 21) · PostgreSQL (full-text search, pgvector) · Caffeine cache · Flyway · Gemini, or Claude + Voyage AI (RAG assistant) · React 19 + Vite · Docker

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

## README assistant (RAG)

Ask questions in plain language ("Which library should I use to parse JSON in Java?") and get
an answer drawn from repository READMEs, with each claim cited as `[n]` and linked to the repository.

1. **Indexing** (`ReadmeIndexer`, every 5 min): takes up to 10 stored repositories whose README
   is not indexed yet or has been pushed to since, most popular first. Each README is fetched
   from GitHub, cleaned (badges, images and HTML removed) and split by section into chunks of at
   most 1,500 characters. The chunks are embedded (1,024 dimensions) with Gemini
   (`gemini-embedding-001`) or Voyage AI (`voyage-4`), and stored in Postgres with **pgvector** (HNSW index, cosine distance). A GitHub rate limit or
   an embeddings outage pauses the batch, and the next run retries it.
2. **Answering** (`POST /api/assistant/ask`): the question is embedded and the 20 nearest chunks
   are retrieved. Weak matches are dropped (cosine similarity below 0.6 with Gemini, 0.3 with
   Voyage: Gemini scores unrelated text higher), and the rest are grouped into at most 5 numbered
   sources, one per repository. The model (**Gemini** `gemini-3.5-flash`, or **Claude**
   `claude-opus-5-5`) answers from those sources only and cites them. When nothing relevant is
   found, the assistant says so without calling the model.

**Providers:** `GEMINI_API_KEY` alone turns the assistant on with Gemini for both steps;
otherwise `VOYAGE_API_KEY` and `ANTHROPIC_API_KEY` together use Voyage and Claude. Only the
chosen pair is created as beans (`AssistantProvider`). Vectors from different embedding models
cannot be compared, so after switching provider empty the `readme_chunks` table to re-index.

Guards: README text is passed as untrusted, tagged data and the model is told to ignore
instructions inside it. The answer is rendered as plain text. Answers are cached for 10 minutes,
and new questions are limited to 20 per minute across all users (`429` + `Retry-After`).
With Claude, server-side refusal fallbacks are on; with Gemini, an overloaded model (503) is
retried once. Latency is recorded in the `reposense.assistant` timer,
tagged `outcome=answered|no_match|cache`.

## API

| Endpoint | Description |
|---|---|
| `GET /api/repositories/search?keyword=` | Cache-first search (above) |
| `GET /api/github/search?query=` | Always queries GitHub and refreshes stored rows |
| `GET /api/repositories?page=&size=` | All stored repositories by score (size ≤ 100) |
| `GET /api/repositories/top` | Top 10 by stars (cached) |
| `GET /api/repositories/ranked` | Top 10 by score (cached) |
| `POST /api/assistant/ask` `{"question": "..."}` | RAG answer with cited sources (≤ 500 chars) |
| `GET /api/assistant/status` | Whether the assistant is on, and how many chunks are indexed |

## Running locally

Backend (needs PostgreSQL with the pgvector extension, e.g. Neon or the `pgvector/pgvector:pg16`
Docker image; Flyway creates the schema):

```bash
cd backend
export SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/reposense
export SPRING_DATASOURCE_USERNAME=postgres
export SPRING_DATASOURCE_PASSWORD=postgres
export GITHUB_TOKEN=ghp_...            # optional but recommended (higher rate limit)
export GEMINI_API_KEY=...              # optional: turns on the README assistant with Gemini
# or, instead: export VOYAGE_API_KEY=... ANTHROPIC_API_KEY=sk-ant-...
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
| `GEMINI_API_KEY` | – | Gemini key: turns the assistant on with Gemini embeddings and answers |
| `GEMINI_MODEL` | `gemini-3.5-flash` | Gemini model for answers |
| `GEMINI_EMBEDDING_MODEL` | `gemini-embedding-001` | Gemini embedding model |
| `ASSISTANT_PROVIDER` | `auto` | `auto` (Gemini if its key is set), `gemini` or `anthropic` |
| `VOYAGE_API_KEY` | – | Voyage AI key for embeddings (with `ANTHROPIC_API_KEY`, when not using Gemini) |
| `ANTHROPIC_API_KEY` | – | Claude API key for answers (with `VOYAGE_API_KEY`, when not using Gemini) |
| `ASSISTANT_MODEL` | `claude-opus-5-5` | Claude model for answers |
| `ASSISTANT_MAX_QUESTIONS_PER_MINUTE` | `20` | Budget guard across all users |
| `ASSISTANT_INDEXER_ENABLED` | `true` | Background README indexing |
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
cd frontend && npm test
```

The assistant is tested without API keys or cost: the Voyage and Gemini clients against `MockRestServiceServer`,
the Claude client (the real Anthropic SDK) against a local fake of the Messages API, and the whole
pipeline (index → pgvector search → sources passed to the model) on Postgres with a deterministic
word-hash embedding.

Unit tests cover scoring, the GitHub client (with `MockRestServiceServer`), saving search results,
the search flow, cache behavior and the HTTP layer. The integration tests run against a real
PostgreSQL with Testcontainers and are skipped when Docker is not available. CI runs everything
on each push (`.github/workflows/ci.yml`).
