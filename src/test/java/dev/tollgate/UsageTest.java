package dev.tollgate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class UsageTest extends IntegrationTest {

    private static final String TOPIC = "tollgate.usage";

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @BeforeEach
    void provider() {
        groq.stubFor(post(GROQ_PATH).willReturn(okJson(completion("an answer", "stop"))));
    }

    /** Waits for the usage row with this id: it travels through Kafka, so it arrives a moment later. */
    private Map<String, Object> row(String id) {
        return await().atMost(Duration.ofSeconds(20)).until(
                () -> jdbc.sql("select * from usage_events where id = :id").param("id", UUID.fromString(id))
                        .query().listOfRows(),
                rows -> rows.size() == 1).getFirst();
    }

    private Map<String, Object> onlyRowFor(String team) {
        return await().atMost(Duration.ofSeconds(20)).until(
                () -> jdbc.sql("select * from usage_events where team = :team").param("team", team)
                        .query().listOfRows(),
                rows -> rows.size() == 1).getFirst();
    }

    private static String requestId(HttpResponse<String> response) {
        return response.headers().firstValue("X-Tollgate-Request-Id").orElseThrow();
    }

    @Test
    void answeredRequestIsRecordedWithItsTokensCostAndProvider() throws Exception {
        String team = team("search");
        HttpResponse<String> response = chat(createKey(team), request("solo", "hi"));

        Map<String, Object> row = row(requestId(response));
        assertThat(row).containsEntry("team", team)
                .containsEntry("route", "solo")
                .containsEntry("provider", "groq")
                .containsEntry("model", "groq-model")
                .containsEntry("status", 200)
                .containsEntry("cache", "skip")
                .containsEntry("prompt_tokens", 5L)
                .containsEntry("completion_tokens", 3L)
                .containsEntry("tokens_estimated", false)
                .containsEntry("cost_micros", 11L)
                .containsEntry("streamed", false);
        assertThat(row.get("error_type")).isNull();
        assertThat(row.get("failed_providers")).isNull();
        assertThat((Integer) row.get("latency_ms")).isNotNegative();
    }

    @Test
    void fallbackRecordsWhichProvidersFailedFirst() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(serverError()));
        gemini.stubFor(post(GEMINI_PATH).willReturn(okJson(completion("from gemini", "stop"))));

        Map<String, Object> row = row(requestId(chat(createKey(team("search")), request("fast", "hi"))));

        assertThat(row).containsEntry("provider", "gemini").containsEntry("failed_providers", "groq:failed");
    }

    @Test
    void cachedAnswerIsRecordedAsFreeWithNoProvider() throws Exception {
        String key = createKey(team("support"));
        chatWithCache(key, request("solo", "What are your hours?"));

        Map<String, Object> row = row(requestId(chatWithCache(key, request("solo", "What are your hours?"))));

        assertThat(row).containsEntry("cache", "exact").containsEntry("cost_micros", 0L).containsEntry("status", 200);
        assertThat(row.get("provider")).isNull();
    }

    @Test
    void refusedRequestIsRecordedWithItsErrorType() throws Exception {
        String team = team("research");
        String key = createKey(team);
        send("PUT", "/admin/teams/" + team + "/budget", "test-admin", "{\"monthlyUsd\":0}");

        assertThat(chat(key, request("solo", "hi")).statusCode()).isEqualTo(402);

        assertThat(onlyRowFor(team)).containsEntry("status", 402)
                .containsEntry("error_type", "insufficient_quota")
                .containsEntry("cost_micros", 0L);
        groq.verify(0, postRequestedFor(urlEqualTo(GROQ_PATH)));
    }

    @Test
    void eventDeliveredTwiceIsStoredOnceAndABrokenEventIsSkipped() throws Exception {
        String team = team("replay");
        String duplicate = UUID.randomUUID().toString();
        String marker = UUID.randomUUID().toString();

        kafkaTemplate.send(TOPIC, team, event(duplicate, team)).get();
        kafkaTemplate.send(TOPIC, team, event(duplicate, team)).get();
        kafkaTemplate.send(TOPIC, team, "this is not an event").get();
        kafkaTemplate.send(TOPIC, team, event(marker, team)).get();

        row(marker);
        assertThat(jdbc.sql("select count(*) from usage_events where team = :team").param("team", team)
                .query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void spendIsRebuiltFromPostgresWhenRedisLosesIt() throws Exception {
        String team = team("search");
        row(requestId(chat(createKey(team), request("solo", "hi"))));

        redisTemplate.execute(connection -> {
            connection.serverCommands().flushAll();
            return null;
        }, true);

        HttpResponse<String> usage = send("GET", "/admin/teams/" + team + "/usage", "test-admin", null);
        assertThat(usage.body()).contains("\"spentUsd\":0.000011");
    }

    @Test
    void monthlyReportTotalsEachTeam() throws Exception {
        String first = team("alpha");
        String second = team("beta");
        String firstKey = createKey(first);
        row(requestId(chat(firstKey, request("solo", "one"))));
        row(requestId(chat(firstKey, request("solo", "two"))));
        row(requestId(chat(createKey(second), request("solo", "three"))));

        String month = YearMonth.now(ZoneOffset.UTC).toString();
        HttpResponse<String> report = send("GET", "/admin/usage?month=" + month, "test-admin", null);

        assertThat(report.statusCode()).isEqualTo(200);
        assertThat(report.body())
                .contains("{\"team\":\"" + first + "\",\"requests\":2,\"cacheHits\":0,\"errors\":0,"
                        + "\"promptTokens\":10,\"completionTokens\":6,\"costUsd\":0.000022}")
                .contains("{\"team\":\"" + second + "\",\"requests\":1,");
        assertThat(send("GET", "/admin/usage?month=" + month, null, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/admin/usage?month=december", "test-admin", null).statusCode()).isEqualTo(400);
    }

    @Test
    void metricsAreServedOnTheirOwnPort() throws Exception {
        String team = team("search");
        chat(createKey(team), request("solo", "hi"));

        HttpResponse<String> metrics = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + MANAGEMENT_PORT + "/actuator/prometheus")).build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(metrics.statusCode()).isEqualTo(200);
        assertThat(metrics.body())
                .contains("tollgate_requests_seconds_bucket{")
                .contains("tollgate_team_cost_usd_total{application=\"tollgate\",provider=\"groq\",team=\"" + team + "\"}")
                .contains("resilience4j_circuitbreaker_state{");
        assertThat(send("GET", "/actuator/prometheus", null, null).statusCode()).isEqualTo(404);
    }

    private static String event(String id, String team) {
        return """
                {"id":"%s","occurredAt":"2026-12-09T10:00:00Z","team":"%s","keyId":null,"route":"solo",
                 "provider":"groq","model":"groq-model","status":200,"errorType":null,"cache":"miss",
                 "promptTokens":5,"completionTokens":3,"tokensEstimated":false,"costMicros":11,
                 "latencyMs":40,"streamed":false,"failedProviders":[]}""".formatted(id, team);
    }

    @Test
    void cachedAnswerRecordsWhatItWouldHaveCost() throws Exception {
        String key = createKey(team("support"));
        Map<String, Object> first = row(requestId(chatWithCache(key, request("solo", "What are your hours?"))));
        Map<String, Object> second = row(requestId(chatWithCache(key, request("solo", "What are your hours?"))));

        assertThat(first).containsEntry("cost_micros", 11L).containsEntry("saved_micros", 0L);
        assertThat(second).containsEntry("cost_micros", 0L).containsEntry("saved_micros", 11L);
    }

    @Test
    void cachedAnswerIsServedEvenWhenItsSavingCannotBeWorkedOut() throws Exception {
        String key = createKey(team("support"));
        chatWithCache(key, request("solo", "What are your hours?"));
        String stored = await().atMost(Duration.ofSeconds(5)).until(() -> redisTemplate.keys("tg:exact:*"),
                keys -> keys.size() == 1).iterator().next();
        // So many tokens that their price doesn't fit in a long.
        redisTemplate.opsForValue().set(stored, completion("an answer", "stop")
                .replace("\"completion_tokens\":3", "\"completion_tokens\":" + Long.MAX_VALUE));

        HttpResponse<String> response = chatWithCache(key, request("solo", "What are your hours?"));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("an answer");
        assertThat(row(requestId(response))).containsEntry("status", 200).containsEntry("error_type", null)
                .containsEntry("cache", "exact").containsEntry("saved_micros", 0L);
    }

    @Test
    void eventQueuedByAnOlderVersionIsStillStored() throws Exception {
        String id = UUID.randomUUID().toString();

        // event() has no "savedMicros", like events waiting in Kafka while the gateway is upgraded.
        kafkaTemplate.send(TOPIC, "old", event(id, team("old"))).get();

        assertThat(row(id)).containsEntry("cost_micros", 11L).containsEntry("saved_micros", 0L);
    }
}
