package dev.tollgate.keys;

import dev.tollgate.web.AdminAuth;
import dev.tollgate.web.ApiException;
import dev.tollgate.web.Visitors;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/admin/keys")
class AdminController {

    record CreateKeyRequest(String team, Integer rateLimitPerMinute) {
    }

    private final ApiKeyService keys;
    private final AdminAuth admin;

    AdminController(ApiKeyService keys, AdminAuth admin) {
        this.keys = keys;
        this.admin = admin;
    }

    @GetMapping
    List<ApiKeyService.ListedKey> list(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        admin.require(authorization);
        return keys.list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    ApiKeyService.CreatedKey create(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody CreateKeyRequest request) {
        admin.require(authorization);
        if (request.team() == null || request.team().isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_request_error", "'team' is required");
        }
        if (Visitors.TEAM.equals(request.team().strip())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_request_error",
                    "The team name '" + Visitors.TEAM + "' is reserved for the public demo. Choose another");
        }
        if (request.rateLimitPerMinute() != null && request.rateLimitPerMinute() < 1) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_request_error",
                    "'rateLimitPerMinute' must be at least 1");
        }
        return keys.create(request.team().strip(), request.rateLimitPerMinute());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revoke(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                @PathVariable UUID id) {
        admin.require(authorization);
        if (!keys.revoke(id)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "invalid_request_error", "No active key with that id");
        }
    }
}
