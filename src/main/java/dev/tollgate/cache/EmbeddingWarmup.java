package dev.tollgate.cache;

import dev.tollgate.TollgateProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Ollama loads a model into memory on its first use, and unloads it after 5 idle minutes. Loading takes
 * far longer than a request's embedding budget, and a request that gives up cancels it. So the loading
 * is done here, in the background with a long timeout: at startup, and whenever a request finds the
 * model too slow. A slow or missing Ollama never delays startup or a request.
 */
@Component
class EmbeddingWarmup {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingWarmup.class);

    private final EmbeddingClient embeddings;
    private final AtomicBoolean loading = new AtomicBoolean();

    EmbeddingWarmup(TollgateProperties properties) {
        // Its own client with the long timeout, which the request path's short budget would never allow.
        TollgateProperties.Embedding embedding = properties.embedding();
        this.embeddings = new EmbeddingClient(embedding.baseUrl(), embedding.model(), embedding.prefix(),
                embedding.timeout());
    }

    /** One at a time, so a busy Ollama gets at most one extra embedding to make. */
    @EventListener(ApplicationReadyEvent.class)
    void loadInBackground() {
        if (!loading.compareAndSet(false, true)) {
            return;
        }
        Thread.ofVirtual().name("embedding-warmup").start(() -> {
            try {
                if (embeddings.embed("warm up").isPresent()) {
                    log.info("Embedding model is ready");
                }
            } finally {
                loading.set(false);
            }
        });
    }
}
