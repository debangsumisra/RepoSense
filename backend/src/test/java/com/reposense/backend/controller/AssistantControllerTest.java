package com.reposense.backend.controller;

import com.reposense.backend.assistant.AssistantAnswer;
import com.reposense.backend.assistant.AssistantException;
import com.reposense.backend.assistant.AssistantNotConfiguredException;
import com.reposense.backend.assistant.AssistantRateLimitException;
import com.reposense.backend.assistant.AssistantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = AssistantController.class)
class AssistantControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AssistantService assistantService;

    private org.springframework.test.web.servlet.ResultActions ask(String body) throws Exception {
        return mockMvc.perform(post("/api/assistant/ask").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void answersWithCitedSources() throws Exception {
        when(assistantService.ask("Which library parses JSON?")).thenReturn(new AssistantAnswer(
                "Use acme/parser [1].",
                List.of(new AssistantAnswer.SourceLink(1, "acme/parser", "https://github.com/acme/parser",
                        1200, 0.82, true, "A fast JSON parser."))));

        ask("{\"question\":\"Which library parses JSON?\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("Use acme/parser [1]."))
                .andExpect(jsonPath("$.sources[0].number").value(1))
                .andExpect(jsonPath("$.sources[0].repository").value("acme/parser"))
                .andExpect(jsonPath("$.sources[0].url").value("https://github.com/acme/parser"))
                .andExpect(jsonPath("$.sources[0].cited").value(true))
                .andExpect(jsonPath("$.sources[0].excerpt").value("A fast JSON parser."));
    }

    @Test
    void invalidQuestionsAreBadRequests() throws Exception {
        ask("{\"question\":\"   \"}").andExpect(status().isBadRequest());
        ask("{}").andExpect(status().isBadRequest());
        ask("{\"question\":\"" + "x".repeat(501) + "\"}").andExpect(status().isBadRequest());
        ask("not json").andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/assistant/ask").param("question", "hi"))
                .andExpect(status().isMethodNotAllowed());

        verifyNoInteractions(assistantService);
    }

    @Test
    void errorsMapToStatusCodes() throws Exception {
        when(assistantService.ask(anyString()))
                .thenThrow(new AssistantNotConfiguredException())
                .thenThrow(new AssistantRateLimitException(17))
                .thenThrow(new AssistantException("upstream"));

        ask("{\"question\":\"q\"}").andExpect(status().isServiceUnavailable());
        ask("{\"question\":\"q\"}")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "17"));
        ask("{\"question\":\"q\"}")
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.detail").value("The assistant could not answer right now."));
    }

    @Test
    void statusReportsWhetherTheAssistantIsOn() throws Exception {
        when(assistantService.isEnabled()).thenReturn(true);
        when(assistantService.indexedChunks()).thenReturn(321L);
        mockMvc.perform(get("/api/assistant/status"))
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.indexedChunks").value(321));

        when(assistantService.isEnabled()).thenReturn(false);
        mockMvc.perform(get("/api/assistant/status"))
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.indexedChunks").value(0));
    }

    @Test
    void corsAllowsPostFromTheFrontend() throws Exception {
        mockMvc.perform(options("/api/assistant/ask")
                        .header(HttpHeaders.ORIGIN, "http://localhost:5173")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "content-type"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:5173"));

        mockMvc.perform(options("/api/assistant/ask")
                        .header(HttpHeaders.ORIGIN, "https://evil.example")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                .andExpect(status().isForbidden());

        mockMvc.perform(options("/api/assistant/ask")
                        .header(HttpHeaders.ORIGIN, "http://localhost:5173")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "DELETE"))
                .andExpect(status().isForbidden());
    }
}
