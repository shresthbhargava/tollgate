package dev.tollgate.cache;

import dev.tollgate.TollgateProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.BooleanNode;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * The two cache layers. Exact: the same request again. Semantic: a question with the same meaning,
 * allowed only if the safety guard finds no differing details. Any cache failure becomes a miss.
 */
@Service
public class ChatCache {

    public enum Status {
        /** The request must not be cached (streaming, randomness, tools, or turned off). */
        SKIP,
        MISS,
        /** A similar question was found, but the safety guard refused it. */
        GUARD,
        EXACT,
        SEMANTIC;

        public String header() {
            return name().toLowerCase();
        }
    }

    /**
     * What the lookup found, plus what's needed to store the answer afterwards.
     *
     * @param similarity how close the nearest earlier question was; null unless it passed the threshold
     * @param refusedBy  the guard checks that refused that question; empty if none did
     */
    public record Lookup(Status status, String cachedAnswer, String team, String exactKey,
                         String contextHash, String prompt, float[] embedding,
                         Double similarity, List<GuardCheck> refusedBy) {

        public boolean hit() {
            return status == Status.EXACT || status == Status.SEMANTIC;
        }

        public boolean storable() {
            return status == Status.MISS || status == Status.GUARD;
        }

        static Lookup skip() {
            return new Lookup(Status.SKIP, null, null, null, null, null, null, null, List.of());
        }

        static Lookup exact(String answer, String team, String exactKey) {
            return new Lookup(Status.EXACT, answer, team, exactKey, null, null, null, null, List.of());
        }

        /** A miss with no embedding, so the answer is stored for exact repeats only. */
        static Lookup missWithoutEmbedding(String team, String exactKey) {
            return new Lookup(Status.MISS, null, team, exactKey, null, null, null, null, List.of());
        }
    }

    private static final Logger log = LoggerFactory.getLogger(ChatCache.class);
    private static final List<String> TOOL_FIELDS = List.of("tools", "tool_choice", "functions", "function_call");

    private final TollgateProperties.Cache settings;
    private final RequestFingerprint fingerprint;
    private final ExactCache exact;
    private final SemanticCache semantic;
    private final EmbeddingClient embeddings;
    private final EmbeddingWarmup warmup;
    private final SafetyGuard guard;
    private final JsonMapper json;
    private final Timer embeddingTime;
    private final Timer searchTime;
    private final Semaphore embeddingSlots;
    private final Counter skippedBusy;
    private final Counter skippedUnavailable;

    ChatCache(TollgateProperties properties, RequestFingerprint fingerprint, ExactCache exact,
              SemanticCache semantic, EmbeddingClient embeddings, EmbeddingWarmup warmup, SafetyGuard guard,
              JsonMapper json, MeterRegistry registry) {
        this.settings = properties.cache();
        this.fingerprint = fingerprint;
        this.exact = exact;
        this.semantic = semantic;
        this.embeddings = embeddings;
        this.warmup = warmup;
        this.guard = guard;
        this.json = json;
        // The two costs a semantic lookup adds to every cache miss, measured on their own.
        this.embeddingTime = Timer.builder("tollgate.cache.embedding").publishPercentileHistogram().register(registry);
        this.searchTime = Timer.builder("tollgate.cache.semantic.search").publishPercentileHistogram().register(registry);
        this.embeddingSlots = new Semaphore(Math.max(1, properties.embedding().maxConcurrent()));
        this.skippedBusy = Counter.builder("tollgate.cache.semantic.skipped").tag("reason", "busy").register(registry);
        this.skippedUnavailable = Counter.builder("tollgate.cache.semantic.skipped").tag("reason", "unavailable")
                .register(registry);
    }

