package dev.tollgate.usage;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** What happened to one request. Sent to Kafka as JSON, then stored as one row of usage_events. */
public record UsageEvent(
        UUID id,
        Instant occurredAt,
        String team,
        UUID keyId,
        String route,
        String provider,
        String model,
        int status,
        String errorType,
        String cache,
        long promptTokens,
        long completionTokens,
        boolean tokensEstimated,
        long costMicros,
        long latencyMs,
        boolean streamed,
        List<String> failedProviders) {

    public UsageEvent {
        failedProviders = failedProviders == null ? List.of() : List.copyOf(failedProviders);
    }
}
