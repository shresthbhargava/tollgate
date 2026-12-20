package dev.tollgate.cache;

import dev.tollgate.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Found by the load test: with a few thousand cached questions in one team, PostgreSQL compared the
 * new question with every one of them (20-40 ms) instead of using the HNSW vector index (about 1 ms),
 * and under load the database connections ran out.
 */
class SemanticSearchTest extends IntegrationTest {

    @Autowired
    SemanticCache semantic;

    @Autowired
    TransactionTemplate transactions;

    @BeforeEach
    void manyQuestionsInOneTeam() {
        // 4,000 random questions for one team and context. "where i > 0" ties the random vector to
        // each row; without it PostgreSQL would compute one vector and reuse it for every row.
        jdbc.sql("""
                insert into semantic_cache (team, context_hash, prompt, embedding, response, expires_at)
                select 'big', 'ctx', 'random question ' || i,
                       (select array_agg(random() - 0.5) from generate_series(1, 768) where i > 0)::vector,
                       'random answer', now() + interval '1 day'
                from generate_series(1, 4000) i""").update();
        jdbc.sql("analyze semantic_cache").update();
    }

    private static float[] axis(int index, float tilt) {
        float[] vector = new float[SemanticCache.DIMENSIONS];
        vector[index] = 1;
        vector[index + 1] = tilt;
        return vector;
    }

    @Test
    void aLargeTeamIsSearchedWithTheVectorIndexAndTheNearestQuestionIsStillFound() {
        semantic.store("big", "ctx", "the real question", axis(5, 0), "the real answer");

        assertThat(semantic.nearest("big", "ctx", axis(5, 0.05f))).hasValueSatisfying(candidate -> {
            assertThat(candidate.prompt()).isEqualTo("the real question");
            assertThat(candidate.similarity()).isGreaterThan(0.99);
        });
        assertThat(plan("big", axis(5, 0.05f))).contains("semantic_cache_embedding");
    }

    @Test
    void aSmallTeamIsStillFoundNextToALargeOne() {
        semantic.store("tiny", "ctx", "a small team's question", axis(7, 0), "its answer");

        assertThat(semantic.nearest("tiny", "ctx", axis(7, 0.05f)))
                .hasValueSatisfying(candidate -> assertThat(candidate.prompt()).isEqualTo("a small team's question"));
        assertThat(semantic.nearest("tiny", "other context", axis(7, 0.05f))).isEmpty();
    }

    @Test
    void expiredQuestionsAreDeletedAndTheRestStay() {
        semantic.store("tiny", "ctx", "an old question", axis(7, 0), "old");
        semantic.store("tiny", "ctx", "a new question", axis(9, 0), "new");
        jdbc.sql("update semantic_cache set expires_at = now() - interval '1 minute' where prompt = 'an old question'")
                .update();

        assertThat(semantic.deleteExpired()).isEqualTo(1);
        assertThat(jdbc.sql("select prompt from semantic_cache where team = 'tiny'").query(String.class).list())
                .containsExactly("a new question");
    }

    /**
     * PostgreSQL's plan for the search with the cache's settings, as a prepared statement that has
     * already run several times: the state the gateway's searches are in after the first few.
     */
    private String plan(String team, float[] vector) {
        String prepared = SemanticCache.NEAREST
                .replace(":embedding", "$1").replace(":team", "$2").replace(":context", "$3");
        String execute = "execute nearest('" + SemanticCache.literal(vector) + "', '" + team + "', 'ctx')";
        return transactions.execute(status -> {
            jdbc.sql(SemanticCache.SEARCH_SETTINGS).query().singleRow();
            jdbc.sql("prepare nearest(text, text, text) as " + prepared).update();
            try {
                // PostgreSQL considers switching to a generic plan from the sixth run on.
                for (int i = 0; i < 6; i++) {
                    jdbc.sql(execute).query().listOfRows();
                }
                return String.join("\n", jdbc.sql("explain " + execute).query(String.class).list());
            } finally {
                jdbc.sql("deallocate nearest").update();
            }
        });
    }
}
