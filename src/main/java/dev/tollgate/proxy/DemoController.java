package dev.tollgate.proxy;

import dev.tollgate.TollgateProperties;
import dev.tollgate.keys.ApiKeyService.ApiKey;
import dev.tollgate.web.ApiException;
import dev.tollgate.web.Visitors;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.UUID;

/**
 * The public playground. A visitor sends only a question. The rest of the request is written here, so
 * the demo can't be used as a free AI service with someone else's instructions or long answers.
 */
@RestController
class DemoController {

    /** What the console needs to know before anyone signs in. */
    record Demo(boolean enabled, int questionsPerHour, int maxQuestionLength) {
    }

    /** @param visit a random id the browser tab made. Questions with the same one share a memory */
    record Question(String question, Boolean useMemory, UUID visit) {
    }

    static final int MAX_QUESTION_LENGTH = 500;
    private static final String INSTRUCTIONS = "Answer in at most three short sentences of plain text.";
    /** Not a real key: it is in no list, can't be sent by anyone, and shares the default rate limit. */
    private static final ApiKey KEY = new ApiKey(new UUID(0, 0), Visitors.TEAM, null);

    private final TollgateProperties.Demo demo;
    private final Visitors visitors;
    private final ChatController chat;
    private final JsonMapper json;

    DemoController(TollgateProperties properties, Visitors visitors, ChatController chat, JsonMapper json) {
        this.demo = properties.demo();
        this.visitors = visitors;
        this.chat = chat;
        this.json = json;
    }

    @GetMapping("/demo")
    Demo demo() {
        return new Demo(visitors.welcome(), demo.questionsPerHour(), MAX_QUESTION_LENGTH);
    }

    @PostMapping("/demo/ask")
    void ask(@RequestBody Question asked, HttpServletResponse response) throws IOException {
        if (!visitors.welcome()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "invalid_request_error", "The demo is off");
        }
        if (!StringUtils.hasText(asked.question()) || asked.question().length() > MAX_QUESTION_LENGTH) {
            throw ApiException.badRequest("'question' must have 1 to " + MAX_QUESTION_LENGTH + " characters");
        }
        visitors.countQuestion();

        ObjectNode body = json.createObjectNode().put("model", demo.model()).put("max_tokens", demo.maxTokens());
        ArrayNode messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", INSTRUCTIONS);
        messages.addObject().put("role", "user").put("content", asked.question().strip());
        String cache = Boolean.FALSE.equals(asked.useMemory()) ? "off" : null;
        // Each visit remembers only its own questions. So nobody sees an answer a stranger's question
        // produced, and everyone can watch a question being new, then remembered, then refused.
        UUID visit = asked.visit() == null ? UUID.randomUUID() : asked.visit();
        chat.answer(KEY, Visitors.TEAM + "/" + visit, () -> json.writeValueAsBytes(body), cache, visitors::countProviderCall, response);
    }
}
