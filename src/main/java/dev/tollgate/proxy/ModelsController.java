package dev.tollgate.proxy;

import com.fasterxml.jackson.annotation.JsonProperty;
import dev.tollgate.keys.ApiKeyService;
import dev.tollgate.routing.Router;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** The models a client can ask for, in OpenAI's format. Many chat apps call this first to fill their model menu. */
@RestController
class ModelsController {

    /** @param created required by OpenAI's format; an alias has no creation date, so it is 0 */
    record Model(String id, String object, long created, @JsonProperty("owned_by") String ownedBy) {
    }

    record Models(String object, List<Model> data) {
    }

    private final ApiKeyService keys;
    private final Router router;

    ModelsController(ApiKeyService keys, Router router) {
        this.keys = keys;
        this.router = router;
    }

    @GetMapping("/v1/models")
    Models list(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        keys.require(authorization);
        return new Models("list", router.aliases().stream()
                .map(alias -> new Model(alias, "model", 0, "tollgate")).toList());
    }
}
