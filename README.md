# Tollgate

An LLM gateway in Java. Apps send OpenAI-format requests to Tollgate with a team key. Tollgate answers from its cache when it safely can, and otherwise tries AI providers in order until one answers.

It comes with a web console, where you can ask a question and see the road it took:

![The playground: "What is the capital of Austria?" was 100% similar to an earlier question about Australia, but the names differ, so Groq gave a fresh answer](docs/images/console-playground.png)

What happens to one request:

```mermaid
flowchart LR
    app([Your app]) -->|OpenAI format + team key| key{Key valid?}
    key -->|no| r401[401]
    key -->|yes| rate{Under the key's<br/>rate limit?}
    rate -->|no| r429[429 + Retry-After]
    rate -->|yes| exact{Exact cache<br/>Redis}
    exact -->|hit| answer([Answer])
    exact -->|miss| semantic{Similar question?<br/>pgvector}
    semantic -->|yes, and the safety<br/>guard agrees| answer
    semantic -->|no, or guard refuses| budget{Team within<br/>budget?}
    budget -->|no| r402[402]
    budget -->|yes| groq[Groq]
    groq -->|fails or circuit open| gemini[Gemini]
    gemini -->|fails or circuit open| ollama[Ollama, local]
    groq & gemini & ollama --> answer
    answer -.->|usage event, after the answer| kafka[(Kafka)] -.-> pg[(PostgreSQL<br/>usage_events)]
```

Where things live:

```
                         +--> Redis       (exact cache, rate limits, spend counters)
                         +--> PostgreSQL  (team keys, budgets, semantic cache with pgvector, usage)
                         +--> Ollama      (embeddings)
your app --(team key)--> Tollgate
                         +--> Groq --fails--> Gemini --fails--> Ollama (local)
                         +--> Kafka --> usage writer --> PostgreSQL (usage_events)
                         +--> Prometheus --> Grafana dashboard
```

## Status

- [x] 1. Proxy: team keys, streaming, error handling
- [x] 2. Fallback across providers, circuit breakers, key lookup cache, OpenAI SDK compatibility
- [x] 3. Exact and semantic cache with a safety guard, plus an evaluation tool
- [x] 4. Rate limits per key, monthly budgets per team, cost of every answer
- [x] 5. Usage pipeline (Kafka into PostgreSQL), metrics and a Grafana dashboard
- [x] 6. Load test and measured results (and two bugs it found)
- [x] 7. CivicOS running through Tollgate: [case study](docs/civicos-case-study.md)
- [x] 8. Web console: playground, overview, teams and keys, request history
- [x] 9. Demo mode and an HTTPS setup for a public server

## The safety guard: the core idea

A semantic cache reuses an answer when a new question *means the same* as an old one. Embedding models are bad at details: to them, "Refund order 4812" and "Refund order 4813" look identical. Returning order 4812's answer for order 4813 is worse than no cache at all.

So before a semantic hit is returned, the safety guard compares the specific details of both questions: numbers and IDs, emails and URLs, quoted text, negation ("not", "can't", "without"), and names. If any differ, it's a miss.

**Measured on 84 hand-written pairs** (`data/eval/changed-detail-pairs.tsv`), with `nomic-embed-text` at the default threshold of 0.92:

| | Wrong cached answers | Correct cache hits |
|---|---|---|
| Without the guard | 87% (47 of 54) | 63% (19 of 30) |
| **With the guard** | **13% (7 of 54)** | **63% (19 of 30)** |

The guard blocked every wrong answer caused by a changed number, ID, name, email, URL or quoted phrase, and refused none of the correct hits. The 7 that still get through change meaning with an ordinary word: "upgrade" vs "downgrade" (similarity 1.000), "open" vs "close", "good" vs "bad". No simple rule catches those. Full report: [`data/eval/results/changed-detail-pairs.md`](data/eval/results/changed-detail-pairs.md).

These pairs are written to be hard, so they show the risk, not typical traffic.

**Measured on 1,000 real questions from Quora Question Pairs** (500 pairs people labelled "same question", 500 "different"):

