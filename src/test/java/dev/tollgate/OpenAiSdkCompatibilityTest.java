package dev.tollgate;

import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.models.Model;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static org.assertj.core.api.Assertions.assertThat;

/** Proves an existing app using OpenAI's official Java library only has to change its base URL. */
class OpenAiSdkCompatibilityTest extends IntegrationTest {

    @Test
    void officialOpenAiClientWorksAgainstTheGateway() throws Exception {
        groq.stubFor(post(GROQ_PATH).willReturn(okJson(completion("Hello from Groq", "stop"))));

        OpenAIClient client = OpenAIOkHttpClient.builder()
                .apiKey(createKey("sdk"))
                .baseUrl("http://localhost:" + port + "/v1")
                .build();

        ChatCompletion answer = client.chat().completions().create(ChatCompletionCreateParams.builder()
                .model("fast")
                .addUserMessage("Say hello")
                .build());

        assertThat(answer.choices().getFirst().message().content()).contains("Hello from Groq");
    }

    @Test
    void officialOpenAiClientListsTheModelsItCanAskFor() throws Exception {
        OpenAIClient client = OpenAIOkHttpClient.builder()
                .apiKey(createKey("sdk"))
                .baseUrl("http://localhost:" + port + "/v1")
                .build();

        assertThat(client.models().list().data()).extracting(Model::id).contains("fast", "solo");
        assertThat(send("GET", "/v1/models", null, null).statusCode()).isEqualTo(401);
    }
}
