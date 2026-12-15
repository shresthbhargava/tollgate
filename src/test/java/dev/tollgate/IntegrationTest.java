package dev.tollgate;

import com.github.tomakehurst.wiremock.WireMockServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.ConfluentKafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Starts the real app once for all test classes, with a real PostgreSQL and Redis,
 * Kafka, and fake Groq, Gemini and Ollama servers. State is cleared before every test.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class IntegrationTest {

    protected static final String CHAT = "/v1/chat/completions";
    protected static final String GROQ_PATH = "/v1/chat/completions";
    protected static final String GEMINI_PATH = "/v1beta/openai/chat/completions";
    protected static final String EMBEDDINGS_PATH = "/v1/embeddings";
    protected static final int DIMENSIONS = 768;

    static final PostgreSQLContainer postgres = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"));
    static final GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    static final ConfluentKafkaContainer kafka = new ConfluentKafkaContainer("confluentinc/cp-kafka:7.5.0");
    /** Metrics are served on their own port, as in production. */
    protected static final int MANAGEMENT_PORT = freePort();
    protected static final WireMockServer groq = new WireMockServer(options().dynamicPort());
    protected static final WireMockServer gemini = new WireMockServer(options().dynamicPort());
    protected static final WireMockServer ollama = new WireMockServer(options().dynamicPort());

    static {
        postgres.start();
        redis.start();
        kafka.start();
        groq.start();
        gemini.start();
        ollama.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
        registry.add("management.server.port", () -> MANAGEMENT_PORT);

        registry.add("tollgate.admin-secret", () -> "test-admin");
        registry.add("tollgate.read-timeout", () -> "1s");
        registry.add("tollgate.providers.groq.base-url", () -> groq.baseUrl() + "/v1");
        registry.add("tollgate.providers.groq.api-key", () -> "groq-key");
        registry.add("tollgate.providers.gemini.base-url", () -> gemini.baseUrl() + "/v1beta/openai");
        registry.add("tollgate.providers.gemini.api-key", () -> "gemini-key");

        registry.add("tollgate.aliases.fast[0].provider", () -> "groq");
        registry.add("tollgate.aliases.fast[0].model", () -> "groq-model");
        registry.add("tollgate.aliases.fast[1].provider", () -> "gemini");
        registry.add("tollgate.aliases.fast[1].model", () -> "gemini-model");
        registry.add("tollgate.providers.keyless.base-url", () -> groq.baseUrl() + "/v1");
        registry.add("tollgate.providers.keyless.api-key", () -> "");
        registry.add("tollgate.aliases.keyless-first[0].provider", () -> "keyless");
        registry.add("tollgate.aliases.keyless-first[0].model", () -> "groq-model");
        registry.add("tollgate.aliases.keyless-first[1].provider", () -> "gemini");
        registry.add("tollgate.aliases.keyless-first[1].model", () -> "gemini-model");
        registry.add("tollgate.aliases.solo[0].provider", () -> "groq");
        registry.add("tollgate.aliases.solo[0].model", () -> "groq-model");

        registry.add("tollgate.breaker.minimum-calls", () -> "3");
        registry.add("tollgate.breaker.open-for", () -> "1h");
        registry.add("tollgate.embedding.base-url", () -> ollama.baseUrl() + "/v1");
        registry.add("tollgate.embedding.lookup-timeout", () -> "1s");
        registry.add("tollgate.embedding.max-concurrent", () -> "2");

        // High default so tests of other features never hit the rate limit by accident.
        registry.add("tollgate.limits.default-rate-limit-per-minute", () -> "10000");
        // Dollars per million tokens. completion() reports 5 prompt + 3 answer tokens: 5×1 + 3×2 = 11 millionths.
        registry.add("tollgate.prices[groq/groq-model].input", () -> "1");
        registry.add("tollgate.prices[groq/groq-model].output", () -> "2");
        registry.add("tollgate.prices.default.input", () -> "10");
        registry.add("tollgate.prices.default.output", () -> "10");
    }

    @LocalServerPort
    protected int port;

    @Autowired
    protected JdbcClient jdbc;

    @Autowired
    StringRedisTemplate redisTemplate;

    @Autowired
    CircuitBreakerRegistry breakers;

    private final HttpClient http = HttpClient.newHttpClient();
    private String testRun;

    @BeforeEach
    void resetState() {
        testRun = UUID.randomUUID().toString().substring(0, 8);
        groq.resetAll();
        gemini.resetAll();
        ollama.resetAll();
        breakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        redisTemplate.execute(connection -> {
            connection.serverCommands().flushAll();
            return null;
        }, true);
        jdbc.sql("truncate semantic_cache").update();
        jdbc.sql("truncate team_budgets").update();
    }

    /**
     * A team name used by this test only. Usage events are written in the background, so one test's
     * events can still arrive while the next test runs; a fresh name keeps them apart.
     */
    protected String team(String name) {
        return name + "-" + testRun;
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    protected String createKey(String team) throws Exception {
        return createKeyFrom("{\"team\":\"" + team + "\"}");
    }

    protected String createKey(String team, int rateLimitPerMinute) throws Exception {
        return createKeyFrom("{\"team\":\"" + team + "\",\"rateLimitPerMinute\":" + rateLimitPerMinute + "}");
    }

    private String createKeyFrom(String json) throws Exception {
        HttpResponse<String> response = send("POST", "/admin/keys", "test-admin", json);
        assertThat(response.statusCode()).isEqualTo(201);
        return field(response.body(), "key");
    }

    /** A chat request with the cache turned off, so tests of routing are not affected by caching. */
    protected HttpResponse<String> chat(String key, String body) throws Exception {
        return send("POST", CHAT, key, body, "X-Tollgate-Cache", "off");
    }

    /** A chat request that may use the cache. */
    protected HttpResponse<String> chatWithCache(String key, String body) throws Exception {
        return send("POST", CHAT, key, body);
    }

    protected HttpResponse<String> send(String method, String path, String bearer, String body, String... headers)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .method(method, body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    protected static String request(String model, String userMessage) {
        return "{\"model\":\"" + model + "\",\"messages\":[{\"role\":\"user\",\"content\":\"" + userMessage + "\"}]}";
    }

    /** A realistic OpenAI-format answer. */
    protected static String completion(String content, String finishReason) {
        return """
                {"id":"chatcmpl-1","object":"chat.completion","created":1765238400,"model":"groq-model",
                 "choices":[{"index":0,"message":{"role":"assistant","content":"%s"},"finish_reason":"%s"}],
                 "usage":{"prompt_tokens":5,"completion_tokens":3,"total_tokens":8}}"""
                .formatted(content, finishReason);
    }

    /**
     * An Ollama embeddings answer. The vector points mostly along one axis ("topic"), tilted
     * slightly toward a second axis, so tests can choose how similar two questions look.
     */
    protected static String embedding(int topic, double tilt) {
        double[] vector = new double[DIMENSIONS];
        vector[topic] = 1.0;
        vector[(topic + 1) % DIMENSIONS] = tilt;
        StringBuilder numbers = new StringBuilder();
        for (int i = 0; i < DIMENSIONS; i++) {
            numbers.append(i == 0 ? "" : ",").append(String.format(Locale.ROOT, "%.4f", vector[i]));
        }
        return "{\"object\":\"list\",\"data\":[{\"object\":\"embedding\",\"index\":0,\"embedding\":[" + numbers + "]}]}";
    }

    protected static String field(String json, String name) {
        Matcher matcher = Pattern.compile("\"" + name + "\":\"([^\"]+)\"").matcher(json);
        assertThat(matcher.find()).as(name + " in " + json).isTrue();
        return matcher.group(1);
    }
}