    public Lookup lookup(String team, ObjectNode body, String cacheHeader) {
        if (!settings.enabled() || !cacheable(body, cacheHeader)) {
            return Lookup.skip();
        }

        String exactKey = fingerprint.exactKey(team, body);
        Optional<String> exactAnswer = safely(() -> exact.get(exactKey), Optional.empty());
        if (exactAnswer.isPresent()) {
            return Lookup.exact(exactAnswer.get(), team, exactKey);
        }
        if ("exact".equalsIgnoreCase(cacheHeader)) {
            // The client wants exact matches only: for tasks where a near-match can be wrong, such as
            // classification (measured on CivicOS). No embedding is made, so nothing semantic is stored.
            return Lookup.missWithoutEmbedding(team, exactKey);
        }

        Optional<String> prompt = RequestFingerprint.lastUserMessage(body);
        Optional<float[]> embedding = prompt.flatMap(this::embedWithinBudget)
                .filter(vector -> vector.length == SemanticCache.DIMENSIONS);
        if (prompt.isEmpty() || embedding.isEmpty()) {
            return Lookup.missWithoutEmbedding(team, exactKey);
        }

        String context = fingerprint.contextHash(body);
        Optional<SemanticCache.Candidate> candidate = safely(
                () -> searchTime.record(() -> semantic.nearest(team, context, embedding.get())),
                Optional.<SemanticCache.Candidate>empty())
                .filter(c -> c.similarity() >= settings.threshold());
        if (candidate.isEmpty()) {
            return new Lookup(Status.MISS, null, team, exactKey, context, prompt.get(), embedding.get(),
                    null, List.of());
        }

        List<GuardCheck> differences = guard.differences(prompt.get(), candidate.get().prompt());
        if (differences.isEmpty()) {
            return new Lookup(Status.SEMANTIC, candidate.get().response(), team, exactKey, context,
                    prompt.get(), embedding.get(), candidate.get().similarity(), List.of());
        }
        // Questions aren't logged: they may hold personal data.
        log.info("Safety guard refused a match (similarity {}): {}",
                String.format("%.3f", candidate.get().similarity()), differences);
        return new Lookup(Status.GUARD, null, team, exactKey, context, prompt.get(), embedding.get(),
                candidate.get().similarity(), differences);
    }

    /**
     * The semantic lookup must never cost more than a cache hit could save. Measured under load:
     * once the embedding service fell behind, every cache miss waited for it, and the gateway got
     * 5 to 17 times slower. So the lookup is skipped (the request just goes to a provider) when too
     * many embeddings are already in flight, or when this one takes longer than its time budget.
     */
    private Optional<float[]> embedWithinBudget(String text) {
        if (!embeddingSlots.tryAcquire()) {
            skippedBusy.increment();
            return Optional.empty();
        }
        try {
            long start = System.nanoTime();
            Optional<float[]> vector = embeddings.embed(text);
            embeddingTime.record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
            if (vector.isEmpty()) {
                skippedUnavailable.increment();
                // The model may have been unloaded. This question goes without, the next ones won't.
                warmup.loadInBackground();
            }
            return vector;
        } finally {
            embeddingSlots.release();
        }
    }

    /** Stores a complete answer from a provider. Cut-off or failed answers are never stored. */
    public void store(Lookup lookup, int status, byte[] answer) {
        if (!lookup.storable() || status != 200) {
            return;
        }
        String text = new String(answer, StandardCharsets.UTF_8);
        if (!complete(text)) {
            return;
        }
        safely(() -> {
            exact.put(lookup.exactKey(), text);
            return null;
        }, null);
        if (lookup.embedding() != null) {
            safely(() -> {
                semantic.store(lookup.team(), lookup.contextHash(), lookup.prompt(), lookup.embedding(), text);
                return null;
            }, null);
        }
    }

    /** Only deterministic, plain requests are cached. */
    static boolean cacheable(ObjectNode body, String cacheHeader) {
        if ("off".equalsIgnoreCase(cacheHeader) || BooleanNode.TRUE.equals(body.get("stream"))) {
            return false;
        }
        JsonNode temperature = body.get("temperature");
        if (temperature != null && !temperature.isNull()
                && !(temperature.isNumber() && temperature.doubleValue() == 0.0)) {
            return false;
        }
        JsonNode n = body.get("n");
        if (n != null && !n.isNull() && !(n.isNumber() && n.doubleValue() == 1.0)) {
            return false;
        }
        return TOOL_FIELDS.stream().noneMatch(body::has);
    }

    /** Every choice must have finished normally ("stop"), not been cut off. */
    private boolean complete(String answer) {
        try {
            JsonNode choices = json.readTree(answer).path("choices");
            if (!choices.isArray() || choices.isEmpty()) {
                return false;
            }
            for (int i = 0; i < choices.size(); i++) {
                JsonNode reason = choices.get(i).get("finish_reason");
                if (reason == null || !reason.isString() || !"stop".equals(reason.asString())) {
                    return false;
                }
            }
            return true;
        } catch (JacksonException e) {
            return false;
        }
    }

    private <T> T safely(Supplier<T> action, T fallback) {
        try {
            return action.get();
        } catch (DataAccessException e) {
            log.warn("Cache unavailable, continuing without it: {}", e.getMessage());
            return fallback;
        }
    }
}
