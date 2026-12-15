package dev.tollgate.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/**
 * Turns text into a vector of numbers with an OpenAI-compatible embeddings API (Ollama locally).
 * Texts with similar meaning get vectors pointing in similar directions.
 */
public class EmbeddingClient {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingClient.class);

    private final RestClient http;
    private final String model;
    private final String prefix;

    public EmbeddingClient(String baseUrl, String model, String prefix, Duration timeout) {
        // HTTP/1.1: the embedding service is local plain HTTP, where an HTTP/2 upgrade attempt only adds
        // a round trip and some servers reset the stream instead of declining.
        HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(timeout)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(timeout);
        this.http = RestClient.builder().requestFactory(factory).baseUrl(baseUrl).build();
        this.model = model;
        this.prefix = prefix == null ? "" : prefix;
    }

    /** Empty when the service is down or answers strangely. The cache then just skips this layer. */
    public Optional<float[]> embed(String text) {
        try {
            JsonNode answer = http.post()
                    .uri("/embeddings")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("model", model, "input", prefix + text))
                    .retrieve()
                    .body(JsonNode.class);
            JsonNode numbers = answer == null ? null : answer.path("data").path(0).path("embedding");
            if (numbers == null || !numbers.isArray() || numbers.isEmpty()) {
                log.warn("Embedding service gave no vector");
                return Optional.empty();
            }
            float[] vector = new float[numbers.size()];
            for (int i = 0; i < vector.length; i++) {
                vector[i] = (float) numbers.get(i).doubleValue();
            }
            return Optional.of(vector);
        } catch (RestClientException e) {
            // A timeout (while connecting or while reading the answer) is expected when the service is
            // busy and is counted in metrics; logging each one would flood the log exactly when the
            // system is under most load.
            if (isTimeout(e)) {
                log.debug("Embedding service timed out");
            } else {
                log.warn("Embedding service failed: {}", e.getMessage());
            }
            return Optional.empty();
        }
    }

    private static boolean isTimeout(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpTimeoutException || cause instanceof java.net.SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }
}
