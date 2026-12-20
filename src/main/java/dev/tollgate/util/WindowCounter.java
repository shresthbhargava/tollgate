package dev.tollgate.util;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Counts in Redis how often something happened in a fixed time window, shared by every gateway copy. */
@Component
public class WindowCounter {

    /** @param secondsLeft until the count starts again from zero */
    public record Count(long soFar, long secondsLeft) {
    }

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> COUNT =
            RedisScript.of(new ClassPathResource("scripts/count_in_window.lua"), List.class);

    private final StringRedisTemplate redis;

    WindowCounter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** Adds one. */
    public Count add(String key, Duration window) {
        List<?> result = redis.execute(COUNT, List.of(key), String.valueOf(window.toMillis()));
        return new Count(((Number) result.get(0)).longValue(), seconds(((Number) result.get(1)).longValue()));
    }

    /** Looks without adding. */
    public Count current(String key) {
        String value = redis.opsForValue().get(key);
        return value == null ? new Count(0, 0) : new Count(Long.parseLong(value),
                seconds(redis.getExpire(key, TimeUnit.MILLISECONDS)));
    }

    private static long seconds(long millis) {
        return Math.max(1, (millis + 999) / 1000);
    }
}
