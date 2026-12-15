package dev.tollgate.cache;

import dev.tollgate.TollgateProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/** These classes are plain Java so the evaluation tool can use them without starting the app. */
@Configuration
class CacheConfig {

    @Bean
    RequestFingerprint requestFingerprint(JsonMapper json) {
        return new RequestFingerprint(json);
    }

    @Bean
    SafetyGuard safetyGuard(TollgateProperties properties) {
        return new SafetyGuard(properties.cache().guardChecks());
    }

    /**
     * The client used on the request path. Its short timeout is the semantic cache's time budget:
     * the lookup must never cost more than a cache hit could save.
     */
    @Bean
    EmbeddingClient embeddingClient(TollgateProperties properties) {
        TollgateProperties.Embedding embedding = properties.embedding();
        return new EmbeddingClient(embedding.baseUrl(), embedding.model(), embedding.prefix(), embedding.lookupTimeout());
    }
}
