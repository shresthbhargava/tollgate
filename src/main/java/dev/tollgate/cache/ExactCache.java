package dev.tollgate.cache;

import dev.tollgate.TollgateProperties;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/** Answers stored in Redis under a hash of the exact request. */
@Component
class ExactCache {

    private final StringRedisTemplate redis;
    private final Duration ttl;

    ExactCache(StringRedisTemplate redis, TollgateProperties properties) {
        this.redis = redis;
        this.ttl = properties.cache().ttl();
    }

    Optional<String> get(String key) {
        return Optional.ofNullable(redis.opsForValue().get(key));
    }

    void put(String key, String answer) {
        redis.opsForValue().set(key, answer, ttl);
    }
}
