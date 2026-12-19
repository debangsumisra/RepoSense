package com.reposense.backend.controller;

import com.reposense.backend.assistant.AssistantAnswer;
import com.reposense.backend.assistant.AssistantService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Ask questions about repositories; answers are grounded in their READMEs and cite them. */
@RestController
@RequestMapping("/api/assistant")
public class AssistantController {

    public record AskRequest(@NotBlank @Size(max = 500) String question) {
    }

    public record Status(boolean enabled, long indexedChunks) {
    }

    private final AssistantService assistantService;

    public AssistantController(AssistantService assistantService) {
        this.assistantService = assistantService;
    }

    @PostMapping("/ask")
    public AssistantAnswer ask(@Valid @RequestBody AskRequest request) {
        return assistantService.ask(request.question());
    }

    /** Lets the frontend hide the assistant when it is not configured. */
    @GetMapping("/status")
    public Status status() {
        boolean enabled = assistantService.isEnabled();
        return new Status(enabled, enabled ? assistantService.indexedChunks() : 0);
    }
}
