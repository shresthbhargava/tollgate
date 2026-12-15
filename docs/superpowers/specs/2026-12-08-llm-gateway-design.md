# Tollgate: an LLM gateway in Java (version 1 design)

Date: 2026-12-08, revised 2026-12-09
Status: approved. Milestone 1 built. Revision 2 (after the design review) approved.

**Revision 2 changes:** the cache is measured on a public dataset (Quora Question Pairs) plus our own changed-detail pairs; the cache is pitched honestly for repetitive traffic; per-provider paths, model rewriting and the streaming fallback rule are specified; an OpenAI-SDK compatibility test is added; team-key lookups get a short in-memory cache with a measured before and after; CivicOS becomes a milestone.

## 1. Why this exists

**The problem:** companies adding AI to their products call providers like Groq, Gemini and OpenAI straight from their apps. That causes four problems:
- they pay again for questions they've already answered
- their feature breaks when a provider is down or rate-limits them
- one buggy loop can run up a large bill
- nobody can see which team spends what

A gateway sits between the apps and the providers and handles all four in one place.

**Why this project, for this builder:** Shresth is a 3rd-year backend student (Java, Spring Boot, PostgreSQL, Redis, Kafka, pgvector, Groq) looking for a backend internship. His strongest resume line is a measured performance win (900ms to 27ms). This project applies the same skill, making backends fast and correct under load, to AI, which companies are spending money on now. It must produce **real, measured numbers** he can put on his resume and defend in an interview.

**Success looks like:**
- A public GitHub repo that anyone can run with one `docker compose up`.
- A README with an architecture diagram, design decisions, and measured results: cache hit rate, latency with and without the cache, how often the cache gave a wrong answer, and fallback behaviour during a simulated outage.
- A 2 to 3 minute demo video.
- Shresth can explain every component and every trade-off himself.

## 2. Goals, non-goals, anti-goals

**Goals (version 1)**
1. Any app can use the gateway by changing one setting: it accepts the OpenAI chat API format at `POST /v1/chat/completions`.
2. Each team gets its own API key.
3. Routing with automatic fallback across providers.
4. A two-layer cache: exact match, then semantic match, with a **safety check that refuses unsafe semantic matches** (the core technical contribution).
5. Per-key rate limits and spending budgets.
6. Usage events flow through Kafka into PostgreSQL and a Grafana dashboard.
7. A repeatable evaluation: a load test plus a test set that measures whether the cache gave correct answers.

**Non-goals (not in version 1)**
- An admin web UI. Keys and settings are managed through config and a small admin API.
- Caching streamed responses. Streaming passes through without caching.
- Guardrails or hiding personal data in prompts.
- Running in several regions or clusters, or using Kubernetes.
- Real billing or payments.
- Endpoints other than chat completions and embeddings.

**Anti-goals (failure even if it runs)**
- A cache that silently returns a wrong answer. A wrong cached answer is worse than a slow correct one.
- Made-up or cherry-picked numbers. Every number in the README comes from a script in the repo that anyone can rerun.
- Anything that needs a paid service or a credit card charge.
- Code Shresth can't explain line by line.
- Piling on features before the core path works and is tested.

## 3. Constraints

- **Budget: ₹0.** Use only free tiers and local tools.
- **Hardware: one laptop.** Everything must run locally with Docker. Ollama runs only a small embedding model by default; chat goes to the Groq and Gemini free tiers. Running chat models locally is optional.
- **Time:** about 3 to 4 weeks at student pace. Each milestone must work on its own, so stopping early still leaves something to show.
- **Free tiers change.** Look up the current Groq and Gemini limits during setup, and don't write limits into the code.
- **Accounts:** Shresth creates his own Groq and Gemini API keys. Keys live in a local `.env` file that is never committed.

## 4. Approaches considered

