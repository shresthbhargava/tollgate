-- What a cached answer would have cost from a provider. 0 for requests that were not served from the cache.
alter table usage_events add column saved_micros bigint not null default 0;

-- A key's last 4 characters, so people can tell keys apart in a list. Null for keys made before this.
alter table api_keys add column hint text;

-- "When was this key last used?" for the key list.
create index usage_events_key_time on usage_events (key_id, occurred_at);
