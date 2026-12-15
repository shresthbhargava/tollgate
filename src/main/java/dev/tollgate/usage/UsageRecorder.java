package dev.tollgate.usage;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Records a finished request: metrics at once, and a usage event to Kafka in the background.
 * Kafka is never on the request's path: if it is slow or down, the client doesn't notice.
 */
@Service
public class UsageRecorder {

    public static final String TOPIC = "tollgate.usage";

    private static final Logger log = LoggerFactory.getLogger(UsageRecorder.class);

    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json;
    private final UsageMetrics metrics;
    private final Counter sent;
    private final Counter dropped;

    UsageRecorder(KafkaTemplate<String, String> kafka, JsonMapper json, UsageMetrics metrics, MeterRegistry registry) {
        this.kafka = kafka;
        this.json = json;
        this.metrics = metrics;
        this.sent = Counter.builder("tollgate.usage.events").tag("result", "sent").register(registry);
        this.dropped = Counter.builder("tollgate.usage.events").tag("result", "dropped").register(registry);
    }

    public void record(RequestLog request) {
        UsageEvent event = request.toEvent();
        try {
            metrics.record(event);
        } catch (RuntimeException e) {
            log.warn("Could not record metrics for request {}", event.id(), e);
        }
        // send() can block while it looks up where the topic lives (up to max.block.ms when Kafka is
        // down), so it runs on its own virtual thread, which costs almost nothing.
        Thread.ofVirtual().name("usage-" + event.id()).start(() -> publish(event));
    }

    private void publish(UsageEvent event) {
        try {
            // Keyed by team: one team's events land in one partition, in order.
            kafka.send(TOPIC, event.team(), json.writeValueAsString(event)).whenComplete((result, error) -> {
                if (error == null) {
                    sent.increment();
                } else {
                    drop(event, error);
                }
            });
        } catch (RuntimeException e) {
            drop(event, e);
        }
    }

    private void drop(UsageEvent event, Throwable error) {
        dropped.increment();
        // The whole event goes in the log, so it can be recovered by hand if it matters.
        log.warn("Dropped usage event (Kafka unavailable: {}): {}", error.getMessage(), json.writeValueAsString(event));
    }
}
