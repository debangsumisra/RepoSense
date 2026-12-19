package com.reposense.backend.assistant;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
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

class VoyageEmbeddingClientTest {

    private static final String URL = "https://api.voyageai.com/v1/embeddings";

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    private VoyageEmbeddingClient client(String key, int dimensions) {
        return new VoyageEmbeddingClient(builder, "https://api.voyageai.com", key, "voyage-4", dimensions);
    }

    /** A response with one vector per index, given out of order to check sorting. */
    private static String response(int count, int dimensions) {
        String items = IntStream.range(0, count).map(i -> count - 1 - i)
                .mapToObj(i -> "{\"object\":\"embedding\",\"index\":" + i + ",\"embedding\":["
                        + String.join(",", Collections.nCopies(dimensions, String.valueOf(i))) + "]}")
                .collect(Collectors.joining(","));
        return "{\"object\":\"list\",\"data\":[" + items + "],\"model\":\"voyage-4\",\"usage\":{\"total_tokens\":5}}";
    }

    @Test
    void sendsDocumentsWithModelTypeAndDimensionAndKeepsOrder() {
        VoyageEmbeddingClient client = client("vk-test", 3);
        server.expect(requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer vk-test"))
                .andExpect(jsonPath("$.model").value("voyage-4"))
                .andExpect(jsonPath("$.input_type").value("document"))
                .andExpect(jsonPath("$.output_dimension").value(3))
                .andExpect(jsonPath("$.input[1]").value("second"))
                .andRespond(withSuccess(response(2, 3), MediaType.APPLICATION_JSON));

        List<float[]> vectors = client.embed(List.of("first", "second"), EmbeddingClient.InputType.DOCUMENT);

        assertThat(vectors).hasSize(2);
        assertThat(vectors.get(0)).containsExactly(0f, 0f, 0f);
        assertThat(vectors.get(1)).containsExactly(1f, 1f, 1f);
        server.verify();
    }

    @Test
    void queriesUseTheQueryInputType() {
        VoyageEmbeddingClient client = client("vk", 2);
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.input_type").value("query"))
                .andRespond(withSuccess(response(1, 2), MediaType.APPLICATION_JSON));

        assertThat(client.embedQuery("how do I parse json?")).hasSize(2);
        server.verify();
    }

    @Test
    void largeInputsAreSentInBatches() {
        VoyageEmbeddingClient client = client("vk", 2);
        int total = VoyageEmbeddingClient.BATCH_SIZE + 6;
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.input.length()").value(VoyageEmbeddingClient.BATCH_SIZE))
                .andRespond(withSuccess(response(VoyageEmbeddingClient.BATCH_SIZE, 2), MediaType.APPLICATION_JSON));
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.input.length()").value(6))
                .andRespond(withSuccess(response(6, 2), MediaType.APPLICATION_JSON));

        List<String> texts = IntStream.range(0, total).mapToObj(i -> "t" + i).toList();

        assertThat(client.embed(texts, EmbeddingClient.InputType.DOCUMENT)).hasSize(total);
        server.verify();
    }

    @Test
    void withoutKeyItIsDisabledAndMakesNoRequest() {
        VoyageEmbeddingClient client = client("", 2);

        assertThat(client.isConfigured()).isFalse();
        assertThatThrownBy(() -> client.embedQuery("x")).isInstanceOf(AssistantNotConfiguredException.class);
        server.verify();
    }

    @Test
    void errorsAndMalformedResponsesAreAssistantExceptions() {
        VoyageEmbeddingClient client = client("vk", 2);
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
