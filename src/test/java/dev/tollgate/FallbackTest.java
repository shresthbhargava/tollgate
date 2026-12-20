package dev.tollgate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;

/** The "fast" alias tries Groq first, then Gemini. */
class FallbackTest extends IntegrationTest {

    private String key;

    @BeforeEach
    void key() throws Exception {
        key = createKey("search");
        gemini.stubFor(post(GEMINI_PATH).willReturn(okJson(completion("from gemini", "stop"))));
    }

    @Test
    void fallsBackOnServerErrorAndUsesTheSecondProvidersModelName() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(serverError()));

        HttpResponse<String> response = chat(key, request("fast", "hi"));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("from gemini");
        assertThat(response.headers().firstValue("X-Tollgate-Provider")).contains("gemini");
        gemini.verify(postRequestedFor(urlEqualTo(GEMINI_PATH))
                .withHeader("Authorization", equalTo("Bearer gemini-key"))
                .withRequestBody(matchingJsonPath("$.model", equalTo("gemini-model"))));
    }

    @Test
    void fallsBackOnTimeout() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(okJson("{}").withFixedDelay(3000)));

        assertThat(chat(key, request("fast", "hi")).headers().firstValue("X-Tollgate-Provider")).contains("gemini");
    }

    @Test
    void fallsBackWhenOurKeyForAProviderIsRejected() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(forbidden()));

        assertThat(chat(key, request("fast", "hi")).headers().firstValue("X-Tollgate-Provider")).contains("gemini");
    }

    @Test
    void skipsAProviderWithNoKeyConfigured() throws Exception {
        HttpResponse<String> response = chat(key, request("keyless-first", "hi"));

        assertThat(response.headers().firstValue("X-Tollgate-Provider")).contains("gemini");
        groq.verify(0, postRequestedFor(urlEqualTo(GROQ_PATH)));
    }

    @Test
    void doesNotFallBackWhenTheClientsRequestIsBad() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(badRequest().withBody("{\"error\":{\"message\":\"bad\"}}")));

        HttpResponse<String> response = chat(key, request("fast", "hi"));

        assertThat(response.statusCode()).isEqualTo(400);
        gemini.verify(0, postRequestedFor(urlEqualTo(GEMINI_PATH)));
    }

    @Test
    void streamingFallsBackBeforeTheFirstByte() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(serviceUnavailable()));
        gemini.stubFor(post(GEMINI_PATH).willReturn(ok("data: [DONE]\n\n").withHeader("Content-Type", "text/event-stream")));

        HttpResponse<String> response = chat(key,
                "{\"model\":\"fast\",\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("data: [DONE]\n\n");
    }

    @Test
    void allProvidersFailingGivesBadGatewayWithoutDetails() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(serverError().withBody("groq internals")));
        gemini.stubFor(post(GEMINI_PATH).willReturn(serverError().withBody("gemini internals")));

        HttpResponse<String> response = chat(key, request("fast", "hi"));

        assertThat(response.statusCode()).isEqualTo(502);
        assertThat(response.body()).doesNotContain("internals");
    }

    @Test
    void allProvidersRateLimitedGivesTooManyRequestsWithTheShortestWait() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(aResponse().withStatus(429).withHeader("Retry-After", "20")));
        gemini.stubFor(post(GEMINI_PATH).willReturn(aResponse().withStatus(429).withHeader("Retry-After", "5")));

        HttpResponse<String> response = chat(key, request("fast", "hi"));

        assertThat(response.statusCode()).isEqualTo(429);
        assertThat(response.headers().firstValue("Retry-After")).contains("5");
    }

    @Test
    void circuitOpensAfterRepeatedFailuresAndSkipsTheProvider() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(serverError()));

        for (int i = 0; i < 5; i++) {
            assertThat(chat(key, request("fast", "hi")).statusCode()).isEqualTo(200);
        }

        // Test config opens the circuit after 3 calls with at least 50% failures.
        groq.verify(3, postRequestedFor(urlEqualTo(GROQ_PATH)));
        gemini.verify(5, postRequestedFor(urlEqualTo(GEMINI_PATH)));
    }

    @Test
    void rateLimitsDoNotOpenTheCircuit() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(aResponse().withStatus(429)));

        for (int i = 0; i < 5; i++) {
            chat(key, request("fast", "hi"));
        }

        // Busy is not broken: Groq is still tried every time.
        groq.verify(5, postRequestedFor(urlEqualTo(GROQ_PATH)));
    }

    @Test
    void answerSaysWhichProvidersFailedFirst() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(serverError()));

        HttpResponse<String> fromGemini = chat(key, request("fast", "hi"));
        assertThat(fromGemini.headers().firstValue("X-Tollgate-Failed-Providers")).contains("groq:failed");

        gemini.stubFor(post(GEMINI_PATH).willReturn(serverError()));
        HttpResponse<String> noAnswer = chat(key, request("fast", "hi"));
        assertThat(noAnswer.statusCode()).isEqualTo(502);
        assertThat(noAnswer.headers().firstValue("X-Tollgate-Failed-Providers")).contains("groq:failed,gemini:failed");
    }
}
