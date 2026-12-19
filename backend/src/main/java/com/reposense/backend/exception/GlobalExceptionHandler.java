package com.reposense.backend.exception;

import com.reposense.backend.assistant.AssistantException;
import com.reposense.backend.assistant.AssistantNotConfiguredException;
import com.reposense.backend.assistant.AssistantRateLimitException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Turns errors into RFC 7807 problem responses. Spring's base class already maps
 * validation failures and missing parameters to 400.
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler(GitHubRateLimitException.class)
    public ResponseEntity<ProblemDetail> handleRateLimit(GitHubRateLimitException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.SERVICE_UNAVAILABLE,
                "GitHub rate limit reached. Please try again shortly.");
        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE);
        if (ex.getRetryAfterSeconds() != null) {
            response.header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.getRetryAfterSeconds()));
        }
        return response.body(problem);
    }

    @ExceptionHandler(GitHubApiException.class)
    public ProblemDetail handleGitHubError(GitHubApiException ex) {
        log.warn("GitHub API error: {}", ex.getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, "Could not fetch data from GitHub.");
    }

    @ExceptionHandler(AssistantNotConfiguredException.class)
    public ProblemDetail handleAssistantOff(AssistantNotConfiguredException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "The assistant is not enabled on this server.");
    }

    @ExceptionHandler(AssistantRateLimitException.class)
    public ResponseEntity<ProblemDetail> handleAssistantRateLimit(AssistantRateLimitException ex) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.getRetryAfterSeconds()))
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS,
                        "The assistant is busy. Please try again in a minute."));
    }

    @ExceptionHandler(AssistantException.class)
    public ProblemDetail handleAssistantError(AssistantException ex) {
        log.warn("Assistant error: {}", ex.getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, "The assistant could not answer right now.");
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ProblemDetail handleConflict(DataIntegrityViolationException ex) {
        log.warn("Concurrent update conflict: {}", ex.getMostSpecificCause().getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "The repository data was updated by another request. Please retry.");
    }
}
