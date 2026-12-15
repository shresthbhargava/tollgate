package dev.tollgate.web;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/** Errors use the same JSON shape as OpenAI, so existing client libraries understand them. */
@RestControllerAdvice
class ApiExceptionHandler {

    @ExceptionHandler(ApiException.class)
    ResponseEntity<Map<String, Object>> handle(ApiException e) {
        return ResponseEntity.status(e.status())
                .headers(headers -> e.headers().forEach(headers::set))
                .body(Map.of("error", Map.of("message", e.getMessage(), "type", e.type())));
    }
}
