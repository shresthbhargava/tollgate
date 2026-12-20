package dev.tollgate;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class CacheTest extends IntegrationTest {

    private static final String CACHE = "X-Tollgate-Cache";

    private String key;

    @Autowired
    MeterRegistry meters;

    /** How often the semantic lookup was skipped for this reason, since the app started. */
    private double skipped(String reason) {
        Counter counter = meters.find("tollgate.cache.semantic.skipped").tag("reason", reason).counter();
        return counter == null ? 0 : counter.count();
    }

    @BeforeEach
    void setUp() throws Exception {
        key = createKey("support");
        groq.stubFor(post(GROQ_PATH).willReturn(okJson(completion("an answer", "stop"))));
    }

    private void embeds(String text, int topic, double tilt) {
        ollama.stubFor(post(EMBEDDINGS_PATH).withRequestBody(containing(text))
                .willReturn(okJson(embedding(topic, tilt))));
    }

    private String cacheStatus(HttpResponse<String> response) {
        return response.headers().firstValue(CACHE).orElse("none");
    }

    @Test
    void slowEmbeddingIsGivenUpAfterItsTimeBudget() throws Exception {
        // Tests allow the embedding 1 s; this one takes 3 s.
        ollama.stubFor(post(EMBEDDINGS_PATH).willReturn(okJson(embedding(0, 0.0)).withFixedDelay(3000)));
        double before = skipped("unavailable");

        long start = System.nanoTime();
        HttpResponse<String> first = chatWithCache(key, request("fast", "Is the shop open on Sunday?"));
        long millis = (System.nanoTime() - start) / 1_000_000;

        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(cacheStatus(first)).isEqualTo("miss");
        assertThat(millis).isLessThan(2500);
        assertThat(skipped("unavailable") - before).isEqualTo(1);
        // The answer is still kept for exact repeats, which need no embedding.
        assertThat(cacheStatus(chatWithCache(key, request("fast", "Is the shop open on Sunday?")))).isEqualTo("exact");
    }

    /**
     * Ollama unloads an idle model after 5 minutes, and a request that gives up cancels the loading. So
     * without this, similar questions were never recognised again until the gateway restarted.
     */
    @Test
    void aSlowEmbeddingLoadsTheModelInTheBackground() throws Exception {
        ollama.stubFor(post(EMBEDDINGS_PATH).willReturn(okJson(embedding(0, 0.0)).withFixedDelay(3000)));

        // Asked more than once, because only one load runs at a time and an earlier test may have started it.
        AtomicInteger asked = new AtomicInteger();
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            chatWithCache(key, request("fast", "Is shop " + asked.incrementAndGet() + " open on Monday?"));
            ollama.verify(postRequestedFor(urlEqualTo(EMBEDDINGS_PATH)).withRequestBody(containing("warm up")));
        });
    }

    @Test
    void whenTheEmbeddingServiceIsBusyTheLookupIsSkippedWithoutWaiting() throws Exception {
        // Tests allow 2 embeddings at a time. Six new questions at once: the extra ones skip the
        // semantic lookup instead of queueing behind a slow embedding service.
        ollama.stubFor(post(EMBEDDINGS_PATH).willReturn(okJson(embedding(0, 0.0)).withFixedDelay(3000)));
        double before = skipped("busy");

        List<Future<HttpResponse<String>>> responses = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 6; i++) {
                String question = "Do you deliver to area number " + i + "?";
                responses.add(executor.submit(() -> chatWithCache(key, request("fast", question))));
            }
        }

        for (Future<HttpResponse<String>> response : responses) {
            assertThat(response.get().statusCode()).isEqualTo(200);
        }
        assertThat(skipped("busy") - before).isGreaterThanOrEqualTo(1);
    }

    @Test
    void exactOnlyRequestSkipsTheSemanticCacheButStillUsesExactMatches() throws Exception {
        embeds("How do I reset my password?", 0, 0.0);
        embeds("I forgot my password, how can I reset it?", 0, 0.1);
        chatWithCache(key, request("fast", "How do I reset my password?"));
        int embeddingsBefore = ollama.findAll(postRequestedFor(urlEqualTo(EMBEDDINGS_PATH))).size();

        HttpResponse<String> paraphrase = send("POST", CHAT, key, request("fast", "I forgot my password, how can I reset it?"),
                CACHE, "exact");
        HttpResponse<String> repeat = send("POST", CHAT, key, request("fast", "How do I reset my password?"),
                CACHE, "exact");

        assertThat(cacheStatus(paraphrase)).isEqualTo("miss");
        assertThat(cacheStatus(repeat)).isEqualTo("exact");
        // No embedding was made for the exact-only requests.
        assertThat(ollama.findAll(postRequestedFor(urlEqualTo(EMBEDDINGS_PATH)))).hasSize(embeddingsBefore);
    }

    @Test
    void exactRepeatIsServedFromCache() throws Exception {
        HttpResponse<String> first = chatWithCache(key, request("fast", "What are your hours?"));
        HttpResponse<String> second = chatWithCache(key, request("fast", "What are your hours?"));

        assertThat(cacheStatus(first)).isEqualTo("miss");
        assertThat(cacheStatus(second)).isEqualTo("exact");
        assertThat(second.body()).isEqualTo(first.body());
        groq.verify(1, postRequestedFor(urlEqualTo(GROQ_PATH)));
    }

    @Test
    void paraphraseIsServedFromSemanticCache() throws Exception {
        embeds("How do I reset my password?", 0, 0.0);
        embeds("I forgot my password, how can I reset it?", 0, 0.1);

        chatWithCache(key, request("fast", "How do I reset my password?"));
        HttpResponse<String> second = chatWithCache(key, request("fast", "I forgot my password, how can I reset it?"));

        assertThat(cacheStatus(second)).isEqualTo("semantic");
        assertThat(second.body()).contains("an answer");
        groq.verify(1, postRequestedFor(urlEqualTo(GROQ_PATH)));
    }

    @Test
    void guardRefusesAQuestionWithADifferentOrderNumber() throws Exception {
        // Identical vectors: to the embedding model these questions look the same.
        embeds("Refund order 4812", 0, 0.0);
        embeds("Refund order 4813", 0, 0.0);

        chatWithCache(key, request("fast", "Refund order 4812"));
        HttpResponse<String> second = chatWithCache(key, request("fast", "Refund order 4813"));

        assertThat(cacheStatus(second)).isEqualTo("guard");
        groq.verify(2, postRequestedFor(urlEqualTo(GROQ_PATH)));
    }

    @Test
    void unrelatedQuestionMisses() throws Exception {
        embeds("How do I reset my password?", 0, 0.0);
        embeds("Do you ship to Canada?", 5, 0.0);

        chatWithCache(key, request("fast", "How do I reset my password?"));

        assertThat(cacheStatus(chatWithCache(key, request("fast", "Do you ship to Canada?")))).isEqualTo("miss");
    }

    @Test
    void sameQuestionWithADifferentSystemPromptDoesNotMatch() throws Exception {
        embeds("What is the refund window?", 0, 0.0);
        String asShop = "{\"model\":\"fast\",\"messages\":[{\"role\":\"system\",\"content\":\"You support ShopA\"},"
                + "{\"role\":\"user\",\"content\":\"What is the refund window?\"}]}";
        String asBank = asShop.replace("ShopA", "BankB");

        chatWithCache(key, asShop);

        assertThat(cacheStatus(chatWithCache(key, asBank))).isEqualTo("miss");
    }

    @Test
    void teamsDoNotShareCachedAnswers() throws Exception {
        String otherTeam = createKey("billing");

        chatWithCache(key, request("fast", "What are your hours?"));

        assertThat(cacheStatus(chatWithCache(otherTeam, request("fast", "What are your hours?")))).isEqualTo("miss");
    }

    @Test
    void skipsRequestsThatShouldNotBeCached() throws Exception {
        String random = "{\"model\":\"fast\",\"temperature\":0.7,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
        String withTools = "{\"model\":\"fast\",\"tools\":[],\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";

        assertThat(cacheStatus(chatWithCache(key, random))).isEqualTo("skip");
        assertThat(cacheStatus(chatWithCache(key, withTools))).isEqualTo("skip");
        assertThat(cacheStatus(chat(key, request("fast", "hi")))).isEqualTo("skip");
    }

    @Test
    void cutOffAnswersAreNotStored() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(okJson(completion("an unfinished", "length"))));

        chatWithCache(key, request("fast", "Write a long essay"));

        assertThat(cacheStatus(chatWithCache(key, request("fast", "Write a long essay")))).isEqualTo("miss");
    }

    @Test
    void keepsWorkingWhenTheEmbeddingServiceIsDown() throws Exception {
        ollama.stubFor(post(EMBEDDINGS_PATH).willReturn(serverError()));

        HttpResponse<String> first = chatWithCache(key, request("fast", "What are your hours?"));
        HttpResponse<String> second = chatWithCache(key, request("fast", "What are your hours?"));

        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(cacheStatus(second)).isEqualTo("exact");
    }

    @Test
    void semanticAnswerSaysHowCloseTheMatchWas() throws Exception {
        embeds("How do I reset my password?", 0, 0.0);
        embeds("I forgot my password, how can I reset it?", 0, 0.1);

        HttpResponse<String> first = chatWithCache(key, request("fast", "How do I reset my password?"));
        HttpResponse<String> second = chatWithCache(key, request("fast", "I forgot my password, how can I reset it?"));

        assertThat(second.headers().firstValue("X-Tollgate-Similarity")).contains("0.995");
        assertThat(second.headers().firstValue("X-Tollgate-Guard")).isEmpty();
        // Nothing similar was found for the first question, so there is nothing to explain.
        assertThat(first.headers().firstValue("X-Tollgate-Similarity")).isEmpty();
        assertThat(first.headers().firstValue("X-Tollgate-Guard")).isEmpty();
    }

    @Test
    void refusedMatchSaysWhichDetailsDiffered() throws Exception {
        embeds("Refund order 4812", 0, 0.0);
        embeds("Refund order 4813", 0, 0.0);

        chatWithCache(key, request("fast", "Refund order 4812"));
        HttpResponse<String> second = chatWithCache(key, request("fast", "Refund order 4813"));

        assertThat(second.headers().firstValue("X-Tollgate-Guard")).contains("numbers");
        assertThat(second.headers().firstValue("X-Tollgate-Similarity")).contains("1.000");
    }
}
