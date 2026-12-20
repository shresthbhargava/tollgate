package dev.tollgate;

import dev.tollgate.util.Hashing;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class KeysTest extends IntegrationTest {

    @Test
    void guessingTheAdminSecretIsStoppedEvenWhenTheNextGuessIsRight() throws Exception {
        for (int i = 0; i < 10; i++) {
            assertThat(send("GET", "/admin/teams", "guess-" + i, null).statusCode()).isEqualTo(401);
        }

        HttpResponse<String> right = send("GET", "/admin/teams", SECRET, null);

        assertThat(right.statusCode()).isEqualTo(429);
        assertThat(right.body()).contains("Too many wrong admin secrets. Try again in 15 minutes.");
        assertThat(Integer.parseInt(right.headers().firstValue("Retry-After").orElseThrow())).isBetween(1, 900);
    }

    @Test
    void requestsWithoutASecretAreRefusedButAreNotGuesses() throws Exception {
        for (int i = 0; i < 12; i++) {
            assertThat(send("GET", "/admin/teams", null, null).statusCode()).isEqualTo(401);
        }
        assertThat(send("GET", "/admin/teams", SECRET, null).statusCode()).isEqualTo(200);
    }

    /** Visitors of the online demo can see this team's traffic, so no real app may use the name. */
    @Test
    void theDemosTeamNameIsReserved() throws Exception {
        HttpResponse<String> refused = send("POST", "/admin/keys", SECRET, "{\"team\":\" demo \"}");

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("The team name 'demo' is reserved");
        assertThat(send("POST", "/admin/keys", SECRET, "{\"team\":\"demos\"}").statusCode()).isEqualTo(201);
    }

    @Test
    void theDemoIsOffUnlessTurnedOn() throws Exception {
        assertThat(send("GET", "/demo", null, null).body()).contains("\"enabled\":false");
        assertThat(send("POST", "/demo/ask", null, "{\"question\":\"hi\"}").statusCode()).isEqualTo(404);
        assertThat(send("GET", "/admin/overview", null, null).statusCode()).isEqualTo(401);
    }

    @Test
    void rejectsMissingOrUnknownKey() throws Exception {
        assertThat(chat(null, request("solo", "hi")).statusCode()).isEqualTo(401);
        assertThat(chat("tg_wrong", request("solo", "hi")).statusCode()).isEqualTo(401);
        groq.verify(0, postRequestedFor(urlEqualTo(GROQ_PATH)));
    }

    @Test
    void revokedKeyStopsWorkingImmediatelyEvenWhenCached() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(okJson(completion("hi", "stop"))));
        HttpResponse<String> created = send("POST", "/admin/keys", SECRET, "{\"team\":\"search\"}");
        String key = field(created.body(), "key");
        String id = field(created.body(), "id");

        // The first request puts the key in the in-memory key cache.
        assertThat(chat(key, request("solo", "hi")).statusCode()).isEqualTo(200);
        assertThat(send("DELETE", "/admin/keys/" + id, SECRET, null).statusCode()).isEqualTo(204);

        assertThat(chat(key, request("solo", "hi")).statusCode()).isEqualTo(401);
    }

    @Test
    void storesOnlyTheHashOfAKey() throws Exception {
        String key = createKey("search");
        Integer plain = jdbc.sql("select count(*) from api_keys where key_hash = :key")
                .param("key", key).query(Integer.class).single();
        assertThat(plain).isZero();
    }

    @Test
    void adminApiNeedsTheAdminSecret() throws Exception {
        assertThat(send("POST", "/admin/keys", "nope", "{\"team\":\"x\"}").statusCode()).isEqualTo(401);
        assertThat(send("POST", "/admin/keys", null, "{\"team\":\"x\"}").statusCode()).isEqualTo(401);
    }

    private JsonNode listed(String id) throws Exception {
        HttpResponse<String> response = send("GET", "/admin/keys", SECRET, null);
        assertThat(response.statusCode()).isEqualTo(200);
        for (JsonNode key : JsonMapper.builder().build().readTree(response.body())) {
            if (key.get("id").asString().equals(id)) {
                return key;
            }
        }
        throw new AssertionError("Key " + id + " is not listed");
    }

    @Test
    void listedKeyCanBeRecognisedButNotUsed() throws Exception {
        String team = team("search");
        HttpResponse<String> created = send("POST", "/admin/keys", SECRET,
                "{\"team\":\"" + team + "\",\"rateLimitPerMinute\":7}");
        String key = field(created.body(), "key");

        JsonNode listed = listed(field(created.body(), "id"));

        assertThat(listed.get("team").asString()).isEqualTo(team);
        assertThat(listed.get("hint").asString()).hasSize(4).isEqualTo(key.substring(key.length() - 4));
        assertThat(listed.get("rateLimitPerMinute").intValue()).isEqualTo(7);
        assertThat(listed.get("defaultRateLimit").booleanValue()).isFalse();
        assertThat(listed.get("revokedAt").isNull()).isTrue();
        assertThat(listed.get("lastUsedAt").isNull()).isTrue();
        assertThat(listed.toString()).doesNotContain(key).doesNotContain(Hashing.sha256Hex(key));
    }

    @Test
    void turnedOffKeyStaysListed() throws Exception {
        String id = field(send("POST", "/admin/keys", SECRET, "{\"team\":\"search\"}").body(), "id");
        send("DELETE", "/admin/keys/" + id, SECRET, null);

        JsonNode listed = listed(id);

        assertThat(listed.get("revokedAt").isNull()).isFalse();
        // No limit of its own, so the list shows the one that applies.
        assertThat(listed.get("rateLimitPerMinute").intValue()).isEqualTo(10000);
        assertThat(listed.get("defaultRateLimit").booleanValue()).isTrue();
    }

    @Test
    void keyMadeBeforeHintsExistedIsListedWithoutOne() throws Exception {
        UUID id = UUID.randomUUID();
        jdbc.sql("insert into api_keys (id, team, key_hash) values (:id, 'old', :hash)")
                .param("id", id).param("hash", id.toString()).update();

        assertThat(listed(id.toString()).get("hint").isNull()).isTrue();
    }

    @Test
    void listShowsWhenAKeyWasLastUsed() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(okJson(completion("hi", "stop"))));
        HttpResponse<String> created = send("POST", "/admin/keys", SECRET, "{\"team\":\"search\"}");
        chat(field(created.body(), "key"), request("solo", "hi"));

        // The usage row travels through Kafka, so it arrives a moment later.
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(listed(field(created.body(), "id")).get("lastUsedAt").isNull()).isFalse());
    }
}
