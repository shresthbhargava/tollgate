# Putting Tollgate online: design

**Goal:** a public link where anyone can try Tollgate, at no cost, without being able to change anything, use up the free provider quota, or guess their way into the admin screens.

**Not a goal:** user accounts, or a production setup for paying customers.

## What could go wrong, and what stops it

| Someone tries to | What stops it |
|---|---|
| Guess the admin secret | 10 wrong secrets from one address, then 15 minutes of `429`, even for the right one. In demo mode the gateway refuses to start with a secret under 24 characters |
| Use the demo as a free AI service | Visitors send a question of at most 500 characters and nothing else. The server writes the rest of the request: model, instructions and answer length |
| Use up the free quota | 20 questions an hour per address, and 80 a day in total may reach a provider. Remembered answers don't count towards the 80 |
| Plant a bad answer for the next visitor, or see what others asked | Each visit has its own memory, under a random id made by the browser tab |
| Read other teams' traffic | Without the secret, the overview and the history show the `demo` team only. The server decides this, whatever the address says |
| Change a key or a budget | Every change still needs the admin secret |
| Pretend to be another address | The gateway believes `X-Forwarded-For` only from the proxy in front of it, and the proxy replaces what visitors send |
| Reach the database, Redis, Kafka or metrics | Online, only the proxy has open ports |
| Read the traffic on the way | HTTPS only, with certificates that renew themselves |

If Redis is down, visitors get `503`: the limits can't be counted, and a public page must not run without them. Team keys keep working, as before.

## How it works

- `DEMO_MODE=true` turns it on. Off by default, so nothing changes for a local copy.
- `GET /demo` says whether it is on. `POST /demo/ask` takes `{"question", "useMemory", "visit"}`, then goes through the same steps as any request: memory, details check, budget, providers, usage record.
- The console opens on the playground for visitors, with the overview and requests beside it, and a way to sign in.
- An IPv6 visitor is counted by their /64 network, because one person has that many addresses to themselves.
- Questions are kept for a day to recognise similar ones, then deleted. The page says so. They are stored under the random visit id, never with an address.

## Server

One small virtual machine running Docker Compose: the normal file plus `docker-compose.online.yml`, which adds Caddy (HTTPS) and a small Ollama for embeddings, closes every other port and limits memory. Prometheus and Grafana don't run there.

| Considered | Why not |
|---|---|
| Free app hosts (512 MB) | Too small for the gateway, PostgreSQL, Redis and Kafka together |
| Leaving Kafka out online | The demo would no longer show the real system |
| One memory for all visitors | Cheaper, and tried first. But only the first visitor of the day saw the details check work |
| Checking a CAPTCHA | Another service and another account; the limits already cap the damage |
