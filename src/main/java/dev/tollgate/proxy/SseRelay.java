package dev.tollgate.proxy;

import dev.tollgate.limits.Usage;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Passes a server-sent-events stream to the client one event at a time, while reading the token
 * usage the provider reports. Events are separated by a blank line; each "data:" line holds JSON.
 */
final class SseRelay {

    record Result(Optional<Usage> usage, long bytes) {
    }

    private final JsonMapper json;
    private final boolean hideUsageOnlyEvents;
    private Usage usage;
    private long bytes;

    /**
     * @param hideUsageOnlyEvents true when the gateway asked for usage itself: the extra event that
     *                            holds only usage (no choices) is then dropped, so the client gets
     *                            exactly the stream it asked for.
     */
    private SseRelay(JsonMapper json, boolean hideUsageOnlyEvents) {
        this.json = json;
        this.hideUsageOnlyEvents = hideUsageOnlyEvents;
    }

    static Result relay(InputStream in, OutputStream out, boolean hideUsageOnlyEvents, JsonMapper json)
            throws IOException {
        SseRelay relay = new SseRelay(json, hideUsageOnlyEvents);
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        List<String> event = new ArrayList<>();
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.isEmpty()) {
                relay.emit(event, out);
                event.clear();
            } else {
                event.add(line);
            }
        }
        relay.emit(event, out);
        return new Result(Optional.ofNullable(relay.usage), relay.bytes);
    }

    private void emit(List<String> lines, OutputStream out) throws IOException {
        if (lines.isEmpty()) {
            return;
        }
        if (inspect(lines) && hideUsageOnlyEvents) {
            return;
        }
        StringBuilder text = new StringBuilder();
        lines.forEach(l -> text.append(l).append('\n'));
        text.append('\n');
        byte[] encoded = text.toString().getBytes(StandardCharsets.UTF_8);
        bytes += encoded.length;
        out.write(encoded);
        // Flush each event so tokens reach the client as they arrive.
        out.flush();
    }

    /** Remembers any usage in the event. Returns true when the event holds only usage. */
    private boolean inspect(List<String> lines) {
        StringBuilder data = new StringBuilder();
        for (String line : lines) {
            if (line.startsWith("data:")) {
                data.append(line.substring(line.startsWith("data: ") ? 6 : 5));
            }
        }
        String payload = data.toString().strip();
        if (payload.isEmpty() || payload.equals("[DONE]")) {
            return false;
        }
        try {
            JsonNode event = json.readTree(payload);
            Optional<Usage> found = Usage.from(event);
            if (found.isEmpty()) {
                return false;
            }
            usage = found.get();
            JsonNode choices = event.get("choices");
            return choices != null && choices.isArray() && choices.isEmpty();
        } catch (JacksonException e) {
            return false;
        }
    }
}