| Approach | What it is | Trade-off |
|---|---|---|
| **A. Standalone proxy (chosen)** | A separate service that speaks the OpenAI API. Apps point their base URL at it | Works with apps in any language and any OpenAI SDK, and is how real gateways such as LiteLLM and Portkey work. More moving parts to run |
| B. Spring Boot starter library | A library Java apps add to their code | Simpler, with no extra network hop, but works only in Java apps. Caching and budgets can't be shared across services, so it's less of a system and less to talk about |
| C. Sidecar per app | A small proxy runs next to each app | Fast locally, but budgets and caches are split across copies, and it adds deployment complexity that's hard to show on a laptop |

**Choice:** A. It's the most useful in practice and the strongest interview story. B can be added later as a thin client.

## 5. Design

### 5.1 Stack
- **Java 25 (LTS) and Spring Boot 4.x** (confirm the current stable versions at setup), using Spring MVC with **virtual threads**. This is simpler than WebFlux and handles many waiting AI calls well.
- **RestClient** for provider calls. Groq, Gemini and Ollama all offer OpenAI-compatible endpoints, so each provider adapter is thin: a base URL, a key, and error mapping.
- **Resilience4j** for timeouts, retries and circuit breakers.
- **PostgreSQL 17 with pgvector:** keys, routes, semantic cache entries and usage records.
- **Redis:** exact cache, rate-limit counters and budget counters.
- **Kafka** (Confluent image, KRaft mode, no ZooKeeper): usage events.
- **Ollama** with `nomic-embed-text`: embeddings for the semantic cache.
- **Micrometer, Prometheus and Grafana:** metrics and dashboard.
- **Flyway:** database migrations.
- **Testing:** JUnit 5, Testcontainers and WireMock to fake providers. **k6** for load tests.
- **Everything in `docker compose`.** GitHub Actions runs the tests on every push.

### 5.2 Request flow

```
client --(OpenAI-format request + team key)--> Tollgate
  1. Authenticate key (Postgres, cached in memory briefly)
  2. Rate limit + budget check (Redis)          -> 429 / 402 if over
  3. Resolve model alias -> ordered provider list
  4. If cacheable:
       a. exact cache lookup (Redis)            -> hit: return
       b. semantic lookup (pgvector, per team)  -> candidate
       c. safety guard on candidate             -> pass: return / fail: miss
  5. Call providers in order with timeout + circuit breaker; fall back on failure
  6. Store response in caches (if cacheable)
  7. Record usage (tokens, cost, latency, cache result, provider) -> Kafka
  8. Return response with headers: X-Tollgate-Cache, X-Tollgate-Provider
```

