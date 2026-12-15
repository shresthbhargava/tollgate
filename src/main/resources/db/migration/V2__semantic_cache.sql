create extension if not exists vector;

create table semantic_cache (
    id           bigserial primary key,
    team         text         not null,
    context_hash text         not null,
    prompt       text         not null,
    embedding    vector(768)  not null,
    response     text         not null,
    created_at   timestamptz  not null default now(),
    expires_at   timestamptz  not null
);

create index semantic_cache_lookup on semantic_cache (team, context_hash);
-- HNSW: an approximate nearest-neighbour index, so searches stay fast as the table grows.
create index semantic_cache_embedding on semantic_cache using hnsw (embedding vector_cosine_ops);
