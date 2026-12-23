package com.reposense.backend.assistant;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class GeminiEmbeddingClientTest {

    private static final String BASE = "https://generativelanguage.googleapis.com";
    private static final String URL = BASE + "/v1beta/models/gemini-embedding-001:batchEmbedContents";

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    private GeminiEmbeddingClient client(String key, int dimensions) {
        return new GeminiEmbeddingClient(builder, BASE, key, "gemini-embedding-001", dimensions, 0.6);
    }

    /** A response with {@code count} vectors; vector i is filled with i. */
    private static String response(int count, int dimensions) {
        String items = IntStream.range(0, count)
                .mapToObj(i -> "{\"values\":[" + String.join(",", Collections.nCopies(dimensions, String.valueOf(i))) + "]}")
                .collect(Collectors.joining(","));
        return "{\"embeddings\":[" + items + "]}";
    }

    @Test
    void sendsDocumentsWithKeyModelTaskTypeAndDimensionAndKeepsOrder() {
        GeminiEmbeddingClient client = client("gk-test", 3);
        server.expect(requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("x-goog-api-key", "gk-test"))
                .andExpect(jsonPath("$.requests.length()").value(2))
                .andExpect(jsonPath("$.requests[0].model").value("models/gemini-embedding-001"))
                .andExpect(jsonPath("$.requests[0].taskType").value("RETRIEVAL_DOCUMENT"))
                .andExpect(jsonPath("$.requests[0].outputDimensionality").value(3))
                .andExpect(jsonPath("$.requests[1].content.parts[0].text").value("second"))
                .andRespond(withSuccess(response(2, 3), MediaType.APPLICATION_JSON));

        List<float[]> vectors = client.embed(List.of("first", "second"), EmbeddingClient.InputType.DOCUMENT);

        assertThat(vectors).hasSize(2);
        assertThat(vectors.get(0)).containsExactly(0f, 0f, 0f);
        assertThat(vectors.get(1)).containsExactly(1f, 1f, 1f);
        server.verify();
    }

    @Test
    void queriesUseTheQueryTaskType() {
        GeminiEmbeddingClient client = client("gk", 2);
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.requests[0].taskType").value("RETRIEVAL_QUERY"))
                .andRespond(withSuccess(response(1, 2), MediaType.APPLICATION_JSON));

        assertThat(client.embedQuery("how do I parse json?")).hasSize(2);
        server.verify();
    }

    @Test
    void largeInputsAreSentInBatches() {
        GeminiEmbeddingClient client = client("gk", 2);
        int total = GeminiEmbeddingClient.BATCH_SIZE + 6;
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.requests.length()").value(GeminiEmbeddingClient.BATCH_SIZE))
                .andRespond(withSuccess(response(GeminiEmbeddingClient.BATCH_SIZE, 2), MediaType.APPLICATION_JSON));
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.requests.length()").value(6))
                .andRespond(withSuccess(response(6, 2), MediaType.APPLICATION_JSON));

        List<String> texts = IntStream.range(0, total).mapToObj(i -> "t" + i).toList();

        assertThat(client.embed(texts, EmbeddingClient.InputType.DOCUMENT)).hasSize(total);
        server.verify();
    }

    @Test
    void withoutKeyItIsDisabledAndMakesNoRequest() {
        GeminiEmbeddingClient client = client("", 2);

        assertThat(client.isConfigured()).isFalse();
        assertThat(client.minSimilarity()).isEqualTo(0.6);
        assertThatThrownBy(() -> client.embedQuery("x")).isInstanceOf(AssistantNotConfiguredException.class);
        server.verify();
    }

    @Test
    void errorsAndMalformedResponsesAreAssistantExceptions() {
        GeminiEmbeddingClient client = client("gk", 2);
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        server.expect(requestTo(URL)).andRespond(withSuccess(response(1, 2), MediaType.APPLICATION_JSON));
        server.expect(requestTo(URL)).andRespond(withSuccess(response(1, 5), MediaType.APPLICATION_JSON));
        server.expect(requestTo(URL)).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.embedQuery("x")).isInstanceOf(AssistantException.class).hasMessageContaining("429");
        assertThatThrownBy(() -> client.embed(List.of("a", "b"), EmbeddingClient.InputType.DOCUMENT))
                .isInstanceOf(AssistantException.class).hasMessageContaining("one vector per input");
        assertThatThrownBy(() -> client.embedQuery("x")).isInstanceOf(AssistantException.class).hasMessageContaining("dimension");
        assertThatThrownBy(() -> client.embedQuery("x")).isInstanceOf(AssistantException.class);
    }
}
