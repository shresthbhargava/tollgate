# Milestone 1: Proxy Implementation Plan

**Goal:** An OpenAI-compatible `POST /v1/chat/completions` that checks a team key and forwards to Groq, with streaming.

**Spec:** `docs/superpowers/specs/2026-12-08-llm-gateway-design.md`

**Tech:** Java 25, Spring Boot 4.1.3 (MVC + virtual threads), RestClient, PostgreSQL 17 (pgvector image), Flyway, JUnit 5, Testcontainers, WireMock, Docker Compose, GitHub Actions.

## Constraints
- No paid services. Provider keys only in `.env`, never committed.
- Team keys stored as SHA-256 hashes; plain key shown once.
- Errors use the OpenAI shape `{"error":{"message":..,"type":..}}`.

## Review focus (each has a test)
1. Provider rejects *our* key (401/403): client gets 502, not 401.
2. Provider is slow: 504, not a hung request.
3. Provider rate-limits: 429 and `Retry-After` pass through.
4. Bad body (not JSON, no `model`, no `messages`) or over 1 MB: 400 / 413, provider never called.
5. Admin secret not configured: admin API rejects everything.

## Files (under `src/main/java/dev/tollgate`)
- `TollgateApplication`, `TollgateProperties`
- `keys/ApiKeyService` (`create`, `authenticate`, `revoke`), `keys/AdminController`
- `proxy/ProviderClientConfig`, `proxy/ChatController`
- `web/ApiException`, `web/ApiExceptionHandler`
- `resources/application.yml`, `resources/db/migration/V1__api_keys.sql`
- Test: `src/test/java/dev/tollgate/GatewayTest` (end to end over real HTTP)

## Tasks
- [ ] Build files and end-to-end tests (watch them fail)
- [ ] Keys + admin API
- [ ] Proxy with streaming and error mapping
- [ ] Docker Compose, CI, README; run the app and call it
