package dev.tollgate.usage;

import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

@Configuration
class UsageConfig {

    /** Created at startup if missing. Three partitions so up to three consumers could share the work. */
    @Bean
    NewTopic usageTopic() {
        return TopicBuilder.name(UsageRecorder.TOPIC).partitions(3).replicas(1).build();
    }

    /**
     * When storing a batch fails (PostgreSQL down), retry it every 2 seconds until it works. The
     * default gives up after 10 tries and skips the batch, which would silently lose usage.
     * Broken messages never reach here: the writer skips them itself.
     */
    @Bean
    CommonErrorHandler usageErrorHandler() {
        return new DefaultErrorHandler(new FixedBackOff(2000, FixedBackOff.UNLIMITED_ATTEMPTS));
    }

    /** Circuit breaker state and calls per provider, for the dashboard. */
    @Bean
    MeterBinder circuitBreakerMetrics(CircuitBreakerRegistry breakers) {
        return TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(breakers);
    }
}
