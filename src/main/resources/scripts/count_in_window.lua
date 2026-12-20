-- Counts something in a fixed window that starts with the first one. Runs inside Redis, so a counter
-- can't be left without an end time.
-- KEYS[1]: the counter. ARGV[1]: the window in milliseconds.
-- Returns {how many so far, milliseconds until the count starts again}.

local count = redis.call('INCR', KEYS[1])
if count == 1 then
  redis.call('PEXPIRE', KEYS[1], ARGV[1])
end
return {count, redis.call('PTTL', KEYS[1])}
