package dev.tollgate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;

/** One provider behind the "solo" alias: forwarding, streaming and error handling. */
class ProxyTest extends IntegrationTest {

    private String key;

    @BeforeEach
    void key() throws Exception {
        key = createKey("search");
    }

    @Test
    void forwardsWithProviderKeyAndProviderModelName() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(okJson("{\"id\":\"answer-1\"}")));

        HttpResponse<String> response = chat(key, request("solo", "hi"));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("{\"id\":\"answer-1\"}");
        assertThat(response.headers().firstValue("X-Tollgate-Provider")).contains("groq");
        assertThat(response.headers().firstValue("X-Tollgate-Model")).contains("groq-model");
        groq.verify(postRequestedFor(urlEqualTo(GROQ_PATH))
                .withHeader("Authorization", equalTo("Bearer groq-key"))
                .withRequestBody(equalToJson(request("groq-model", "hi"))));
    }

    @Test
    void sendsProviderSlashModelStraightToThatProvider() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(okJson("{}")));

        assertThat(chat(key, request("groq/openai/some-model", "hi")).statusCode()).isEqualTo(200);

        groq.verify(postRequestedFor(urlEqualTo(GROQ_PATH))
                .withRequestBody(matchingJsonPath("$.model", equalTo("openai/some-model"))));
    }

    @Test
    void rejectsUnknownModel() throws Exception {
        HttpResponse<String> response = chat(key, request("gpt-unknown", "hi"));

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("fast");
        groq.verify(0, postRequestedFor(urlEqualTo(GROQ_PATH)));
    }

    @Test
    void passesStreamingResponseThrough() throws Exception {
        String events = "data: {\"n\":1}\n\ndata: [DONE]\n\n";
        groq.stubFor(post(GROQ_PATH).willReturn(ok(events).withHeader("Content-Type", "text/event-stream")));

        HttpResponse<String> response = chat(key,
                "{\"model\":\"solo\",\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type").orElse("")).startsWith("text/event-stream");
        assertThat(response.body()).isEqualTo(events);
    }

    @Test
    void hidesProviderAuthFailureAsBadGateway() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(unauthorized().withBody("secret provider detail")));

        HttpResponse<String> response = chat(key, request("solo", "hi"));

        assertThat(response.statusCode()).isEqualTo(502);
        assertThat(response.body()).doesNotContain("secret provider detail");
    }

    @Test
    void passesRateLimitThroughWithRetryAfter() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(aResponse().withStatus(429).withHeader("Retry-After", "7")));

        HttpResponse<String> response = chat(key, request("solo", "hi"));

        assertThat(response.statusCode()).isEqualTo(429);
        assertThat(response.headers().firstValue("Retry-After")).contains("7");
    }

    @Test
    void timesOutOnSlowProvider() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(okJson("{}").withFixedDelay(3000)));

        assertThat(chat(key, request("solo", "hi")).statusCode()).isEqualTo(504);
    }

    @Test
    void rejectsBadBodiesWithoutCallingProvider() throws Exception {
        for (String bad : new String[]{"not json", "[]", "{\"messages\":[{}]}", "{\"model\":\"solo\"}",
                "{\"model\":\"solo\",\"messages\":[]}"}) {
            assertThat(chat(key, bad).statusCode()).as(bad).isEqualTo(400);
        }
        assertThat(chat(key, "x".repeat(1_048_577)).statusCode()).isEqualTo(413);
        groq.verify(0, postRequestedFor(urlEqualTo(GROQ_PATH)));
    }
}
