package dev.tollgate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpResponse;
import java.time.Duration;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class LimitsTest extends IntegrationTest {

    private static final String STREAM_REQUEST =
            "{\"model\":\"solo\",\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    private static final String CONTENT_EVENT = "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"hi\"}}]}\n\n";
    private static final String USAGE_EVENT =
            "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":3,\"total_tokens\":8}}\n\n";
    private static final String DONE_EVENT = "data: [DONE]\n\n";

    @BeforeEach
    void provider() {
        groq.stubFor(post(GROQ_PATH).willReturn(okJson(completion("an answer", "stop"))));
    }

    private HttpResponse<String> setBudget(String team, String monthlyUsd) throws Exception {
        return send("PUT", "/admin/teams/" + team + "/budget", "test-admin", "{\"monthlyUsd\":" + monthlyUsd + "}");
    }

    private String usage(String team) throws Exception {
        HttpResponse<String> response = send("GET", "/admin/teams/" + team + "/usage", "test-admin", null);
        assertThat(response.statusCode()).isEqualTo(200);
        return response.body();
    }

    @Test
    void keyOverItsRateLimitGetsTooManyRequestsAndOtherKeysDoNot() throws Exception {
        String limited = createKey(team("search"), 3);
        String other = createKey(team("search"));

        for (int i = 0; i < 3; i++) {
            assertThat(chat(limited, request("solo", "hi " + i)).statusCode()).isEqualTo(200);
        }
        HttpResponse<String> blocked = chat(limited, request("solo", "hi"));

        assertThat(blocked.statusCode()).isEqualTo(429);
        assertThat(Integer.parseInt(blocked.headers().firstValue("Retry-After").orElse("0"))).isPositive();
        assertThat(chat(other, request("solo", "hi")).statusCode()).isEqualTo(200);
        groq.verify(4, postRequestedFor(urlEqualTo(GROQ_PATH)));
    }

    @Test
    void answerCarriesItsCostFromThePriceTable() throws Exception {
        HttpResponse<String> response = chat(createKey(team("search")), request("solo", "hi"));

        // 5 prompt tokens × $1 + 3 answer tokens × $2, per million tokens.
        assertThat(response.headers().firstValue("X-Tollgate-Cost-Usd")).contains("0.000011");
    }

    @Test
    void modelMissingFromThePriceTableIsChargedTheHighDefault() throws Exception {
        gemini.stubFor(post(GEMINI_PATH).willReturn(okJson(completion("from gemini", "stop"))));

        HttpResponse<String> response = chat(createKey(team("search")), request("gemini/unpriced-model", "hi"));

        // 8 tokens × $10 per million.
        assertThat(response.headers().firstValue("X-Tollgate-Cost-Usd")).contains("0.000080");
    }

    @Test
    void teamOverItsBudgetIsRefusedWithPaymentRequired() throws Exception {
        String key = createKey(team("research"));
        assertThat(setBudget(team("research"), "0.00001").statusCode()).isEqualTo(200);

        assertThat(chat(key, request("solo", "first")).statusCode()).isEqualTo(200);
        HttpResponse<String> refused = chat(key, request("solo", "second"));

        assertThat(refused.statusCode()).isEqualTo(402);
        assertThat(refused.body()).contains("insufficient_quota");
        groq.verify(1, postRequestedFor(urlEqualTo(GROQ_PATH)));
        assertThat(usage(team("research"))).contains("\"spentUsd\":0.000011").contains("\"budgetUsd\":0.00001");
    }

    @Test
    void cachedAnswersAreStillServedWhenOverBudget() throws Exception {
        String key = createKey(team("support"));
        setBudget(team("support"), "0.00001");

        chatWithCache(key, request("solo", "What are your hours?"));
        HttpResponse<String> cached = chatWithCache(key, request("solo", "What are your hours?"));

        assertThat(cached.statusCode()).isEqualTo(200);
        assertThat(cached.headers().firstValue("X-Tollgate-Cache")).contains("exact");
        assertThat(cached.headers().firstValue("X-Tollgate-Cost-Usd")).contains("0.000000");
        assertThat(chatWithCache(key, request("solo", "Something new")).statusCode()).isEqualTo(402);
    }

    @Test
    void budgetIsPerTeamAcrossAllItsKeys() throws Exception {
        String first = createKey(team("research"));
        String second = createKey(team("research"));
        setBudget(team("research"), "0.00001");

        chat(first, request("solo", "hi"));

        assertThat(chat(second, request("solo", "hi")).statusCode()).isEqualTo(402);
    }

    @Test
    void streamedAnswerIsCountedAndTheUsageEventIsHiddenFromAClientThatDidNotAskForIt() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(ok(CONTENT_EVENT + USAGE_EVENT + DONE_EVENT)
                .withHeader("Content-Type", "text/event-stream")));

        HttpResponse<String> response = chat(createKey(team("search")), STREAM_REQUEST);

        assertThat(response.body()).isEqualTo(CONTENT_EVENT + DONE_EVENT);
        assertThat(usage(team("search"))).contains("\"spentUsd\":0.000011");
        groq.verify(postRequestedFor(urlEqualTo(GROQ_PATH))
                .withRequestBody(matchingJsonPath("$.stream_options.include_usage", equalTo("true"))));
    }

    @Test
    void streamedUsageEventIsKeptWhenTheClientAskedForIt() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(ok(CONTENT_EVENT + USAGE_EVENT + DONE_EVENT)
                .withHeader("Content-Type", "text/event-stream")));
        String asked = STREAM_REQUEST.replace("\"stream\":true", "\"stream\":true,\"stream_options\":{\"include_usage\":true}");

        assertThat(chat(createKey(team("search")), asked).body()).isEqualTo(CONTENT_EVENT + USAGE_EVENT + DONE_EVENT);
    }

    @Test
    void streamWithoutUsageIsEstimatedFromItsLength() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(ok(CONTENT_EVENT + DONE_EVENT)
                .withHeader("Content-Type", "text/event-stream")));

        chat(createKey(team("search")), STREAM_REQUEST);

        assertThat(usage(team("search"))).doesNotContain("\"spentUsd\":0,").doesNotContain("\"spentUsd\":0.000000");
    }

    @Test
    void budgetApiNeedsTheAdminSecretAndAValidAmount() throws Exception {
        assertThat(send("PUT", "/admin/teams/x/budget", "nope", "{\"monthlyUsd\":5}").statusCode()).isEqualTo(401);
        assertThat(send("GET", "/admin/teams/x/usage", null, null).statusCode()).isEqualTo(401);
        assertThat(setBudget("x", "-1").statusCode()).isEqualTo(400);
    }

    @Test
    void teamWithNoBudgetSetUsesTheDefault() throws Exception {
        assertThat(usage("newteam")).contains("\"budgetUsd\":5");
    }

    @Test
    void everyTeamIsListedWithItsSpendBudgetAndKeys() throws Exception {
        String active = team("active");
        String budgetOnly = team("budget-only");
        chat(createKey(active), request("solo", "hi"));
        String revoked = field(send("POST", "/admin/keys", "test-admin", "{\"team\":\"" + active + "\"}").body(), "id");
        send("DELETE", "/admin/keys/" + revoked, "test-admin", null);
        setBudget(budgetOnly, "2.50");

        // Usage travels through Kafka, so it arrives a moment later.
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(listedTeam(active).get("requests").longValue()).isEqualTo(1));

        JsonNode first = listedTeam(active);
        assertThat(first.get("spentUsd").decimalValue()).isEqualByComparingTo("0.000011");
        assertThat(first.get("defaultBudget").booleanValue()).isTrue();
        assertThat(first.get("activeKeys").longValue()).isEqualTo(1);
        JsonNode second = listedTeam(budgetOnly);
        assertThat(second.get("budgetUsd").decimalValue()).isEqualByComparingTo("2.50");
        assertThat(second.get("defaultBudget").booleanValue()).isFalse();
        assertThat(second.get("requests").longValue()).isZero();
        assertThat(second.get("activeKeys").longValue()).isZero();
    }

    private JsonNode listedTeam(String name) throws Exception {
        HttpResponse<String> response = send("GET", "/admin/teams", "test-admin", null);
        assertThat(response.statusCode()).isEqualTo(200);
        for (JsonNode team : JsonMapper.builder().build().readTree(response.body())) {
            if (team.get("team").asString().equals(name)) {
                return team;
            }
        }
        throw new AssertionError("Team " + name + " is not listed");
    }
}
