package dev.tollgate.routing;

import dev.tollgate.TollgateProperties;
import dev.tollgate.TollgateProperties.Target;
import dev.tollgate.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeSet;

/** Turns the model name a client asked for into the list of providers to try, in order. */
@Component
public class Router {

    private final Map<String, List<Target>> aliases;
    private final Map<String, TollgateProperties.Provider> providers;

    public Router(TollgateProperties properties) {
        this.aliases = properties.aliases() == null ? Map.of() : properties.aliases();
        this.providers = properties.providers() == null ? Map.of() : properties.providers();
        // Fail at startup, not on the first request, if config points at a provider that doesn't exist.
        aliases.forEach((alias, targets) -> targets.forEach(target -> {
            if (!providers.containsKey(target.provider())) {
                throw new IllegalStateException(
                        "Alias '" + alias + "' uses unknown provider '" + target.provider() + "'");
            }
        }));
    }

    /** The names clients can ask for, in alphabetical order. */
    public SortedSet<String> aliases() {
        return new TreeSet<>(aliases.keySet());
    }

    public boolean isAlias(String model) {
        return aliases.containsKey(model);
    }

    /**
     * An alias ("fast") gives its configured list. "provider/model" ("groq/llama-x") gives that one
     * provider, with no fallback. The model part may itself contain slashes.
     */
    public List<Target> resolve(String model) {
        List<Target> targets = aliases.get(model);
        if (targets != null && !targets.isEmpty()) {
            return targets;
        }
        int slash = model.indexOf('/');
        if (slash > 0 && slash < model.length() - 1 && providers.containsKey(model.substring(0, slash))) {
            return List.of(new Target(model.substring(0, slash), model.substring(slash + 1)));
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_request_error",
                "Unknown model '" + model + "'. Use an alias " + new TreeSet<>(aliases.keySet())
                        + " or provider/model with a provider from " + new TreeSet<>(providers.keySet()));
    }
}
