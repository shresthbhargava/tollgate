create table api_keys (
    id         uuid primary key,
    team       text        not null,
    key_hash   text        not null unique,
    created_at timestamptz not null default now(),
    revoked_at timestamptz
);