| Approach | Correct cache hits | Wrong cached answers |
|---|---|---|
| Threshold 0.92, no guard | 58.0% | 19.2% |
| Threshold 0.96, no guard (the usual "just be stricter" fix) | 27.2% | 8.4% |
| **Threshold 0.92 with the guard** | **43.8%** | **7.8%** |

Being stricter with the threshold alone halves the useful hits to reach the same safety. The guard reaches slightly better safety while keeping about 61% more hits (43.8% vs 27.2%). At every threshold, the guard gives a better balance than the threshold alone.

The guard has a cost: it also refuses some correct hits, mostly through the names check (it blocks 40 wrong answers and 42 correct ones). Some "wrong answers" that remain are arguably label noise in the dataset, such as "Why is my life getting so complicated?" vs "Why is my life so complicated?". Full report: [`data/eval/results/qqp-sample.md`](data/eval/results/qqp-sample.md).

**Iteration: a fairer names check.** The first version compared capitalised words exactly, so "UPSC" vs "upsc", or a name opening a sentence ("PostgreSQL vs MySQL"), refused correct hits. Now a name only blocks a match when it appears nowhere in the other question, in any case or position:

| Names check | Quora: hits / wrong | Hand-written: hits / wrong |
|---|---|---|
| Exact match (v1) | 42.6% / 7.4% | 60.0% / 13.0% |
| Appears anywhere (v2, current) | 43.8% / 7.8% | 63.3% / 13.0% |

On the hand-written pairs it is strictly better: one more correct hit, no more wrong answers. On Quora it is a small trade: 6 more correct hits for 2 more wrong answers out of 500 each, close to noise. I kept v2 because its rule is simpler to explain and it removes a known false refusal. Reports for v1: [`data/eval/results/qqp-sample-names-v1.md`](data/eval/results/qqp-sample-names-v1.md), [`data/eval/results/changed-detail-pairs-names-v1.md`](data/eval/results/changed-detail-pairs-names-v1.md).

**Where a semantic cache helps:** only when people ask similar things repeatedly, as with support bots, FAQ assistants and internal help desks. Open-ended chat rarely repeats.

## Run it

You need Docker. Groq and Gemini keys are optional: without them, the `fast` alias falls back to Ollama on your computer.

