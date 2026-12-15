package dev.tollgate;

import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;

import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

class KeysTest extends IntegrationTest {

    @Test
    void rejectsMissingOrUnknownKey() throws Exception {
        assertThat(chat(null, request("solo", "hi")).statusCode()).isEqualTo(401);
        assertThat(chat("tg_wrong", request("solo", "hi")).statusCode()).isEqualTo(401);
        groq.verify(0, postRequestedFor(urlEqualTo(GROQ_PATH)));
    }

    @Test
    void revokedKeyStopsWorkingImmediatelyEvenWhenCached() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(okJson(completion("hi", "stop"))));
        HttpResponse<String> created = send("POST", "/admin/keys", "test-admin", "{\"team\":\"search\"}");
        String key = field(created.body(), "key");
        String id = field(created.body(), "id");

        // The first request puts the key in the in-memory key cache.
        assertThat(chat(key, request("solo", "hi")).statusCode()).isEqualTo(200);
        assertThat(send("DELETE", "/admin/keys/" + id, "test-admin", null).statusCode()).isEqualTo(204);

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
}
