package dev.tollgate.proxy;

import dev.tollgate.TollgateProperties.Target;
import dev.tollgate.cache.ChatCache;
import dev.tollgate.keys.ApiKeyService;
import dev.tollgate.keys.ApiKeyService.ApiKey;
import dev.tollgate.limits.Money;
import dev.tollgate.limits.PriceTable;
import dev.tollgate.limits.RateLimiter;
import dev.tollgate.limits.SpendControl;
import dev.tollgate.limits.Usage;
import dev.tollgate.routing.FallbackExecutor;
import dev.tollgate.routing.Router;
import dev.tollgate.usage.RequestLog;
import dev.tollgate.usage.UsageRecorder;
import dev.tollgate.web.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.BooleanNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * The OpenAI-compatible chat endpoint. In order: check the key, its rate limit, the cache, the
 * team's budget, then ask providers in turn and charge the team for the answer. Every request that
 * gets past the key check ends with one usage record, whether it succeeded or not.
 * Each request runs on its own virtual thread, so blocking while a provider thinks is cheap.
 */
@RestController
class ChatController {

    static final String CACHE_HEADER = "X-Tollgate-Cache";
    static final String COST_HEADER = "X-Tollgate-Cost-Usd";
    static final String SIMILARITY_HEADER = "X-Tollgate-Similarity";
    static final String GUARD_HEADER = "X-Tollgate-Guard";
    static final String FAILED_PROVIDERS_HEADER = "X-Tollgate-Failed-Providers";
    static final String REQUEST_ID_HEADER = "X-Tollgate-Request-Id";
    private static final int MAX_BODY_BYTES = 1024 * 1024;

    /** Where a request's body comes from. Read only after the rate limit, so a refused request costs little. */
    @FunctionalInterface
    interface Body {
        byte[] read() throws IOException;
    }

    /** What the controller needs to finish a request once a provider answers. */
    private record Call(ApiKey key, RequestLog log, ChatCache.Lookup lookup, boolean hideUsageEvents, int requestBytes) {
    }

    private final ApiKeyService keys;
    private final RateLimiter rateLimiter;
    private final Router router;
    private final FallbackExecutor fallback;
    private final ChatCache cache;
    private final SpendControl spend;
    private final PriceTable prices;
    private final UsageRecorder usage;
    private final JsonMapper json;

    ChatController(ApiKeyService keys, RateLimiter rateLimiter, Router router, FallbackExecutor fallback,
                   ChatCache cache, SpendControl spend, PriceTable prices, UsageRecorder usage, JsonMapper json) {
        this.keys = keys;
        this.rateLimiter = rateLimiter;
        this.router = router;
        this.fallback = fallback;
        this.cache = cache;
        this.spend = spend;
        this.prices = prices;
        this.usage = usage;
        this.json = json;
    }

    @PostMapping("/v1/chat/completions")
    void chat(HttpServletRequest request, HttpServletResponse response) throws IOException {
        ApiKey key = keys.require(request.getHeader(HttpHeaders.AUTHORIZATION));
        answer(key, key.team(), () -> readBody(request), request.getHeader(CACHE_HEADER), () -> { }, response);
    }

    /**
     * Answers one request and records it.
     *
     * @param memory       whose remembered answers may be used, and who this one is remembered for
     * @param cacheWish    the client's X-Tollgate-Cache header, or null
     * @param providerGate runs when memory has no answer, and may throw to stop before a provider is asked
     */
    void answer(ApiKey key, String memory, Body body, String cacheWish, Runnable providerGate,
                HttpServletResponse response) throws IOException {
        RequestLog log = new RequestLog(key);
        response.setHeader(REQUEST_ID_HEADER, log.id().toString());
        try {
            handle(key, memory, log, body, cacheWish, providerGate, response);
        } catch (ApiException e) {
            log.failed(e.status().value(), e.type());
            throw e;
        } catch (FallbackExecutor.RelayFailedException e) {
            log.failed(HttpStatus.BAD_GATEWAY.value(), "relay_failed");
            throw e;
        } catch (IOException | RuntimeException e) {
            log.failed(HttpStatus.INTERNAL_SERVER_ERROR.value(), "internal_error");
            throw e;
        } finally {
            usage.record(log);
        }
    }

    private void handle(ApiKey key, String memory, RequestLog log, Body source, String cacheWish,
                        Runnable providerGate, HttpServletResponse response) throws IOException {
        rateLimiter.check(key);
        byte[] raw = source.read();
        ObjectNode body = parse(raw);
        String model = body.get("model").asString();
        List<Target> targets = router.resolve(model);
        log.route(router.isAlias(model) ? model : "direct");

        ChatCache.Lookup lookup = cache.lookup(memory, body, cacheWish);
        log.cache(lookup.status().header());
        response.setHeader(CACHE_HEADER, lookup.status().header());
        explain(response, lookup);
        if (lookup.hit()) {
            writeCached(response, lookup.cachedAnswer());
            // After the answer is sent, so working it out doesn't delay the client.
            log.saved(wouldHaveCost(targets.getFirst(), lookup.cachedAnswer()));
            return;
        }

        // Only now: a cached answer costs nothing, so it's served even when the team is over budget.
        spend.requireWithinBudget(key.team());
        providerGate.run();

        ObjectNode outgoing = body;
        boolean hideUsageEvents = false;
        if (BooleanNode.TRUE.equals(body.get("stream")) && !clientAskedForStreamUsage(body)) {
            // Providers only count tokens in a stream when asked. Ask, and hide the extra event later.
            outgoing = body.deepCopy();
            ObjectNode options = outgoing.get("stream_options") instanceof ObjectNode existing
                    ? existing : outgoing.putObject("stream_options");
            options.put("include_usage", true);
            hideUsageEvents = true;
        }

        Call call = new Call(key, log, lookup, hideUsageEvents, raw.length);
        fallback.execute(targets, outgoing, (target, upstream) -> relay(target, upstream, response, call),
                (provider, reason) -> {
                    log.providerFailed(provider, reason);
                    // Set on each failure, so it is there even when no provider answers.
                    response.setHeader(FAILED_PROVIDERS_HEADER, log.failedProviders());
                });
    }

