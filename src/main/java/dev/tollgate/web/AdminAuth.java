package dev.tollgate.web;

import dev.tollgate.TollgateProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Checks the admin secret for every admin endpoint. */
@Component
public class AdminAuth {

    private final String adminSecret;

    AdminAuth(TollgateProperties properties) {
        this.adminSecret = properties.adminSecret();
    }

    public void require(String authorization) {
        // With no secret configured, the admin API stays closed rather than open.
        boolean allowed = adminSecret != null && !adminSecret.isBlank()
                && BearerToken.from(authorization)
                // Constant-time comparison, so response timing does not reveal the secret.
                .map(token -> MessageDigest.isEqual(
                        token.getBytes(StandardCharsets.UTF_8),
                        adminSecret.getBytes(StandardCharsets.UTF_8)))
                .orElse(false);
        if (!allowed) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "authentication_error", "Invalid admin secret");
        }
    }
}
