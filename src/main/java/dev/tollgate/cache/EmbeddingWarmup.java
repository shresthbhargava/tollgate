package dev.tollgate.cache;

import dev.tollgate.TollgateProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Ollama loads a model into memory on its first use, which takes far longer than a request's
 * embedding budget. One call at startup loads it before real requests arrive. It runs in the background,
 * so a slow or missing Ollama never delays startup.
 */
@Component
class EmbeddingWarmup {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingWarmup.class);

    private final EmbeddingClient embeddings;

    EmbeddingWarmup(TollgateProperties properties) {
        // Its own client with the long timeout: loading the model can take seconds, which the
        // request path's short budget would never allow.
        TollgateProperties.Embedding embedding = properties.embedding();
        this.embeddings = new EmbeddingClient(embedding.baseUrl(), embedding.model(), embedding.prefix(),
                embedding.timeout());
    }

    @EventListener(ApplicationReadyEvent.class)
    void warmUp() {
        Thread.ofVirtual().name("embedding-warmup").start(() -> {
            if (embeddings.embed("warm up").isPresent()) {
                log.info("Embedding model is ready");
            }
        });
    }
}
