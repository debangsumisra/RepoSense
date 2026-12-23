package com.reposense.backend.assistant;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class GeminiAnswerGeneratorTest {

    private static final String BASE = "https://generativelanguage.googleapis.com";
    private static final String URL = BASE + "/v1beta/models/gemini-3.5-flash:generateContent";
    private static final List<AnswerGenerator.Source> SOURCES = List.of(
            new AnswerGenerator.Source(1, "acme/parser", "https://github.com/acme/parser",
                    "A fast JSON parser for Java."));

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    private GeminiAnswerGenerator generator(String key) {
        return new GeminiAnswerGenerator(builder, BASE, key, "gemini-3.5-flash", 8000);
    }

    private static String reply(String partsJson, String finishReason) {
        return "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":" + partsJson + "},"
                + "\"finishReason\":\"" + finishReason + "\"}],\"usageMetadata\":{\"totalTokenCount\":9}}";
    }

    @Test
    void sendsGroundedPromptAndReturnsTextWithoutThoughts() {
        GeminiAnswerGenerator generator = generator("gk-test");
        server.expect(requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("x-goog-api-key", "gk-test"))
                .andExpect(jsonPath("$.systemInstruction.parts[0].text").value(AnswerPrompt.SYSTEM))
                .andExpect(jsonPath("$.contents[0].role").value("user"))
                .andExpect(jsonPath("$.contents[0].parts[0].text").value(containsString("repository=\"acme/parser\"")))
                .andExpect(jsonPath("$.contents[0].parts[0].text").value(containsString("Question: which parser?")))
                .andExpect(jsonPath("$.generationConfig.maxOutputTokens").value(8000))
                .andRespond(withSuccess(reply(
                        "[{\"text\":\"thinking...\",\"thought\":true},"
                                + "{\"text\":\"Use acme/parser [1].\",\"thoughtSignature\":\"abc\"}]", "STOP"),
                        MediaType.APPLICATION_JSON));

        assertThat(generator.answer("which parser?", SOURCES)).isEqualTo("Use acme/parser [1].");
        server.verify();
    }

    @Test
    void blockedAnswersAndBlockedPromptsAreDeclined() {
        GeminiAnswerGenerator generator = generator("gk");
        server.expect(requestTo(URL)).andRespond(withSuccess(reply("[]", "SAFETY"), MediaType.APPLICATION_JSON));
        server.expect(requestTo(URL)).andRespond(withSuccess(
                "{\"promptFeedback\":{\"blockReason\":\"SAFETY\"}}", MediaType.APPLICATION_JSON));

        assertThat(generator.answer("q", SOURCES)).isEqualTo(GeminiAnswerGenerator.DECLINED);
        assertThat(generator.answer("q", SOURCES)).isEqualTo(GeminiAnswerGenerator.DECLINED);
        server.verify();
    }

    @Test
    void truncatedAnswerIsMarked() {
        GeminiAnswerGenerator generator = generator("gk");
        server.expect(requestTo(URL)).andRespond(withSuccess(
                reply("[{\"text\":\"Use acme\"}]", "MAX_TOKENS"), MediaType.APPLICATION_JSON));

        assertThat(generator.answer("q", SOURCES)).isEqualTo("Use acme …");
    }

    @Test
    void overloadedModelIsRetriedOnce() {
        GeminiAnswerGenerator generator = generator("gk");
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(requestTo(URL)).andRespond(withSuccess(
                reply("[{\"text\":\"ok [1]\"}]", "STOP"), MediaType.APPLICATION_JSON));

        assertThat(generator.answer("q", SOURCES)).isEqualTo("ok [1]");
        server.verify();
    }

    @Test
    void errorsAndEmptyAnswersAreAssistantExceptions() {
        GeminiAnswerGenerator generator = generator("gk");
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        server.expect(requestTo(URL)).andRespond(withSuccess(reply("[]", "STOP"), MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> generator.answer("q", SOURCES)).isInstanceOf(AssistantException.class).hasMessageContaining("503");
        assertThatThrownBy(() -> generator.answer("q", SOURCES)).isInstanceOf(AssistantException.class).hasMessageContaining("429");
        assertThatThrownBy(() -> generator.answer("q", SOURCES)).isInstanceOf(AssistantException.class).hasMessageContaining("no text");
        server.verify();
    }

    @Test
    void withoutKeyItIsDisabledAndMakesNoRequest() {
        GeminiAnswerGenerator generator = generator("");

        assertThat(generator.isConfigured()).isFalse();
        assertThatThrownBy(() -> generator.answer("q", SOURCES)).isInstanceOf(AssistantNotConfiguredException.class);
        server.verify();
    }
}
