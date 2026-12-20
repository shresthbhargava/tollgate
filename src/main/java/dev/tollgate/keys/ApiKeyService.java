package dev.tollgate.keys;

import dev.tollgate.TollgateProperties;
import dev.tollgate.util.Hashing;
import dev.tollgate.web.ApiException;
import dev.tollgate.web.BearerToken;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Team API keys. Only the hash of a key is stored, so a leaked database does not leak usable keys.
 * A fast hash (SHA-256) is enough here because keys are 256 random bits, unlike human passwords.
 */
@Service
public class ApiKeyService {

    public record CreatedKey(UUID id, String team, Integer rateLimitPerMinute, String key) {
    }

    /** A valid key. A null rate limit means "use the default". */
    public record ApiKey(UUID id, String team, Integer rateLimitPerMinute) {
    }

    /** A key as shown in a list: enough to recognise it, not enough to use it. */
    public record ListedKey(UUID id, String team, String hint, int rateLimitPerMinute, boolean defaultRateLimit,
                            Instant createdAt, Instant lastUsedAt, Instant revokedAt) {
    }

    private static final int HINT_LENGTH = 4;

    private record CachedKey(ApiKey key, long expiresAtNanos) {
    }

    private final JdbcClient jdbc;
    private final SecureRandom random = new SecureRandom();
    private final long cacheTtlNanos;
    private final int defaultRateLimit;
    /**
     * Valid keys seen recently, by hash, so most requests skip the database.
     * Unknown keys are never stored, so random keys cannot fill memory.
     */
    private final Map<String, CachedKey> validKeys = new ConcurrentHashMap<>();

    public ApiKeyService(JdbcClient jdbc, TollgateProperties properties) {
        this.jdbc = jdbc;
        Duration ttl = properties.keyCacheTtl() == null ? Duration.ZERO : properties.keyCacheTtl();
        this.cacheTtlNanos = ttl.toNanos();
        this.defaultRateLimit = properties.limits().defaultRateLimitPerMinute();
    }

    public CreatedKey create(String team, Integer rateLimitPerMinute) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String key = "tg_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        UUID id = UUID.randomUUID();

        jdbc.sql("""
                        insert into api_keys (id, team, key_hash, hint, rate_limit_per_minute)
                        values (:id, :team, :hash, :hint, :limit)""")
                .param("id", id)
                .param("team", team)
                .param("hash", Hashing.sha256Hex(key))
                .param("hint", key.substring(key.length() - HINT_LENGTH))
                .param("limit", rateLimitPerMinute)
                .update();
        return new CreatedKey(id, team, rateLimitPerMinute, key);
    }

    /** Every key, working ones first, then newest first. */
    public List<ListedKey> list() {
        return jdbc.sql("""
                        select id, team, hint, rate_limit_per_minute, created_at, revoked_at,
                               (select max(occurred_at) from usage_events where key_id = api_keys.id) as last_used_at
                        from api_keys
                        order by revoked_at is not null, created_at desc, id""")
                .query((row, i) -> {
                    Integer limit = row.getObject("rate_limit_per_minute", Integer.class);
                    return new ListedKey(row.getObject("id", UUID.class), row.getString("team"), row.getString("hint"),
                            limit == null ? defaultRateLimit : limit, limit == null, instant(row, "created_at"),
                            instant(row, "last_used_at"), instant(row, "revoked_at"));
                })
                .list();
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        OffsetDateTime value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    /** The key in an Authorization header, or a 401. */
    public ApiKey require(String authorization) {
        return BearerToken.from(authorization)
                .flatMap(this::authenticate)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "authentication_error",
                        "Invalid API key"));
    }

    /** Returns the key's details, or empty if the key is unknown or revoked. */
    public Optional<ApiKey> authenticate(String key) {
        String hash = Hashing.sha256Hex(key);
        CachedKey cached = validKeys.get(hash);
        if (cached != null && System.nanoTime() < cached.expiresAtNanos()) {
            return Optional.of(cached.key());
        }

        Optional<ApiKey> found = jdbc.sql("""
                        select id, team, rate_limit_per_minute from api_keys
                        where key_hash = :hash and revoked_at is null""")
                .param("hash", hash)
                .query((row, i) -> new ApiKey(row.getObject(1, UUID.class), row.getString(2),
                        row.getObject(3, Integer.class)))
                .optional();
        if (found.isPresent() && cacheTtlNanos > 0) {
            validKeys.put(hash, new CachedKey(found.get(), System.nanoTime() + cacheTtlNanos));
        } else {
            validKeys.remove(hash);
        }
        return found;
    }

    public boolean revoke(UUID id) {
        Optional<String> hash = jdbc.sql("""
                        update api_keys set revoked_at = now()
                        where id = :id and revoked_at is null
                        returning key_hash""")
                .param("id", id)
                .query(String.class)
                .optional();
        // Forget the key at once, so a revoked key stops working without waiting for the cache to expire.
        hash.ifPresent(validKeys::remove);
        return hash.isPresent();
    }
}
