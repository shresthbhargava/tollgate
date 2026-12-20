package dev.tollgate.web;

import dev.tollgate.TollgateProperties;
import dev.tollgate.util.WindowCounter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;

/** Checks the admin secret for every admin endpoint. */
@Component
public class AdminAuth {

    private static final Logger log = LoggerFactory.getLogger(AdminAuth.class);
    private static final int MAX_WRONG = 10;
    private static final Duration LOCKED_FOR = Duration.ofMinutes(15);
    private static final int MIN_PUBLIC_SECRET_LENGTH = 24;

    private final String adminSecret;
    private final Visitors visitors;
    private final WindowCounter counter;
    private final ClientAddress client;

    AdminAuth(TollgateProperties properties, Visitors visitors, WindowCounter counter, ClientAddress client) {
        this.adminSecret = properties.adminSecret();
        this.visitors = visitors;
        this.counter = counter;
        this.client = client;
        requireStrongSecretInPublic(visitors.welcome(), adminSecret);
    }

    /** Demo mode means strangers can reach the sign-in screen, so a short secret is refused at startup. */
    static void requireStrongSecretInPublic(boolean demo, String secret) {
        if (demo && StringUtils.hasText(secret) && secret.length() < MIN_PUBLIC_SECRET_LENGTH) {
            throw new IllegalStateException("ADMIN_SECRET must have at least " + MIN_PUBLIC_SECRET_LENGTH
                    + " characters when DEMO_MODE is on");
        }
    }

    public void require(String authorization) {
        String token = BearerToken.from(authorization).filter(StringUtils::hasText).orElseThrow(AdminAuth::refused);
        String wrongTries = "tg:admin:wrong:" + client.current();
        // Before comparing, so a locked-out guesser never learns that a guess was right.
        refuseIfLocked(wrongTries);
        // With no secret configured, the admin API stays closed rather than open.
        boolean allowed = StringUtils.hasText(adminSecret)
                // Constant-time comparison, so response timing does not reveal the secret.
                && MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                adminSecret.getBytes(StandardCharsets.UTF_8));
        if (!allowed) {
            countWrong(wrongTries);
            throw refused();
        }
    }

    /**
     * The team whose numbers the caller may see: the one they asked for (null for all) with the admin
     * secret, always the demo team for a visitor in demo mode, otherwise a 401.
     */
    public String visibleTeam(String authorization, String asked) {
        if (authorization == null && visitors.welcome()) {
            visitors.countLook();
            return Visitors.TEAM;
        }
        require(authorization);
        return asked;
    }

    private void refuseIfLocked(String wrongTries) {
        WindowCounter.Count wrong;
        try {
            wrong = counter.current(wrongTries);
        } catch (DataAccessException e) {
            // The owner must still get in when Redis is down. The secret itself is the real protection.
            log.warn("Can't count wrong admin secrets: {}", e.getMessage());
            return;
        }
        if (wrong.soFar() >= MAX_WRONG) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "rate_limit_error",
                    "Too many wrong admin secrets. Try again in " + Visitors.minutes(wrong.secondsLeft()) + ".")
                    .header(HttpHeaders.RETRY_AFTER, String.valueOf(wrong.secondsLeft()));
        }
    }

    private void countWrong(String wrongTries) {
        try {
            if (counter.add(wrongTries, LOCKED_FOR).soFar() == MAX_WRONG) {
                log.warn("{} wrong admin secrets from {}, refusing more for {} minutes", MAX_WRONG,
                        client.current(), LOCKED_FOR.toMinutes());
            }
        } catch (DataAccessException e) {
            log.warn("Can't count wrong admin secrets: {}", e.getMessage());
        }
    }

    private static ApiException refused() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "authentication_error", "Invalid admin secret");
    }
}
