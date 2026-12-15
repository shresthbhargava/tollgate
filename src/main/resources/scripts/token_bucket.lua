-- Token bucket rate limiter. Runs inside Redis, so the check and the update happen in one step:
-- two requests at the same moment can't both take the last token.
-- KEYS[1]: the bucket. ARGV[1]: requests allowed per minute (also the bucket's size).
-- Returns {allowed (1 or 0), milliseconds to wait before a token is available}.

local key = KEYS[1]
local capacity = tonumber(ARGV[1])
local per_ms = capacity / 60000.0

-- Redis's own clock, so several gateway copies agree on the time.
local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)

local state = redis.call('HMGET', key, 'tokens', 'ts')
local tokens = tonumber(state[1])
local last = tonumber(state[2])
if tokens == nil or last == nil then
  tokens = capacity
  last = now
end

-- Refill for the time since the last request, never above the bucket's size.
tokens = math.min(capacity, tokens + math.max(0, now - last) * per_ms)

local allowed = 0
local wait = 0
if tokens >= 1 then
  tokens = tokens - 1
  allowed = 1
else
  wait = math.ceil((1 - tokens) / per_ms)
end

redis.call('HSET', key, 'tokens', tostring(tokens), 'ts', tostring(now))
-- After a minute untouched the bucket is full again, so the key can go.
redis.call('PEXPIRE', key, 60000)
return {allowed, wait}