### 5.3 Routing and fallback
- Clients ask for a **model alias** such as `fast` or `smart`. Config maps each alias to an ordered list of (provider, provider's model name), such as `groq: llama-... -> gemini: gemini-...flash`.
- Clients may also name one provider directly as `provider/model` (for example `groq/llama-...`). That is a single target with no fallback. Any other model name is rejected with 400.
- **Each provider has its own base URL**, and the gateway appends `/chat/completions`. Paths differ: Groq is `https://api.groq.com/openai/v1`, Gemini is `https://generativelanguage.googleapis.com/v1beta/openai`, Ollama is `http://localhost:11434/v1`.
- **The gateway rewrites the `model` field** to each provider's own model name before sending.
- **Fall back** on a timeout, connection failure, 5xx, 429, 401/403 (our key for that provider is bad) or 404 (model removed). Any other 4xx means the client's request is bad, so it is returned immediately without falling back.
- **When every provider fails:** all rate-limited gives 429 with the smallest `Retry-After` seen; all timed out gives 504; anything else gives 502. Provider error details are never passed to the client.
- **Streaming:** fallback is only possible before the first byte reaches the client. The gateway waits for a provider's 2xx status before writing anything, so a provider that fails up front is still skipped. A stream that breaks partway is cut off and cannot be retried.
- A circuit breaker per provider (Resilience4j) skips a provider that keeps failing, then tries it again after a short wait. Rate limits (429) don't count against it: busy is not broken.
- A provider with no API key configured is skipped without being called (found while building: Gemini answers a bad key with 400, which would look like the client's fault). Local Ollama uses a dummy key.
- The embedding model is warmed up at startup, since Ollama's first load can exceed the embedding timeout (found in the Docker run). The warm-up has its own 5 s timeout.
- On the request path the semantic lookup has a budget (found by the load test): at most 4 embeddings in flight, 250 ms each. Beyond that the lookup is skipped and counted, and the request goes to a provider.
- The vector search runs with planner settings that keep it on the HNSW index (found by the load test): no full-table or bitmap scans, a fresh plan per call, iterative scan for the team filter.
- Response headers say which provider and model answered.
- **Drop-in proof:** a test uses OpenAI's official Java SDK, pointed at the gateway, to show existing apps only change their base URL.

### 5.4 Cache (the core contribution)
**Where it helps, stated honestly:** a cache saves money only when people ask similar things repeatedly, as with support bots, FAQ assistants and internal help desks. Open-ended chat rarely repeats. The README presents the cache for repetitive traffic and does not claim savings beyond what is measured.

**When a request may be cached:** only when `temperature` is 0 or missing, it isn't streaming, there are no tools or function calls, `n` is 1 or missing, and the client hasn't sent `X-Tollgate-Cache: off`. Only complete answers are stored (`finish_reason` is `stop`), never cut-off ones. Caches are **separate per team**, so one team never sees another team's answers.

**Exact layer:** Redis key = team + hash of the request in a canonical form (keys sorted; fields that don't change the answer, such as `user`, removed). Has an expiry time.

**Semantic layer:** embed the last user message with Ollama `nomic-embed-text` (768 numbers). Everything else in the request (alias, system prompt, earlier turns, settings) is hashed into a *context hash*. Search pgvector for the nearest entry with the same team and context hash. A candidate must be above a similarity threshold, which the evaluation sets. If Ollama is down, the semantic layer is skipped and the request is still served.

**Safety guard:** before returning a semantic hit, compare the specific details of both questions. If any check finds a difference, it's a miss:
- numbers and IDs (`order 123` vs `order 124`; `1,000` and `1000` count as equal)
- emails and URLs
- quoted text
- negation (`can I` vs `can't I`)
- names: capitalised words that aren't the first word of a sentence (`Paris` vs `London`)

Each check can be turned on or off, so the evaluation can show what each one is worth.

**Response header** `X-Tollgate-Cache`: `exact`, `semantic`, `guard` (a candidate was found but the guard refused it), `miss`, or `skip` (not cacheable).

**Evaluation (public data, repeatable):**
- **Quora Question Pairs:** a public dataset of question pairs that people labelled as asking the same thing or not. A script takes a balanced sample.
- **Changed-detail pairs:** about 100 pairs we write where only a detail changes (an order number, a city, a date, a negation). These are the cases a semantic cache gets dangerously wrong.
- The tool reports, for several thresholds, with and without the guard:
  - hit rate on same-meaning pairs
  - **false-hit rate**: different-meaning pairs that would get the wrong answer

These are the headline numbers for the README.

**Exact-only requests (added in milestone 7):** a client can send `X-Tollgate-Cache: exact`. Tollgate then serves exact repeats but makes no embedding and stores nothing semantic. Measured on CivicOS: for classifying complaints, a near-match gave the wrong category 2 times in 12, all on romanized Hindi, while exact repeats were never wrong. See [the case study](../../civicos-case-study.md).

**Embeddings from a separate service (added in milestone 7):** `EMBEDDING_URL` can point at a different Ollama from chat. On a 6 GB GPU one Ollama swaps the chat and embedding models, and each embedding then takes seconds; a CPU-only Ollama answers in about 45 ms.

### 5.4b Key lookup cache
Every request currently looks up its key in PostgreSQL. Add a short in-memory cache (30 seconds) of valid keys, cleared immediately when a key is revoked. Unknown keys are not cached, so random keys can't fill memory. Measure the request time before and after with the milestone 6 load test.

### 5.5 Keys, limits and budgets
- Admin API, protected by one admin secret: create and revoke team keys, set a key's rate limit, set a team's monthly budget, and read a team's spend this month.
- Keys are stored hashed. The plain key is shown once, when it's created.
- **Rate limit per key** (a runaway app is one key): a token bucket in Redis, in a Lua script so check and update happen in one step. The script uses Redis's own clock, so several gateway copies agree on time. Default 60 requests a minute; a key can have its own. Over the limit gives 429 with `Retry-After`.
- **Budget per team** (money belongs to a team, which may have several keys), in US dollars, since providers price in dollars. Default $5 a month. Spend is kept in Redis per team per calendar month (UTC), in millionths of a dollar so no rounding errors build up.
- **Cost** = prompt tokens × input price + answer tokens × output price, from a price table in config (dollars per million tokens). Free-tier calls really cost nothing, so the table uses the providers' published paid prices: it shows what the traffic would cost, and the README says so. A model missing from the table is charged a deliberately high default price, so it can't be used to dodge a budget. Local Ollama is free. Each answer carries `X-Tollgate-Cost-Usd`.
- **Over budget gives 402** with type `insufficient_quota`. Not 429: OpenAI SDKs automatically retry 429, and retrying a budget block only wastes requests.
- **Cached answers are still served when a team is over budget**, since they cost nothing. The budget is checked only before calling a provider.
- **Streamed answers:** providers only report token counts in a stream if asked, so the gateway adds `stream_options.include_usage` to streamed requests. If the client didn't ask for it, the extra usage-only event is removed before it reaches the client. If a provider reports no usage, tokens are estimated as characters ÷ 4.
- **Known limits:** the budget is a soft limit. It is checked before each request, so a request in flight, or many at once, can take a team slightly over. If Redis is down, limits are not enforced (requests still work) and that is logged. Spend lives only in Redis until milestone 5 records usage in PostgreSQL.

### 5.6 Usage pipeline and dashboard
- **One usage event per authenticated request**, including refused ones (rate limit, budget, every provider failing), since refusals matter on a dashboard too. Fields: event id, time, team, key id, route (the alias, or `direct` for `provider/model`), provider and model that answered, HTTP status, error type, cache result, prompt and answer tokens (and whether estimated), cost in millionths of a dollar, latency, whether streamed, and the providers that failed before one answered.
- The event id is also sent to the client as `X-Tollgate-Request-Id`, so one request can be traced from a client's log to its usage row.
- **Kafka:** Confluent's Kafka image in KRaft mode (no ZooKeeper), the same image in tests and in Docker Compose. This replaces the earlier Redpanda choice: it is real Kafka, and the image is already on the laptop. Topic `tollgate.usage`, 3 partitions, keyed by team so one team's events stay in order.
- **Producer:** sends after the answer, off the request's path, so Kafka never slows or breaks a request. Idempotent producer with `acks=all`. If Kafka is down, the client library holds events in memory and retries for 30 seconds; after that the event is logged and dropped, and the `tollgate.usage.events{result="dropped"}` metric counts it.
- **Consumer** (in the same app): reads in batches and writes each batch with one batched insert, `on conflict (id) do nothing`, so an event delivered twice is stored once. An event that can't be parsed is logged and skipped. If PostgreSQL is down, the batch is retried every 2 seconds until it succeeds, so nothing is lost.
- **PostgreSQL is the source of truth for spend.** Redis keeps the fast counter used for budget checks. If this month's counter is missing from Redis (restart, eviction), it is rebuilt from the `usage_events` table. Events still in Kafka at that moment are not counted yet: the budget stays a soft limit.
- **Admin report:** `GET /admin/usage?month=2026-12` gives each team's requests, cache hits, tokens and cost for the month, from PostgreSQL.
- **Metrics:** Micrometer with Prometheus format, served by Actuator on a separate port (9091) that is not published outside Docker, since metrics include team names. Only `health` and `prometheus` are exposed.
  - `tollgate.requests`: a timer with a latency histogram, tagged by provider, cache result and status.
  - `tollgate.team.requests`, `tollgate.team.cost.usd`, `tollgate.team.tokens`: per team.
  - Resilience4j's own circuit breaker metrics, for provider failures and open circuits.
  - Tags never include the raw model string a client sent, since that is unbounded.
- **Dashboard:** Grafana with the Prometheus data source and the dashboard provisioned from files in `monitoring/`, so `docker compose up` shows it with no clicking. Panels: requests per second by provider, p50 and p95 latency, cache hit rate, spend per team, errors by status, circuit breaker state and dropped usage events. Read-only anonymous access, bound to 127.0.0.1.

### 5.6b Load test
- **Goal:** measure the gateway, not the AI. Real providers vary by seconds and have free-tier rate limits, so the load test uses a **fake provider** (WireMock) that answers in a fixed 300 ms, about a fast Groq answer. The gateway's cost is then its time minus that 300 ms.
- **Setup:** the normal Docker Compose stack plus `loadtest/docker-compose.loadtest.yml`, which adds the fake provider and points `groq` and `gemini` at it. k6 runs from its Docker image on the same network, so nothing is installed. A runner script switches the fake provider's behaviour through WireMock's admin API and restarts the gateway only when its own config must change.
- **Scenarios** (each at a fixed arrival rate, so latency is compared at equal load):
  1. **Overhead:** the fake provider called directly vs through the gateway (cache off), 200 requests a second.
  2. **Key cache:** the same, with the key cache on (30 s) and off (every request reads PostgreSQL).
  3. **Exact cache hits:** the same question again and again, vs the provider.
  4. **Semantic cache cost:** cacheable new questions (each needs an embedding from Ollama) vs cache off, at a rate Ollama on a laptop can take.
  5. **Hanging provider:** the primary provider stops answering (read timeout 2 s); the second answers. Circuit breaker on vs effectively off. Measures success rate and latency.
  6. **Maximum throughput:** the arrival rate rises until latency or errors climb.
- **Honesty rules:** everything runs on one laptop (gateway, databases, Kafka, WireMock and k6 share the CPU), so the README states the hardware and says the absolute numbers are a floor, not a server benchmark. Each scenario warms up first and is reported with p50, p95, p99, success rate and achieved rate. Raw k6 summaries are saved in `loadtest/results/`.
- **Done separately:** the demo video and an online demo.

### 5.7 Milestones (each one shippable)
1. **Proxy (done):** one provider (Groq), OpenAI-compatible endpoint with streaming pass-through, team keys, Docker Compose, CI.
2. **Fallback:** providers, aliases, model rewriting, circuit breakers, key lookup cache, OpenAI SDK compatibility test.
3. **Cache:** exact layer, semantic layer, safety guard, evaluation tool with Quora pairs and changed-detail pairs.
4. **Limits and budgets.**
5. **Usage pipeline:** Kafka, Postgres and the Grafana dashboard.
6. **Proof:** k6 load test (including the key cache before and after), README with diagram and measured results, demo video, light online demo.
7. **CivicOS:** route CivicOS's AI calls through Tollgate, report real numbers, and publish a short write-up.

## 6. Left to the builder
- Package layout, class names and the exact database schema.
- The exact patterns for pulling out values in the safety guard, refined using the test set.
- The cache expiry time and the similarity threshold (chosen from evaluation data).
- Which Groq and Gemini models go behind each alias (based on the current free tiers).
- Where to host the light online demo (Render, Oracle Always Free, or similar), chosen at milestone 6.

## 7. Open decisions (check these)
- Name "Tollgate" (easy to change).
- Standalone proxy over a library (section 4).
- Spring MVC with virtual threads rather than WebFlux.
- Kafka in KRaft mode (no ZooKeeper) with one broker for local runs. Redpanda was considered; real Kafka was already on the laptop.
- Streaming is passed through but not cached in version 1.
- Ollama is used only for embeddings by default, to keep laptop load low.
- The budget uses published paid prices to show what the traffic would cost, since free-tier calls cost ₹0.
- CivicOS (which already uses Groq) is milestone 7, so the project ends with real usage, not only a demo.
- Default similarity threshold 0.92 and all guard checks on until the evaluation says otherwise (safe first).
- `nomic-embed-text` gets the same `clustering: ` prefix on both sides, since the comparison is question to question.
