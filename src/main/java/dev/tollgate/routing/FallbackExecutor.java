package dev.tollgate.routing;

import dev.tollgate.TollgateProperties;
import dev.tollgate.TollgateProperties.Target;
import dev.tollgate.web.ApiException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Tries each provider in order until one gives a final answer.
 *
 * <p>The client's response is only touched once a provider has answered with a final status, so a
 * provider that fails up front (even for a streamed request) is skipped without the client noticing.
 */
@Component
public class FallbackExecutor {

    /** Receives the one provider response that is passed to the client. */
    public interface ResponseHandler {
        void handle(Target target, ClientHttpResponse upstream) throws IOException;
    }

    /** Told about each provider that was skipped or failed before one answered, for usage records. */
    public interface FailureListener {
        void failed(String provider, String reason);
    }

    /** Thrown when an answer was already being sent to the client and then broke. It can't be retried. */
    public static class RelayFailedException extends RuntimeException {
        RelayFailedException(IOException cause) {
            super(cause);
        }
    }

    private enum Kind { RATE_LIMITED, TIMEOUT, FAILED, SKIPPED }

    /** @param detail what went wrong, for the log: an HTTP status or the network error. */
    private record Failure(Kind kind, Long retryAfterSeconds, String detail) {
    }

    private static final class ProviderFailedException extends RuntimeException {
        ProviderFailedException(String message) {
            super(message, null, false, false);
        }
    }

    /**
     * 401/403: our key for that provider is bad. 404: the model was removed. 408 and 429: busy.
     * Other 4xx statuses mean the client's own request is wrong, so another provider won't help.
     */
    private static final Set<Integer> RETRYABLE_CLIENT_ERRORS = Set.of(401, 403, 404, 408, 429);

    private static final Logger log = LoggerFactory.getLogger(FallbackExecutor.class);

    private final RestClient http;
    private final Map<String, TollgateProperties.Provider> providers;
    private final CircuitBreakerRegistry breakers;
    private final JsonMapper json;

    FallbackExecutor(RestClient providerClient, TollgateProperties properties,
                     CircuitBreakerRegistry breakers, JsonMapper json) {
        this.http = providerClient;
        this.providers = properties.providers();
        this.breakers = breakers;
        this.json = json;
    }

    public void execute(List<Target> targets, ObjectNode body, ResponseHandler handler, FailureListener listener) {
        List<Failure> failures = new ArrayList<>();
        for (Target target : targets) {
            if (!StringUtils.hasText(providers.get(target.provider()).apiKey())) {
                // A provider with no key can only fail, and some answer a missing key with a 400
                // that would wrongly look like the client's mistake. Local providers use a dummy key.
                log.debug("Skipping {}: no API key configured", target.provider());
                failures.add(new Failure(Kind.SKIPPED, null, null));
                listener.failed(target.provider(), "no_key");
                continue;
            }
            CircuitBreaker breaker = breakers.circuitBreaker(target.provider());
            if (!breaker.tryAcquirePermission()) {
                log.info("Skipping {}: its circuit is open", target.provider());
                failures.add(new Failure(Kind.SKIPPED, null, null));
                listener.failed(target.provider(), "circuit_open");
                continue;
            }

            long start = System.nanoTime();
            Optional<Failure> failure;
            try {
                failure = attempt(target, body, breaker, start, handler);
            } catch (ResourceAccessException e) {
                failure = Optional.of(new Failure(isTimeout(e) ? Kind.TIMEOUT : Kind.FAILED, null, rootMessage(e)));
            }
            if (failure.isEmpty()) {
                return;
            }

            if (failure.get().kind() == Kind.RATE_LIMITED) {
                // Busy is not broken: a rate limit doesn't count against the circuit.
                breaker.releasePermission();
            } else {
                breaker.onError(System.nanoTime() - start, TimeUnit.NANOSECONDS,
                        new ProviderFailedException(target.provider() + " " + failure.get().kind()));
            }
            log.warn("Provider {} failed ({}: {})", target.provider(), failure.get().kind(), failure.get().detail());
            failures.add(failure.get());
            listener.failed(target.provider(), failure.get().kind().name().toLowerCase(Locale.ROOT));
        }
        throw allFailed(failures);
    }

    private Optional<Failure> attempt(Target target, ObjectNode body, CircuitBreaker breaker, long start,
                                      ResponseHandler handler) {
        TollgateProperties.Provider provider = providers.get(target.provider());
        ObjectNode request = body.deepCopy();
        request.put("model", target.model());

        return http.post()
                .uri(provider.baseUrl() + "/chat/completions")
                .headers(headers -> headers.setBearerAuth(provider.apiKey()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(json.writeValueAsBytes(request))
                .exchange((sent, upstream) -> {
                    int status = upstream.getStatusCode().value();
                    if (!isFinal(status)) {
                        return Optional.of(new Failure(status == 429 ? Kind.RATE_LIMITED : Kind.FAILED,
                                retryAfterSeconds(upstream), "HTTP " + status));
                    }
                    breaker.onSuccess(System.nanoTime() - start, TimeUnit.NANOSECONDS);
                    try {
                        handler.handle(target, upstream);
                    } catch (IOException e) {
                        throw new RelayFailedException(e);
                    }
                    return Optional.<Failure>empty();
                });
    }

    /** The innermost cause's type and message, e.g. "UnknownHostException: api.groq.com". */
    private static String rootMessage(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName() + (root.getMessage() == null ? "" : ": " + root.getMessage());
    }

    private static boolean isFinal(int status) {
        boolean success = status >= 200 && status < 300;
        boolean clientsFault = status >= 400 && status < 500 && !RETRYABLE_CLIENT_ERRORS.contains(status);
        return success || clientsFault;
    }

    private static ApiException allFailed(List<Failure> failures) {
        if (!failures.isEmpty() && failures.stream().allMatch(f -> f.kind() == Kind.RATE_LIMITED)) {
            ApiException limited = new ApiException(HttpStatus.TOO_MANY_REQUESTS, "rate_limit_error",
                    "Every provider is rate-limiting. Try again later.");
            failures.stream().map(Failure::retryAfterSeconds).filter(Objects::nonNull)
                    .min(Comparator.naturalOrder())
                    .ifPresent(seconds -> limited.header(HttpHeaders.RETRY_AFTER, seconds.toString()));
            return limited;
        }
        if (!failures.isEmpty() && failures.stream().allMatch(f -> f.kind() == Kind.TIMEOUT)) {
            return new ApiException(HttpStatus.GATEWAY_TIMEOUT, "provider_error", "The provider took too long");
        }
        return new ApiException(HttpStatus.BAD_GATEWAY, "provider_error", "No provider could answer");
    }

    private static Long retryAfterSeconds(ClientHttpResponse upstream) {
        String value = upstream.getHeaders().getFirst(HttpHeaders.RETRY_AFTER);
        return value != null && value.strip().matches("\\d{1,9}") ? Long.valueOf(value.strip()) : null;
    }

    private static boolean isTimeout(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpTimeoutException) {
                return true;
            }
        }
        return false;
    }
}
