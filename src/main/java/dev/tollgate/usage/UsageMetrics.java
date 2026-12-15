package dev.tollgate.usage;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Prometheus metrics for every request, for the Grafana dashboard. Tags only use values with a
 * small, known set: never the raw model string a client sent, which could be anything.
 */
@Component
class UsageMetrics {

    private final MeterRegistry registry;

    UsageMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    void record(UsageEvent event) {
        String provider = event.provider() == null ? "none" : event.provider();
        String status = String.valueOf(event.status());

        Timer.builder("tollgate.requests")
                .description("Requests through the gateway, with latency")
                .tag("route", event.route() == null ? "none" : event.route())
                .tag("provider", provider)
                .tag("cache", event.cache() == null ? "none" : event.cache())
                .tag("status", status)
                .publishPercentileHistogram()
                .serviceLevelObjectives(Duration.ofMillis(100), Duration.ofSeconds(1), Duration.ofSeconds(5))
                .register(registry)
                .record(Duration.ofMillis(event.latencyMs()));

        Counter.builder("tollgate.team.requests").tag("team", event.team()).tag("status", status)
                .register(registry).increment();
        // Whenever a provider answered, even a free one, so a team on free models still shows as $0.
        if (event.provider() != null) {
            Counter.builder("tollgate.team.cost.usd").baseUnit("usd").tag("team", event.team()).tag("provider", provider)
                    .register(registry).increment(event.costMicros() / 1_000_000.0);
        }
        if (event.promptTokens() + event.completionTokens() > 0) {
            tokens(event.team(), provider, "prompt").increment(event.promptTokens());
            tokens(event.team(), provider, "completion").increment(event.completionTokens());
        }
    }

    private Counter tokens(String team, String provider, String type) {
        return Counter.builder("tollgate.team.tokens").tag("team", team).tag("provider", provider).tag("type", type)
                .register(registry);
    }
}
