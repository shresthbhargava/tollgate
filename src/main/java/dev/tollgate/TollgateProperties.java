package dev.tollgate;

import dev.tollgate.cache.GuardCheck;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Everything under "tollgate." in application.yml. */
@ConfigurationProperties("tollgate")
public record TollgateProperties(
        String adminSecret,
        Duration keyCacheTtl,
        Duration connectTimeout,
        Duration readTimeout,
        Map<String, Provider> providers,
        Map<String, List<Target>> aliases,
        Breaker breaker,
        Cache cache,
        Embedding embedding,
        Limits limits,
        Demo demo,
        Map<String, Price> prices) {

    /**
     * @param questionsPerHour    for one visitor
     * @param providerCallsPerDay for all visitors together: questions that memory couldn't answer
     * @param maxTokens           the longest answer, including what a reasoning model thinks first
     */
    public record Demo(boolean enabled, String model, int questionsPerHour, int providerCallsPerDay, int maxTokens) {
    }

    public record Limits(int defaultRateLimitPerMinute, BigDecimal defaultMonthlyBudgetUsd) {
    }

    /** US dollars per million tokens. */
    public record Price(BigDecimal input, BigDecimal output) {
    }

    /** An OpenAI-compatible API. The gateway appends "/chat/completions" to the base URL. */
    public record Provider(String baseUrl, String apiKey) {
    }

    /** One step of an alias: which provider, and that provider's own name for the model. */
    public record Target(String provider, String model) {
    }

    public record Breaker(int minimumCalls, int failureRatePercent, Duration openFor) {
    }

    public record Cache(boolean enabled, Duration ttl, double threshold, Set<GuardCheck> guardChecks) {
    }

    /**
     * @param timeout       for the warm-up call at startup, which may have to wait for the model to load
     * @param lookupTimeout how long a request may wait for its embedding before skipping the semantic cache
     * @param maxConcurrent embeddings in flight at once; beyond this the semantic lookup is skipped
     */
    public record Embedding(String baseUrl, String model, String prefix, Duration timeout, Duration lookupTimeout,
                            int maxConcurrent) {
    }
}
