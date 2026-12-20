package dev.tollgate.cache;

import dev.tollgate.TollgateProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

/** Past questions and answers in PostgreSQL, searchable by meaning with pgvector. */
@Component
class SemanticCache {

    /** nomic-embed-text gives 768 numbers. The database column has the same size. */
    static final int DIMENSIONS = 768;

    /**
     * The most similar earlier question from the same team with the same context.
     * {@code <=>} is pgvector's cosine distance; similarity is 1 minus distance.
     */
    static final String NEAREST = """
            select prompt, response, 1 - (embedding <=> cast(:embedding as vector)) as similarity
            from semantic_cache
            where team = :team and context_hash = :context and expires_at > now()
            order by embedding <=> cast(:embedding as vector)
            limit 1""";

    /**
     * Settings for the search above, for its own transaction only ({@code is_local = true}).
     *
     * <p>Found by the load test: PostgreSQL's planner overestimates the HNSW index's cost, so with a
     * few thousand questions in one team it compared the new question with every one of them (20-40
     * ms, growing with the cache) instead of using the index (about 1 ms). Under load that held
     * database connections long enough to run out of them.
     *
     * <p>So whole-table and bitmap scans are turned off. The planner still chooses between the HNSW
     * index and the (team, context) index: a small team is searched exactly through the second, a
     * large one through HNSW. {@code iterative_scan} makes HNSW keep searching until it finds rows
     * that pass the team filter, in strict distance order, instead of returning nothing.
     *
     * <p>Also found by the load test: after five uses the JDBC driver prepares the statement on the
     * server, and PostgreSQL may then switch to one generic plan for all calls. A generic plan does
     * not know the vector, so it cannot use the vector index, and each search took 750 ms. A fresh
     * plan for each call costs well under a millisecond.
     */
    static final String SEARCH_SETTINGS = """
            select set_config('enable_seqscan', 'off', true),
                   set_config('enable_bitmapscan', 'off', true),
                   set_config('hnsw.iterative_scan', 'strict_order', true),
                   set_config('plan_cache_mode', 'force_custom_plan', true)""";

    record Candidate(String prompt, String response, double similarity) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final Duration ttl;

    SemanticCache(JdbcClient jdbc, TransactionTemplate transactions, TollgateProperties properties) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.ttl = properties.cache().ttl();
    }

    Optional<Candidate> nearest(String team, String contextHash, float[] embedding) {
        return transactions.execute(status -> {
            jdbc.sql(SEARCH_SETTINGS).query().singleRow();
            return jdbc.sql(NEAREST)
                    .param("embedding", literal(embedding))
                    .param("team", team)
                    .param("context", contextHash)
                    .query((row, i) -> new Candidate(row.getString(1), row.getString(2), row.getDouble(3)))
                    .optional();
        });
    }

    void store(String team, String contextHash, String prompt, float[] embedding, String response) {
        jdbc.sql("""
                        insert into semantic_cache (team, context_hash, prompt, embedding, response, expires_at)
                        values (:team, :context, :prompt, cast(:embedding as vector), :response, :expires)""")
                .param("team", team)
                .param("context", contextHash)
                .param("prompt", prompt)
                .param("embedding", literal(embedding))
                .param("response", response)
                .param("expires", OffsetDateTime.now(ZoneOffset.UTC).plus(ttl))
                .update();
    }

    int deleteExpired() {
        return jdbc.sql("delete from semantic_cache where expires_at <= now()").update();
    }

    /** pgvector's text format: [0.1,0.2,...] */
    static String literal(float[] vector) {
        StringBuilder text = new StringBuilder(vector.length * 10).append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                text.append(',');
            }
            text.append(vector[i]);
        }
        return text.append(']').toString();
    }
}
