-- One row per request, written by the Kafka consumer. The id comes from the gateway, so an event
-- delivered twice is stored once ("on conflict (id) do nothing").
create table usage_events (
    id                uuid        primary key,
    occurred_at       timestamptz not null,
    team              text        not null,
    key_id            uuid,
    route             text,                 -- alias, or 'direct' for provider/model
    provider          text,                 -- null when no provider answered (cache hit, refusal)
    model             text,
    status            integer     not null,
    error_type        text,
    cache             text,                 -- miss, exact, semantic, guard, skip; null if refused earlier
    prompt_tokens     bigint      not null default 0,
    completion_tokens bigint      not null default 0,
    tokens_estimated  boolean     not null default false,
    cost_micros       bigint      not null default 0,
    latency_ms        integer     not null,
    streamed          boolean     not null default false,
    failed_providers  text                  -- e.g. 'groq:rate_limited,gemini:timeout'
);

-- Monthly reports and rebuilding a team's spend both filter by team and time.
create index usage_events_team_time on usage_events (team, occurred_at);
create index usage_events_time on usage_events (occurred_at);
