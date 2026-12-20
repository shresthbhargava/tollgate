package dev.tollgate.usage;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads usage events from Kafka in batches and stores each batch with one batched insert.
 * Kafka may deliver an event more than once; the primary key on the event id stores it once.
 * If PostgreSQL is down, the insert throws and the batch is retried (see UsageConfig), so nothing
 * is lost and nothing is doubled.
 */
@Component
class UsageWriter {

    private static final Logger log = LoggerFactory.getLogger(UsageWriter.class);

    private static final String INSERT = """
            insert into usage_events (id, occurred_at, team, key_id, route, provider, model, status, error_type,
                cache, prompt_tokens, completion_tokens, tokens_estimated, cost_micros, saved_micros, latency_ms,
                streamed, failed_providers)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            on conflict (id) do nothing""";

    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final Counter skipped;

    UsageWriter(JdbcTemplate jdbc, JsonMapper json, MeterRegistry registry) {
        this.jdbc = jdbc;
        this.json = json;
        this.skipped = Counter.builder("tollgate.usage.events").tag("result", "unreadable").register(registry);
    }

    @KafkaListener(topics = UsageRecorder.TOPIC, groupId = "tollgate-usage-writer", batch = "true")
    void store(List<String> messages) {
        List<Object[]> rows = new ArrayList<>(messages.size());
        for (String message : messages) {
            try {
                UsageEvent event = json.readValue(message, UsageEvent.class);
                if (event.id() == null || event.team() == null || event.occurredAt() == null) {
                    throw new IllegalArgumentException("missing id, team or time");
                }
                rows.add(row(event));
            } catch (JacksonException | IllegalArgumentException e) {
                // Retrying a broken message can never succeed, and would block every event behind it.
                skipped.increment();
                log.error("Skipping unreadable usage event ({}): {}", e.getMessage(), message);
            }
        }
        if (!rows.isEmpty()) {
            jdbc.batchUpdate(INSERT, rows);
        }
    }

    private static Object[] row(UsageEvent e) {
        return new Object[]{
                e.id(), OffsetDateTime.ofInstant(e.occurredAt(), ZoneOffset.UTC), e.team(), e.keyId(), e.route(),
                e.provider(), e.model(), e.status(), e.errorType(), e.cache(), e.promptTokens(),
                e.completionTokens(), e.tokensEstimated(), e.costMicros(), e.savedMicros(),
                (int) Math.min(Integer.MAX_VALUE, e.latencyMs()), e.streamed(),
                e.failedProviders().isEmpty() ? null : String.join(",", e.failedProviders())};
    }
}
