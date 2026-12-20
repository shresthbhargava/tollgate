# Tollgate Console: design

Approved 2026-12-20: localhost first. A public demo is a possible second step and isn't part of this.

## Why

Tollgate works, but only from a terminal. Opening `localhost:8080` gives a 404, keys can't be listed (lose a
key's id and it can't be turned off without the database), and recorded requests can only be seen as monthly
totals. The console should let someone understand Tollgate in a minute, and be something to show in an interview.

## Goals

- **Playground:** ask a question, see the answer and what Tollgate did: remembered it, refused a near-match and
  why, or switched provider, with time and cost.
- **Overview:** requests, money saved by the cache, speed, provider health.
- **Teams and keys:** create, list and turn off keys; set limits and budgets. A new key is shown once.
- **Requests:** a history that can be filtered.
- **`GET /v1/models`**, so other OpenAI-compatible apps can connect.
- Still one `docker compose up`.

## Non-goals

User accounts and roles, public hosting, editing providers or prices in the browser, replacing Grafana.

## What would make it a failure

- Showing or storing questions in the history. Tollgate deliberately doesn't log them.
- Numbers that look better than they are. Savings are an estimate at paid prices and must say so.
- Slowing down the request path.

## Approaches considered

| Approach | Trade-off |
|---|---|
| **React app built into the gateway's jar (chosen)** | One address, one container, no cross-origin setup. Adds a Node step to the image build |
| Separate frontend container | Independent deploys, but another service, a proxy and CORS, for no gain on one machine |
| Server-rendered pages (Thymeleaf) | No Node at all, but the playground and live views would need hand-written JavaScript anyway |

## Server

All admin endpoints need the admin secret, as today.

| Endpoint | Returns |
|---|---|
| `GET /v1/models` (team key) | The aliases, in OpenAI's list format |
| `GET /admin/overview?hours=24` | Totals, traffic over time, latency, providers with circuit state |
| `GET /admin/keys` | Every key: team, last 4 characters, limit, created, last used, turned off |
| `GET /admin/teams` | Every team: this month's requests, spend, budget, active keys |
| `GET /admin/requests` | Newest first, filtered by team, cache result, provider and failures; paged by cursor |

New on chat responses, so a client can see why:
- `X-Tollgate-Similarity`: how close the nearest earlier question was (semantic and guard results).
- `X-Tollgate-Guard`: which checks refused it, such as `numbers`.
- `X-Tollgate-Failed-Providers`: providers that failed before this answer, such as `groq:rate_limited`.

New stored fields:
- `usage_events.saved_micros`: what a cache hit would have cost, from the token counts in the stored answer.
- `api_keys.hint`: the key's last 4 characters, so keys can be told apart. Older keys have none.

## Console

- React, TypeScript, Vite and Tailwind in `console/`, built into the jar and served at `/`.
- Sign in with the admin secret. It is kept in the tab's session storage and sent only to this address. A strict
  content security policy allows no outside scripts.
- The playground uses the real `/v1/chat/completions` with its own key for team `playground` (30 requests a
  minute), created on first use and turned off at sign-out. Nothing about it is simulated.

## Left to the builder

Visual design, chart types, refresh interval, file layout.
