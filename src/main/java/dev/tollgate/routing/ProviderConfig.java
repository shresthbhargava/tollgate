package dev.tollgate.routing;

import dev.tollgate.TollgateProperties;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;

@Configuration
class ProviderConfig {

    /** One HTTP client shared by all providers. Each request gives its own full URL and key. */
    @Bean
    RestClient providerClient(TollgateProperties properties) {
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(properties.readTimeout());
        return RestClient.builder().requestFactory(factory).build();
    }

    /**
     * One circuit breaker per provider. After enough calls with too many failures, the circuit
     * "opens" and the provider is skipped for a while, so requests don't wait on a broken service.
     */
    @Bean
    CircuitBreakerRegistry circuitBreakers(TollgateProperties properties) {
        TollgateProperties.Breaker breaker = properties.breaker();
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(Math.max(10, breaker.minimumCalls()))
                .minimumNumberOfCalls(breaker.minimumCalls())
                .failureRateThreshold(breaker.failureRatePercent())
                .waitDurationInOpenState(breaker.openFor())
                .permittedNumberOfCallsInHalfOpenState(1)
                .build();
        CircuitBreakerRegistry registry = CircuitBreakerRegistry.of(config);
        // Create every provider's breaker now, so the dashboard shows all of them from the start.
        properties.providers().keySet().forEach(registry::circuitBreaker);
        return registry;
    }
}
