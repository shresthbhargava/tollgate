package dev.tollgate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The admin endpoints and static files behind the web console. Rows are inserted directly, so counts are exact. */
class ConsoleApiTest extends IntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private String team;
    private OffsetDateTime now;

    @BeforeEach
    void setUp() {
        team = team("console");
        now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }

    private UUID row(OffsetDateTime at, int status, String cache, String provider, int latencyMs, long cost, long saved,
                     String failedProviders) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        insert into usage_events (id, occurred_at, team, route, provider, model, status, error_type, cache,
                            prompt_tokens, completion_tokens, cost_micros, saved_micros, latency_ms, failed_providers)
                        values (:id, :at, :team, 'fast', :provider, 'a-model', :status, :error, :cache, 5, 3, :cost,
                            :saved, :latency, :failed)""")
                .param("id", id).param("at", at).param("team", team).param("provider", provider)
                .param("status", status).param("error", status >= 400 ? "provider_error" : null).param("cache", cache)
                .param("cost", cost).param("saved", saved).param("latency", latencyMs).param("failed", failedProviders)
                .update();
        return id;
    }

    private JsonNode get(String path) throws Exception {
        HttpResponse<String> response = send("GET", path, "test-admin", null);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JSON.readTree(response.body());
    }

    private static List<String> ids(JsonNode page) {
        List<String> ids = new ArrayList<>();
        page.get("requests").forEach(request -> ids.add(request.get("id").asString()));
        return ids;
    }

    // --- Overview ---

    @Test
    void overviewAddsUpRequestsSavingsAndTypicalTimes() throws Exception {
        row(now, 200, "miss", "groq", 100, 11, 0, null);
        row(now, 200, "miss", "gemini", 300, 20, 0, "groq:rate_limited");
        row(now, 200, "guard", "gemini", 500, 20, 0, "groq:timeout");
        row(now, 200, "exact", null, 4, 0, 11, null);
        row(now, 200, "semantic", null, 8, 0, 11, null);
        row(now, 502, "miss", null, 900, 0, 0, "groq:timeout,gemini:failed");
        row(now.minusDays(40), 200, "miss", "groq", 100, 99, 0, null);

        JsonNode overview = get("/admin/overview?hours=24&team=" + team);

        JsonNode totals = overview.get("totals");
        assertThat(totals.get("requests").longValue()).isEqualTo(6);
        assertThat(totals.get("answered").longValue()).isEqualTo(3);
        assertThat(totals.get("remembered").longValue()).isEqualTo(2);
        assertThat(totals.get("failed").longValue()).isEqualTo(1);
        assertThat(totals.get("costUsd").decimalValue()).isEqualByComparingTo("0.000051");
        assertThat(totals.get("savedUsd").decimalValue()).isEqualByComparingTo("0.000022");
        assertThat(totals.get("modelMs").longValue()).isEqualTo(300);
        assertThat(totals.get("cacheMs").longValue()).isEqualTo(6);

        JsonNode groq = provider(overview, "groq");
        assertThat(groq.get("answered").longValue()).isEqualTo(1);
        assertThat(groq.get("circuit").asString()).isEqualTo("closed");
        assertThat(groq.get("hasKey").booleanValue()).isTrue();
        assertThat(groq.get("failures").get("timeout").longValue()).isEqualTo(2);
        assertThat(groq.get("failures").get("rate_limited").longValue()).isEqualTo(1);
        assertThat(provider(overview, "keyless").get("hasKey").booleanValue()).isFalse();
    }

    private static JsonNode provider(JsonNode overview, String name) {
        for (JsonNode provider : overview.get("providers")) {
            if (provider.get("name").asString().equals(name)) {
                return provider;
            }
        }
        throw new AssertionError("No provider " + name + " in " + overview);
    }

    @Test
    void overviewHasASlotForEveryHourEvenWhenNothingHappened() throws Exception {
        row(now, 200, "miss", "groq", 100, 11, 0, null);

        JsonNode overview = get("/admin/overview?hours=24&team=" + team);

        JsonNode traffic = overview.get("traffic");
        assertThat(traffic.size()).isEqualTo(24);
        long answered = 0;
        for (JsonNode slot : traffic) {
            answered += slot.get("answered").longValue();
        }
        assertThat(answered).isEqualTo(1);
        assertThat(traffic.get(0).get("answered").longValue()).isZero();
    }

    /** Chrome still reports India's old zone name, which PostgreSQL may not know. */
    @ParameterizedTest
    @ValueSource(strings = {"Asia/Kolkata", "Asia/Calcutta"})
    void overviewOfAWeekHasOneSlotPerDayInTheViewersTimeZone(String zone) throws Exception {
        row(now, 200, "miss", "groq", 100, 11, 0, null);

        JsonNode traffic = get("/admin/overview?hours=168&zone=" + zone + "&team=" + team).get("traffic");

        assertThat(traffic.size()).isEqualTo(7);
        // Midnight in India is 18:30 UTC the day before.
        assertThat(OffsetDateTime.parse(traffic.get(0).get("start").asString())
                .withOffsetSameInstant(ZoneOffset.UTC).toLocalTime()).hasToString("18:30");
        assertThat(traffic.get(6).get("answered").longValue()).isEqualTo(1);
    }

    @Test
    void overviewOfAQuietTeamIsZerosNotAnError() throws Exception {
        JsonNode totals = get("/admin/overview?team=" + team).get("totals");

        assertThat(totals.get("requests").longValue()).isZero();
        assertThat(totals.get("modelMs").isNull()).isTrue();
    }

    // --- Request history ---

    @Test
    void historyIsNewestFirstWithWhatHappened() throws Exception {
        UUID older = row(now.minusMinutes(5), 200, "exact", null, 4, 0, 11, null);
        UUID newer = row(now, 200, "miss", "gemini", 300, 20, 0, "groq:rate_limited");

        JsonNode page = get("/admin/requests?team=" + team);

        assertThat(ids(page)).containsExactly(newer.toString(), older.toString());
        assertThat(page.get("next").isNull()).isTrue();
        JsonNode first = page.get("requests").get(0);
        assertThat(first.get("provider").asString()).isEqualTo("gemini");
        assertThat(first.get("costUsd").decimalValue()).isEqualByComparingTo("0.000020");
        assertThat(first.get("failedProviders").get(0).asString()).isEqualTo("groq:rate_limited");
        assertThat(page.get("requests").get(1).get("savedUsd").decimalValue()).isEqualByComparingTo("0.000011");
    }

    @Test
    void historyCanBeFiltered() throws Exception {
        UUID exact = row(now, 200, "exact", null, 4, 0, 11, null);
        UUID gemini = row(now, 200, "miss", "gemini", 300, 20, 0, null);
        UUID failed = row(now, 502, "miss", null, 900, 0, 0, null);
        String history = "/admin/requests?team=" + team;

        assertThat(ids(get(history + "&cache=exact"))).containsExactly(exact.toString());
        assertThat(ids(get(history + "&provider=gemini"))).containsExactly(gemini.toString());
        assertThat(ids(get(history + "&failed=true"))).containsExactly(failed.toString());
        assertThat(ids(get(history + "&cache=miss&provider=gemini&failed=true"))).isEmpty();
    }

    @Test
    void pagingThroughRequestsWithTheSameTimestampShowsEachOnce() throws Exception {
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            expected.add(row(now, 200, "miss", "groq", 100, 11, 0, null).toString());
        }

        List<String> seen = new ArrayList<>();
        String next = "";
        int pages = 0;
        do {
            JsonNode page = get("/admin/requests?limit=2&team=" + team
                    + (next.isEmpty() ? "" : "&before=" + URLEncoder.encode(next, StandardCharsets.UTF_8)));
            seen.addAll(ids(page));
            next = page.get("next").isNull() ? "" : page.get("next").asString();
            pages++;
        } while (!next.isEmpty() && pages < 10);

        assertThat(seen).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(pages).isEqualTo(3);
    }

    // --- Both ---

    @ParameterizedTest
    @ValueSource(strings = {
            "/admin/overview?hours=0", "/admin/overview?hours=721", "/admin/overview?hours=abc",
            "/admin/overview?hours=49",
            "/admin/overview?zone=Mars/Olympus", "/admin/overview?zone=%2B05:30",
            "/admin/requests?limit=0", "/admin/requests?limit=201", "/admin/requests?cache=sometimes",
            "/admin/requests?before=yesterday", "/admin/requests?before=2026-12-20T10:00:00Z_nope"})
    void badParametersAreTheClientsMistake(String path) throws Exception {
        HttpResponse<String> response = send("GET", path, "test-admin", null);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("\"type\":\"invalid_request_error\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin/overview", "/admin/requests", "/admin/keys", "/admin/teams"})
    void everythingNeedsTheAdminSecret(String path) throws Exception {
        assertThat(send("GET", path, null, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", path, "nope", null).statusCode()).isEqualTo(401);
        assertThat(send("GET", path, createKey(team), null).statusCode()).isEqualTo(401);
    }

    // --- Serving the console ---

    @Test
    void consoleMayOnlyRunItsOwnScriptsAndIsAlwaysRevalidated() throws Exception {
        HttpResponse<String> page = send("GET", "/", null, null);

        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.headers().firstValue("Content-Security-Policy").orElse(""))
                .contains("default-src 'none'")
                .contains("script-src 'self'")
                .contains("connect-src 'self'")
                .contains("frame-ancestors 'none'")
                .doesNotContain("unsafe");
        assertThat(page.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
        // Otherwise a browser may keep an old page that asks for files the new version no longer has.
        assertThat(page.headers().firstValue("Cache-Control")).contains("no-cache");
    }

    @Test
    void adminAnswersAreNeverStoredByTheBrowser() throws Exception {
        HttpResponse<String> created = send("POST", "/admin/keys", "test-admin", "{\"team\":\"" + team + "\"}");

        assertThat(created.headers().firstValue("Cache-Control")).contains("no-store");
    }
}
