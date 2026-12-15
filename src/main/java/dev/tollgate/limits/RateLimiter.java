package dev.tollgate.limits;

import dev.tollgate.TollgateProperties;
import dev.tollgate.keys.ApiKeyService.ApiKey;
import dev.tollgate.web.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.List;

/** Requests per minute for each key, using a token bucket in Redis. */
@Component
public class RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> TOKEN_BUCKET =
            RedisScript.of(new ClassPathResource("scripts/token_bucket.lua"), List.class);

    private final StringRedisTemplate redis;
    private final int defaultPerMinute;

    RateLimiter(StringRedisTemplate redis, TollgateProperties properties) {
        this.redis = redis;
        this.defaultPerMinute = properties.limits().defaultRateLimitPerMinute();
    }

    /** Throws 429 with Retry-After when the key has used up its requests for now. */
    public void check(ApiKey key) {
        int perMinute = key.rateLimitPerMinute() != null ? key.rateLimitPerMinute() : defaultPerMinute;
        List<?> result;
        try {
            result = redis.execute(TOKEN_BUCKET, List.of("tg:rate:" + key.id()), String.valueOf(perMinute));
        } catch (DataAccessException e) {
            // A Redis outage shouldn't stop every request. Fail open, and say so in the log.
            log.warn("Rate limiter unavailable, allowing request: {}", e.getMessage());
            return;
        }
        if (result != null && ((Number) result.get(0)).longValue() == 0) {
            long waitMillis = ((Number) result.get(1)).longValue();
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "rate_limit_error",
                    "This key is limited to " + perMinute + " requests a minute")
                    .header(HttpHeaders.RETRY_AFTER, String.valueOf(Math.max(1, (waitMillis + 999) / 1000)));
        }
    }
}
