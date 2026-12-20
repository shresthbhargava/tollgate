package dev.tollgate.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Deletes remembered questions once they expire. Redis does this by itself; PostgreSQL doesn't. */
@Component
@EnableScheduling
class ExpiredCacheCleanup {

    private static final Logger log = LoggerFactory.getLogger(ExpiredCacheCleanup.class);

    private final SemanticCache cache;

    ExpiredCacheCleanup(SemanticCache cache) {
        this.cache = cache;
    }

    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT1H")
    void deleteExpired() {
        int deleted = cache.deleteExpired();
        if (deleted > 0) {
            log.info("Deleted {} expired questions", deleted);
        }
    }
}