1. Install [Ollama](https://ollama.com) and pull the embedding model and a chat model:

```powershell
ollama pull nomic-embed-text
```

```powershell
ollama pull qwen2.5-coder
```

   With a small GPU (6 GB or less), Ollama can't hold a chat model and the embedding model at once and swaps them, so every embedding misses its 250 ms budget and the semantic cache is skipped. Run a second, CPU-only Ollama for embeddings (about 45 ms each) and set `EMBEDDING_URL` to it, for example `http://host.docker.internal:11435/v1`. Details in the [case study](docs/civicos-case-study.md).

2. Copy `.env.example` to `.env` and fill it in.
3. Start everything:

```powershell
docker compose up --build
```

4. Open http://localhost:8080 and sign in with your `ADMIN_SECRET`. The playground has four questions to try in order, and **Teams and keys** makes a key for your app.

Or do it all from a terminal. Create a team key (use your `ADMIN_SECRET`):

```powershell
$key = (Invoke-RestMethod http://localhost:8080/admin/keys -Method Post -Headers @{Authorization="Bearer YOUR_ADMIN_SECRET"} -ContentType application/json -Body '{"team":"support"}').key
```

Ask something, then ask it again and see `X-Tollgate-Cache` change from `miss` to `exact`:

```powershell
(Invoke-WebRequest http://localhost:8080/v1/chat/completions -Method Post -UseBasicParsing -Headers @{Authorization="Bearer $key"} -ContentType application/json -Body '{"model":"fast","messages":[{"role":"user","content":"Refund order 4812"}]}').Headers
```

### The console

| Screen | What it's for |
|---|---|
| Playground | Ask a question and see each stop it made: memory, the details check, each provider, and what it cost |
| Overview | Questions over time, how many memory answered, money saved, and which providers are working |
| Teams and keys | Create and turn off keys, change a team's budget, see who spent what |
| Requests | What happened to each request, with filters. Questions and answers are never stored here |

![The overview: totals, questions over time and providers](docs/images/console-overview.png)

It works on a phone-sized screen, in light and dark, and with the keyboard alone. Filters are kept in the address, so a filtered view can be refreshed, bookmarked or shared. The admin secret stays in the browser tab until you sign out or close it.

The console is a React app in `console/`, built into the gateway's image, so there is nothing extra to run. To work on it, start the stack, then run `npm install` and `npm run dev` in `console/`.

### Share it from your computer

One command gives the demo a public `https` link, free and without an account, through a [Cloudflare quick tunnel](https://developers.cloudflare.com/tunnel/get-started/quick-tunnels/):

```powershell
.\share.ps1
```

Take it offline again with:

```powershell
.\share.ps1 -Stop
```

Visitors reach a second gateway in demo mode, where signing in is switched off. They get 20 questions an hour each, and 80 a day between them may reach a provider. Watch their traffic in your own console by choosing the team `demo`. The link works while your computer is awake, is different every time, and comes without any promise of uptime, so it suits showing someone and not a CV.

### Put it online

`docker-compose.online.yml` runs Tollgate on a public server with HTTPS and a demo mode. Visitors can use the playground and see the demo's own traffic without signing in. They get 20 questions an hour each, and 80 a day between them may reach a provider. Everything else needs the admin secret. Steps for a small Azure server: [docs/deploy.md](docs/deploy.md). What could go wrong and what stops it: [the design](docs/superpowers/specs/2026-12-20-online-demo-design.md).

### Demo

With the stack running, `demo/demo.ps1` walks through Tollgate in about 2 minutes: a cache miss, an exact hit, a semantic hit, the safety guard refusing a question with a different order number, a rate limit, and fallback from Groq to Gemini. It ends with what each request cost. Open http://localhost:3000 beside it to watch the dashboard move.

```powershell
.\demo\demo.ps1
```

It pauses between scenes; `-NoPause` runs straight through, and `-SkipFallback` skips the two gateway restarts the fallback scene needs. Each run uses a new team, so nothing cached earlier is reused. One run uses about 3 Groq requests.

To make a video of a run: set `TOLLGATE_DEMO_RECORD` to a file and run `demo.ps1 -NoPause`. Every line is saved with its time and colour. Then `python demo/render.py <file> demo/out/tollgate-demo.mp4 --dashboard <screenshot.png>` draws it as a 1080p terminal video with the run's own timing (needs `pip install pillow imageio-ffmpeg`).

### Models
| You send `model` | What happens |
|---|---|
| `fast` | Groq `openai/gpt-oss-20b`, then Gemini `gemini-3.5-flash-lite`, then local Ollama |
| `smart` | Groq `openai/gpt-oss-120b`, then Gemini `gemini-3.5-flash` |
| `groq/<model>` | That provider and model only, no fallback (for example `groq/openai/gpt-oss-120b`) |

Aliases live in `src/main/resources/application.yml`. Provider model names change often (checked against both providers on 2026-12-09). A retired model shows in the gateway log as `Provider groq failed (FAILED: HTTP 404)`.

### Response headers

| Header | Meaning |
|---|---|
| `X-Tollgate-Cache` | `exact`, `semantic`, `guard` (similar question found, guard refused it), `miss`, or `skip` (not cacheable) |
| `X-Tollgate-Provider`, `X-Tollgate-Model` | Who answered |
| `X-Tollgate-Cost-Usd` | What the answer cost, e.g. `0.000011`. Cached answers cost `0.000000` |
| `X-Tollgate-Request-Id` | The id of this request's usage record, to trace it from your logs |
| `X-Tollgate-Similarity` | How close the earlier question was, e.g. `0.991`. Only for `semantic` and `guard` |
| `X-Tollgate-Guard` | What differed, for `guard`: for example `numbers` or `names` |
| `X-Tollgate-Failed-Providers` | Providers passed over before the answer, and why, e.g. `groq:rate_limited` |

Send `X-Tollgate-Cache: off` to bypass the cache, or `X-Tollgate-Cache: exact` to use exact matches only. Exact-only is for tasks where a near-match can be wrong, such as classification: measured on CivicOS, 2 of 12 semantic answers were wrong (see the case study).

### Admin API

Everything the console shows comes from these, so scripts can use them too. All need `Authorization: Bearer YOUR_ADMIN_SECRET`.

| Request | What it does |
|---|---|
| `GET /admin/keys` | Lists keys by their last characters. The full key is only ever shown when it is created |
| `POST /admin/keys`, `DELETE /admin/keys/{id}` | Creates a key, turns one off |
| `GET /admin/teams` | Each team's requests, spend, budget and working keys this month |
| `PUT /admin/teams/{team}/budget` | Sets a monthly budget |
| `GET /admin/overview?hours=24&team=&zone=` | Totals, traffic per hour and provider health. Above 48, `hours` must be whole days (like 168) and traffic is per day |
| `GET /admin/requests?team=&cache=&provider=&failed=&limit=&before=` | Past requests, newest first |

`GET /v1/models` needs a team key instead, and lists the model names you can send.

### Limits and budgets

- **Rate limit per key:** 60 requests a minute by default, or set your own when creating a key with `"rateLimitPerMinute": 10`. Over the limit gives `429` with `Retry-After`.
- **Budget per team:** $5 a month by default, shared by all of a team's keys. Over budget gives `402` with type `insufficient_quota`. Cached answers are still served, since they cost nothing.
- **Cost** comes from the price table in `application.yml`: the providers' published paid prices per million tokens. Free-tier calls really cost nothing; the table shows what the same traffic would cost on a paid plan. Local Ollama is free. A model missing from the table is charged a deliberately high default, so it can't be used to dodge a budget.

```powershell
Invoke-RestMethod http://localhost:8080/admin/teams/support/budget -Method Put -Headers @{Authorization="Bearer YOUR_ADMIN_SECRET"} -ContentType application/json -Body '{"monthlyUsd":2.50}'
```

```powershell
Invoke-RestMethod http://localhost:8080/admin/teams/support/usage -Headers @{Authorization="Bearer YOUR_ADMIN_SECRET"}
```

### Usage and the dashboard

Every request that gets past the key check, answered or refused, becomes one usage event. It goes to Kafka off the request's path, and a consumer in the gateway writes it to the `usage_events` table in PostgreSQL.

- **Dashboard:** open http://localhost:3000. Grafana shows requests by provider, latency (provider answers vs cache hits), cache hit rate, responses by status, spend per team, circuit breaker state, provider failures and dropped usage events. It is set up from files in `monitoring/`, so there is nothing to click. Rates need a minute of steady traffic to show: Prometheus measures change between samples, so the very first request of a new kind (a new team, status or cache result) is not visible as a rate.
- **Monthly report per team**, from PostgreSQL:

```powershell
Invoke-RestMethod "http://localhost:8080/admin/usage?month=2026-12" -Headers @{Authorization="Bearer YOUR_ADMIN_SECRET"}
```

- **Prometheus** is at http://localhost:9090. The gateway serves metrics on port 9091 inside Docker only, because they include team names.

## Tests

Needs Java 25 and Docker. The tests start a real PostgreSQL, Redis and Kafka, and fake Groq, Gemini and Ollama servers, so no API keys are needed.

```powershell
mvn test
```

The console's tests need Node 24. Run `npm install` once, then `npm test`, in `console/`.

## Real use: CivicOS

CivicOS, a civic-complaints site, now sends its AI calls through Tollgate. Classifying a complaint took 1.69 s through Groq; the same complaint again took 8 ms from the cache. Replaying 182 labelled complaints showed four things:
- CivicOS's prompt layout made every complaint look like every other one to the semantic cache. The safety guard refused all 161 such matches.
- On a 6 GB GPU, one Ollama can't serve chat and embeddings together.
- Quotation marks around a complaint turn semantic matching off.
- Semantic matches gave the wrong category 2 times in 12, all on romanized Hindi.

So CivicOS classifies with exact matches only (`X-Tollgate-Cache: exact`). Full write-up: [docs/civicos-case-study.md](docs/civicos-case-study.md).

## Load test

k6 sends requests at a fixed rate (an open model: new requests keep arriving even when the gateway slows down, like real users). The AI provider is a fake (WireMock) that always answers in 300 ms, so any time above 300 ms is Tollgate's.

Everything runs on one laptop in Docker: an i5-12450HX (8 cores) with 16 GB RAM, shared by the gateway, PostgreSQL, Redis, Kafka, the fake provider, Ollama and k6. Read these numbers as a floor, not a server benchmark. All runs: 0% failed requests unless shown. Full results: [loadtest/results/summary.md](loadtest/results/summary.md).

| What | Result |
|---|---|
| Gateway overhead at 200 req/s (vs calling the fake provider directly) | +2.5 ms p50, +3.9 ms p95 (303.2 / 305.1 ms vs 300.7 / 301.2 ms) |
| Exact cache hit at 200 req/s | 1.4 ms p50, 2.8 ms p95 |
| Key lookup cache | Saves 1.1 ms p50, 2.9 ms p95, 7.2 ms p99 at 200 req/s |
| Semantic cache miss (embedding + vector search) at 20 new questions/s | +63 ms p50 (370.5 vs 307.7 ms) |
| Primary provider hangs, 20 req/s | 2,309 ms p50 without the circuit breaker; 307.7 ms with it |
| Highest rate held | 900 req/s with p95 365 ms. At 1,200 req/s the laptop falls behind (1,170 req/s achieved, p95 1,019 ms) while direct calls still take 301 ms, so the limit is the gateway on this machine |

### Two bugs the load test found

**1. A busy embedding service slowed every request.** Each new question needs an embedding from Ollama. Above about 20 new questions a second Ollama falls behind, and every request queued for it:

| New questions/s | Before: p50 / p95 | After: p50 / p95 |
|---|---|---|
| 20 | 420 / 488 ms | 371 / 405 ms |
| 40 | 1,659 / 3,058 ms | 370 / 420 ms |
| 80 | 5,344 / 6,495 ms | 349 / 419 ms |

The fix: the semantic lookup gets a budget. At most 4 embeddings run at once and each may take 250 ms. Beyond that the request skips the semantic lookup and goes to a provider. A lookup must never cost more than a hit could save. Skips are counted (`tollgate_cache_semantic_skipped_total`). Over the three "after" runs, 1,192 questions skipped the lookup because Ollama was busy: those can't be cache hits, which is the price.

**2. The vector index wasn't used.** After the first fix, latency got worse: p50 8.8 s at 40 questions/s, and the database connection pool ran out. By then the cache held about 6,000 questions for the test team. Two causes:
- PostgreSQL's planner thought scanning all of the team's rows (20-40 ms, growing with the cache) was cheaper than the HNSW vector index (about 1 ms).
- After five uses the JDBC driver prepares the statement on the server, and PostgreSQL can switch to a generic plan. A generic plan doesn't know the vector, so it can't use the vector index: 750 ms per search.

The fix: the search runs in its own transaction with planner settings (no full-table scans, a fresh plan for each call, and pgvector's iterative scan so filtering by team still finds rows). Search p95 is now 5.6 ms with 12,000 cached questions. A test checks the plan of the prepared statement after six runs, and fails without the fix.

### When the semantic cache pays off

A miss costs about 63 ms (embedding + search). A hit costs about the same and saves the provider call. If a provider call takes T ms, the cache saves time when the hit rate is above about 63 / T: 21% with a 300 ms provider, about 6% with a 1-second one. With a paid provider, every hit also saves money, and a miss costs nothing extra because the embeddings run locally.

### Run it

Needs Docker. The semantic scenario also needs Ollama running with `nomic-embed-text`.

```powershell
.\loadtest\run.ps1
```

All scenarios take about 20 minutes. Choose some with `-Scenarios overhead,cache,semantic,keycache,hang,throughput`, or rebuild the summary from saved results with `-Scenarios report`.

On this laptop the Docker VM's clock sometimes jumps during a run, so a few requests appear to take about 87 seconds, or a negative time. Any timing longer than the 30-second client timeout can't be real. Those are left out of the percentiles and counted in the "Left out" column; a direct call to the fake provider shows the same thing.

## Evaluation

Needs Ollama running with `nomic-embed-text`.

```powershell
mvn -q compile exec:java "-Dexec.args=data/eval/changed-detail-pairs.tsv"
```

To measure on Quora Question Pairs, download a sample first (about 2 MB from the Hugging Face dataset API), then evaluate it:

```powershell
mvn -q compile exec:java "-Dexec.mainClass=dev.tollgate.eval.QqpSample" "-Dexec.args=500"
```

```powershell
mvn -q compile exec:java "-Dexec.args=data/eval/qqp-sample.tsv"
```

## Design decisions

| Decision | Why |
|---|---|
| Virtual threads, not WebFlux | Requests spend their time waiting on providers. Virtual threads make waiting cheap and keep the code simple |
| Fallback only before the first byte | Once part of an answer reaches the client, switching provider would send a mixed answer |
| 401/403/404 from a provider trigger fallback; other 4xx don't | Those mean our key or model is wrong at that provider. Other 4xx mean the client's request is wrong, and another provider won't fix it |
| Rate limits don't open the circuit | Busy is not broken. The circuit breaker is for providers that are failing |
| Providers with no key are skipped | They can only fail, and some answer with a 400 that would look like the client's mistake |
| Only complete answers are cached | A cut-off answer (`finish_reason: length`) would be served again and again |
| Semantic matches need the same context | The same question under a different system prompt can need a different answer |
| A cache failure is a miss, never an error | The cache is an optimisation; the gateway must work without it |
| Only key hashes are stored, with a 30-second in-memory cache | A leaked database gives no usable keys, and most requests skip the database. Revoking clears the cache at once |
| Admin API is closed if no secret is set | A missing setting should never open access |
| Rate limit is a token bucket in a Redis Lua script | Check and update happen in one step, so two requests can't both take the last token. It uses Redis's clock, so several gateway copies agree on time |
| Rate limit per key, budget per team | A runaway app is one key; money belongs to a team |
| Over budget is 402, not 429 | OpenAI SDKs retry 429 automatically, and retrying won't make a budget available |
| Money is counted in whole millionths of a dollar | Adding up many tiny floating-point costs slowly drifts; whole numbers don't |
| Streamed requests ask the provider for token counts | Providers only report usage in a stream when asked. The extra event is hidden from clients that didn't ask for it |
| Limits fail open if Redis is down | Being unable to count shouldn't take the whole gateway down. It is logged |
| Usage goes through Kafka, not straight to PostgreSQL | Writing a row on every request would put the database on the request's path. Kafka takes the event in microseconds, absorbs bursts, and the writer stores events in batches |
| The usage event is sent after the answer, on its own virtual thread | If Kafka is slow or down, the client never waits for it |
| Each event has an id; the writer inserts with `on conflict (id) do nothing` | Kafka delivers at least once, so an event can arrive twice. The id makes the second copy a no-op |
| Events are keyed by team | One team's events land in one partition, in order |
| A broken event is skipped; a database failure is retried forever | Retrying a broken event can never succeed and would block everything behind it. A database outage ends, and retrying loses nothing |
| PostgreSQL is the source of truth for spend; Redis is the fast copy | If Redis loses this month's counter, it is rebuilt from `usage_events` |
| Metrics on a separate port, and tags never include the model string a client sent | Metrics name teams, so they stay inside Docker. A free-text tag could create unlimited metric series |
| The semantic lookup has a time budget and a limit on embeddings in flight | Measured: without them, a busy Ollama made every request 5 to 17 times slower. Skipping the lookup costs a possible hit; waiting costs every request |
| Loading the embedding model happens in the background, with its own long timeout | Loading takes seconds and requests get 250 ms. Ollama unloads an idle model after 5 minutes, and a request that gives up cancels the loading, so similar questions stopped being recognised until a restart |
| The demo's limits fail closed; a team key's fail open | Anyone can reach the demo, so it must not run uncounted. A team's app must not stop because Redis did |
| Each visit to the demo has its own memory | With a shared one, the second visitor found every example already remembered and never saw the details check. It also means no one sees an answer a stranger's question produced |
| A visitor sends a question, not a request | The gateway writes the model, the instructions and the length, so the demo can't be used as a free AI service |
| Vector search forces a fresh plan and turns off full-table scans | Measured: otherwise PostgreSQL skipped the HNSW index, taking 20 to 750 ms per search instead of about 1 ms |
| A client can ask for exact matches only (`X-Tollgate-Cache: exact`) | Measured on CivicOS: for classification, a near-match can mean a wrong category (2 of 12 semantic answers). Exact repeats were never wrong. No embedding is made, which also saves the embedding service |
| Embeddings can come from a different Ollama (`EMBEDDING_URL`) than chat | Measured on a 6 GB GPU: one Ollama swaps the two models, and each embedding then takes seconds |
| The console is served by the gateway itself | One address and one container, no cross-site requests to allow, and nothing extra to start |
| The admin secret is kept per browser tab, under a strict content security policy | Only the gateway's own scripts can run on the page, so nothing injected can read it. Closing the tab forgets it |
| Savings are what the first provider would have charged for the same answer | It is the one that would have been asked. Shown as an estimate |
| PostgreSQL gets the start time of each hour or day, not the time zone's name | Found in the browser: Chrome in India says `Asia/Calcutta`, which Java knows and the PostgreSQL image doesn't, so the overview failed |
| The load test uses a fake provider at a fixed 300 ms and an open arrival rate | Real providers' latency varies too much to measure Tollgate's own cost. A fixed rate keeps sending when the gateway slows down, as real users do |

## Known limits

- There is one admin secret rather than user accounts. After 10 wrong ones from an address, that address is refused for 15 minutes.
- The online demo's limits count addresses. People behind one shared address, such as a college network, share a limit, and someone with many addresses gets more. The daily total still holds.
- Requests from before the console was added show no savings, because the saving wasn't recorded then.
- The names check is still the guard's most expensive part on real questions: a name mentioned in only one of two same-meaning questions ("in India") blocks the match.
- The names check only finds names after a sentence's first word, so "Paris is..." vs "London is..." isn't caught.
- Meaning changed by an ordinary word ("upgrade" vs "downgrade") isn't caught.
- `nomic-embed-text` is weak on romanized Hindi (Hinglish): unrelated Hinglish sentences score about 0.92 against each other. On CivicOS this gave 2 wrong semantic answers in 12. A multilingual embedding model may do better; not yet measured.
- A provider that answers an invalid key with 400 (Gemini does) is treated as the client's error.
- If a provider fails partway through a stream, the client gets a cut-off answer.
- The budget is a soft limit: it is checked before each request, so requests already in flight can take a team slightly over.
- If Kafka is down for more than 30 seconds, usage events are logged and dropped (the dashboard counts them). Requests still work.
- When Redis loses a spend counter, it is rebuilt from PostgreSQL, but events still waiting in Kafka at that moment are not counted.
- One Kafka broker: fine on a laptop, not a production setup.
- The load test runs everything on one laptop, so the gateway, the databases and k6 compete for the same CPU. The throughput limit is this machine's, not a server's.
- The vector search filters by team inside the HNSW index search. With very many teams each holding very many questions, a separate index or partition per team would be faster.
- Under heavy load, questions that skip the semantic lookup are not stored in the semantic cache either, so the cache fills more slowly then.
- The budget check reads PostgreSQL on every request; a short in-memory cache would take it off the request path.
- Prices in the table are not yet confirmed on the providers' official pricing pages (Groq's published figures disagree; the highest recent ones are used).