    /** Headers that say why the cache did or didn't reuse an earlier answer. */
    private static void explain(HttpServletResponse response, ChatCache.Lookup lookup) {
        if (lookup.similarity() != null) {
            response.setHeader(SIMILARITY_HEADER, String.format(Locale.ROOT, "%.3f", lookup.similarity()));
        }
        if (!lookup.refusedBy().isEmpty()) {
            response.setHeader(GUARD_HEADER, lookup.refusedBy().stream()
                    .map(check -> check.name().toLowerCase(Locale.ROOT)).collect(Collectors.joining(",")));
        }
    }

    /**
     * What a cached answer would have cost: its own token counts at the price of the route's first
     * provider, the one that would normally have answered. Unknown counts as no saving: the client
     * already has its answer, so this must never fail the request.
     */
    private long wouldHaveCost(Target target, String cachedAnswer) {
        try {
            return Usage.from(json.readTree(cachedAnswer)).map(used -> prices.costMicros(target, used)).orElse(0L);
        } catch (JacksonException | ArithmeticException e) {
            return 0;
        }
    }

    private void relay(Target target, ClientHttpResponse upstream, HttpServletResponse response, Call call)
            throws IOException {
        int status = upstream.getStatusCode().value();
        response.setStatus(status);
        response.setHeader("X-Tollgate-Provider", target.provider());
        response.setHeader("X-Tollgate-Model", target.model());
        String contentType = upstream.getHeaders().getFirst(HttpHeaders.CONTENT_TYPE);
        if (contentType != null) {
            response.setHeader(HttpHeaders.CONTENT_TYPE, contentType);
        }

        try (InputStream in = upstream.getBody()) {
            OutputStream out = response.getOutputStream();
            if (contentType != null && contentType.startsWith(MediaType.TEXT_EVENT_STREAM_VALUE)) {
                call.log().answered(target, status, true);
                SseRelay.Result result = SseRelay.relay(in, out, call.hideUsageEvents(), json);
                Usage used = result.usage().orElseGet(() -> Usage.estimate(call.requestBytes(), result.bytes()));
                long cost = prices.costMicros(target, used);
                call.log().charged(used, cost);
                spend.record(call.key().team(), cost);
                return;
            }

            // Not streamed: read the whole answer, so its cost can go in a header before it is sent.
            call.log().answered(target, status, false);
            byte[] answer = in.readAllBytes();
            long cost = 0;
            if (status >= 200 && status < 300) {
                Usage used = usageOf(answer, call);
                cost = prices.costMicros(target, used);
                call.log().charged(used, cost);
            }
            response.setHeader(COST_HEADER, Money.header(cost));
            response.setContentLength(answer.length);
            out.write(answer);
            response.flushBuffer();
            spend.record(call.key().team(), cost);
            cache.store(call.lookup(), status, answer);
        }
    }

    private Usage usageOf(byte[] answer, Call call) {
        try {
            return Usage.from(json.readTree(answer))
                    .orElseGet(() -> Usage.estimate(call.requestBytes(), answer.length));
        } catch (JacksonException e) {
            return Usage.estimate(call.requestBytes(), answer.length);
        }
    }

    private static boolean clientAskedForStreamUsage(ObjectNode body) {
        JsonNode options = body.get("stream_options");
        return options != null && BooleanNode.TRUE.equals(options.get("include_usage"));
    }

    private static void writeCached(HttpServletResponse response, String answer) throws IOException {
        byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
        response.setStatus(HttpStatus.OK.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader(COST_HEADER, Money.header(0));
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
        response.flushBuffer();
    }

    private static byte[] readBody(HttpServletRequest request) throws IOException {
        // Read one byte past the limit: enough to know it is too big without loading all of it.
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            throw new ApiException(HttpStatus.CONTENT_TOO_LARGE, "invalid_request_error", "Request body is over 1 MB");
        }
        return body;
    }

    private ObjectNode parse(byte[] body) {
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (JacksonException e) {
            throw ApiException.badRequest("Body is not valid JSON");
        }
        if (!(root instanceof ObjectNode object)) {
            throw ApiException.badRequest("Body must be a JSON object");
        }
        if (object.get("model") == null || !object.get("model").isString()) {
            throw ApiException.badRequest("'model' is required");
        }
        if (object.get("messages") == null || !object.get("messages").isArray() || object.get("messages").isEmpty()) {
            throw ApiException.badRequest("'messages' must be a non-empty list");
        }
        return object;
    }
}
