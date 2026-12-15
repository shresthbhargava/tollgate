package dev.tollgate.limits;

import tools.jackson.databind.JsonNode;

import java.util.Optional;

/** Tokens used by one answer, as the provider reported them or as estimated. */
public record Usage(long promptTokens, long completionTokens, boolean estimated) {

    /** Reads the OpenAI "usage" object, or Groq's "x_groq.usage", from an answer or stream event. */
    public static Optional<Usage> from(JsonNode answer) {
        JsonNode usage = answer.get("usage");
        if (usage == null || !usage.isObject()) {
            JsonNode groq = answer.get("x_groq");
            usage = groq == null ? null : groq.get("usage");
        }
        if (usage == null || !usage.isObject()) {
            return Optional.empty();
        }
        JsonNode prompt = usage.get("prompt_tokens");
        JsonNode completion = usage.get("completion_tokens");
        if (prompt == null || !prompt.isNumber()) {
            return Optional.empty();
        }
        long completionTokens = completion != null && completion.isNumber() ? completion.longValue() : 0;
        return Optional.of(new Usage(prompt.longValue(), completionTokens, false));
    }

    /** When a provider reports nothing: about 4 characters per token, rounded up. */
    public static Usage estimate(long promptCharacters, long answerCharacters) {
        return new Usage((promptCharacters + 3) / 4, (answerCharacters + 3) / 4, true);
    }
}
