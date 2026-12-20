package dev.tollgate.web;

import dev.tollgate.TollgateProperties;
import dev.tollgate.util.WindowCounter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;

/**
 * What people without a key may do in demo mode, and how often. Unlike the limits on team keys, these
 * fail closed: anyone can reach the demo, so it must not run while nothing is being counted.
 */
@Component
public class Visitors {

    /** Every visitor's questions belong to this team. It is also the only team they can look at. */
    public static final String TEAM = "demo";

    private static final Logger log = LoggerFactory.getLogger(Visitors.class);
    /** The overview refreshes six times a minute, so this leaves room for a few open tabs. */
    private static final int LOOKS_PER_MINUTE = 60;

    private final TollgateProperties.Demo demo;
    private final WindowCounter counter;
    private final ClientAddress client;

    Visitors(TollgateProperties properties, WindowCounter counter, ClientAddress client) {
        this.demo = properties.demo();
        this.counter = counter;
        this.client = client;
    }

    public boolean welcome() {
        return demo.enabled();
    }

    /** Counts one question from this visitor. */
    public void countQuestion() {
        WindowCounter.Count count = count("tg:demo:questions:" + client.current(), Duration.ofHours(1));
        if (count.soFar() > demo.questionsPerHour()) {
            throw tooMany("You can ask " + demo.questionsPerHour() + " questions an hour here. Try again in "
                    + minutes(count.secondsLeft()) + ".", count);
        }
    }

    /** Counts one question that memory couldn't answer, from any visitor, so the free quota lasts the day. */
    public void countProviderCall() {
        WindowCounter.Count count = count("tg:demo:calls:" + LocalDate.now(ZoneOffset.UTC), Duration.ofDays(1));
        if (count.soFar() > demo.providerCallsPerDay()) {
            throw new ApiException(HttpStatus.PAYMENT_REQUIRED, "insufficient_quota",
                    "The demo has used its free AI questions for today. Come back tomorrow.");
        }
    }

    /** Counts one look at the demo team's numbers. */
    void countLook() {
        WindowCounter.Count count = count("tg:demo:looks:" + client.current(), Duration.ofMinutes(1));
        if (count.soFar() > LOOKS_PER_MINUTE) {
            throw tooMany("Too many requests. Try again in a minute.", count);
        }
    }

    private WindowCounter.Count count(String key, Duration window) {
        try {
            return counter.add(key, window);
        } catch (DataAccessException e) {
            log.warn("Demo limits unavailable, refusing the visitor: {}", e.getMessage());
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "api_error",
                    "The demo is taking a short break. Try again in a few minutes.");
        }
    }

    private static ApiException tooMany(String message, WindowCounter.Count count) {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "rate_limit_error", message)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(count.secondsLeft()));
    }

    static String minutes(long seconds) {
        long minutes = Math.ceilDiv(seconds, 60);
        return minutes == 1 ? "a minute" : minutes + " minutes";
    }
}
