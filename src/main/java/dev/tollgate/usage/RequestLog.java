package dev.tollgate.usage;

import dev.tollgate.TollgateProperties.Target;
import dev.tollgate.keys.ApiKeyService.ApiKey;
import dev.tollgate.limits.Usage;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Collects what happens to one request while it is handled, then becomes a {@link UsageEvent}.
 * Used by one request's thread only, so it needs no locking.
 */
public final class RequestLog {

    private final UUID id = UUID.randomUUID();
    private final ApiKey key;
    private final long startNanos = System.nanoTime();
    private final List<String> failedProviders = new ArrayList<>();
    private String route;
    private String cache;
    private String provider;
    private String model;
    private int status = 200;
    private String errorType;
    private Usage usage;
    private long costMicros;
    private long savedMicros;
    private boolean streamed;

    public RequestLog(ApiKey key) {
        this.key = key;
    }

    public UUID id() {
        return id;
    }

    public void route(String route) {
        this.route = route;
    }

    public void cache(String cache) {
        this.cache = cache;
    }

    public void providerFailed(String provider, String reason) {
        failedProviders.add(provider + ":" + reason);
    }

    /** Providers that failed so far, with why: "groq:rate_limited,gemini:timeout". */
    public String failedProviders() {
        return String.join(",", failedProviders);
    }

    /** A provider's answer was passed to the client. */
    public void answered(Target target, int status, boolean streamed) {
        this.provider = target.provider();
        this.model = target.model();
        this.status = status;
        this.streamed = streamed;
    }

    public void charged(Usage usage, long costMicros) {
        this.usage = usage;
        this.costMicros = costMicros;
    }

    /** The answer came from the cache. Its tokens are not counted again, only what they would have cost. */
    public void saved(long savedMicros) {
        this.savedMicros = savedMicros;
    }

    /** The request ended in an error. Keeps any status already sent, as when a stream breaks halfway. */
    public void failed(int status, String errorType) {
        if (this.provider == null) {
            this.status = status;
        }
        this.errorType = errorType;
    }

    public UsageEvent toEvent() {
        long latencyMs = (System.nanoTime() - startNanos) / 1_000_000;
        return new UsageEvent(id, Instant.now(), key.team(), key.id(), route, provider, model, status, errorType,
                cache, usage == null ? 0 : usage.promptTokens(), usage == null ? 0 : usage.completionTokens(),
                usage != null && usage.estimated(), costMicros, savedMicros, latencyMs, streamed,
                failedProviders);
    }
}
