package dev.tollgate.cache;

import dev.tollgate.util.Hashing;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/** Turns a chat request into stable cache keys. */
public final class RequestFingerprint {

    /** Fields that don't change the answer. */
    private static final Set<String> IGNORED = Set.of("user", "stream", "stream_options", "metadata", "store");

    private final JsonMapper json;

    public RequestFingerprint(JsonMapper json) {
        this.json = json;
    }

    /** Same team and same request (ignoring field order) give the same key. */
    public String exactKey(String team, ObjectNode body) {
        return "tg:exact:" + Hashing.sha256Hex(team + "\n" + canonical(stripped(body)));
    }

    /**
     * Everything except the last message: model, system prompt, earlier turns and settings.
     * A semantic match is only allowed between requests with the same context.
     */
    public String contextHash(ObjectNode body) {
        ObjectNode context = stripped(body);
        if (context.get("messages") instanceof ArrayNode messages && !messages.isEmpty()) {
            messages.remove(messages.size() - 1);
        }
        return Hashing.sha256Hex(canonical(context));
    }

    /** The text of the last message when it is from the user and is only text. */
    public static Optional<String> lastUserMessage(ObjectNode body) {
        JsonNode messages = body.get("messages");
        if (messages == null || !messages.isArray() || messages.isEmpty()) {
            return Optional.empty();
        }
        JsonNode last = messages.get(messages.size() - 1);
        JsonNode role = last.get("role");
        if (role == null || !role.isString() || !"user".equals(role.asString())) {
            return Optional.empty();
        }

        JsonNode content = last.get("content");
        if (content != null && content.isString()) {
            return Optional.of(content.asString()).filter(text -> !text.isBlank());
        }
        if (content == null || !content.isArray()) {
            return Optional.empty();
        }
        List<String> texts = new ArrayList<>();
        for (int i = 0; i < content.size(); i++) {
            JsonNode type = content.get(i).get("type");
            JsonNode text = content.get(i).get("text");
            // An image or other non-text part can't be compared safely, so the message isn't used.
            if (type == null || !type.isString() || !"text".equals(type.asString()) || text == null || !text.isString()) {
                return Optional.empty();
            }
            texts.add(text.asString());
        }
        return texts.isEmpty() ? Optional.empty() : Optional.of(String.join("\n", texts));
    }

    private ObjectNode stripped(ObjectNode body) {
        ObjectNode copy = body.deepCopy();
        IGNORED.forEach(copy::remove);
        return copy;
    }

    /** JSON with every object's keys sorted, so field order doesn't change the hash. */
    private String canonical(JsonNode node) {
        return json.writeValueAsString(sorted(json.treeToValue(node, Object.class)));
    }

    private static Object sorted(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> ordered = new TreeMap<>();
            map.forEach((k, v) -> ordered.put(String.valueOf(k), sorted(v)));
            return ordered;
        }
        if (value instanceof List<?> list) {
            List<Object> items = new ArrayList<>(list.size());
            list.forEach(item -> items.add(sorted(item)));
            return items;
        }
        return value;
    }
}
