package dev.tollgate.cache;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;

class RequestFingerprintTest {

    private final JsonMapper json = JsonMapper.builder().build();
    private final RequestFingerprint fingerprint = new RequestFingerprint(json);

    private ObjectNode body(String text) {
        return (ObjectNode) json.readTree(text);
    }

    @Test
    void exactKeyIgnoresFieldOrderAndFieldsThatDoNotChangeTheAnswer() {
        ObjectNode a = body("{\"model\":\"fast\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}");
        ObjectNode b = body("{\"user\":\"u-7\",\"messages\":[{\"content\":\"hi\",\"role\":\"user\"}],\"model\":\"fast\"}");

        assertThat(fingerprint.exactKey("t", a)).isEqualTo(fingerprint.exactKey("t", b));
    }

    @Test
    void exactKeyDependsOnTeamAndContent() {
        ObjectNode a = body("{\"model\":\"fast\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}");
        ObjectNode b = body("{\"model\":\"fast\",\"messages\":[{\"role\":\"user\",\"content\":\"hello\"}]}");

        assertThat(fingerprint.exactKey("t", a)).isNotEqualTo(fingerprint.exactKey("other", a));
        assertThat(fingerprint.exactKey("t", a)).isNotEqualTo(fingerprint.exactKey("t", b));
    }

    @Test
    void contextHashIgnoresOnlyTheLastUserMessage() {
        ObjectNode a = body("{\"model\":\"fast\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}");
        ObjectNode b = body("{\"model\":\"fast\",\"messages\":[{\"role\":\"user\",\"content\":\"hello\"}]}");
        ObjectNode otherModel = body("{\"model\":\"smart\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}");

        assertThat(fingerprint.contextHash(a)).isEqualTo(fingerprint.contextHash(b));
        assertThat(fingerprint.contextHash(a)).isNotEqualTo(fingerprint.contextHash(otherModel));
    }

    @Test
    void lastUserMessageReadsTextAndTextParts() {
        assertThat(RequestFingerprint.lastUserMessage(
                body("{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}"))).contains("hi");
        assertThat(RequestFingerprint.lastUserMessage(body(
                "{\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"a\"},{\"type\":\"text\",\"text\":\"b\"}]}]}")))
                .contains("a\nb");
        assertThat(RequestFingerprint.lastUserMessage(
                body("{\"messages\":[{\"role\":\"assistant\",\"content\":\"hi\"}]}"))).isEmpty();
    }
}
