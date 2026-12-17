package RuyiBang.ottPlatform.starcloset;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;
import java.util.Map;
import java.util.stream.Collectors;

/** Handle validation failures before the shared generic exception handler. */
@RestControllerAdvice(assignableTypes = {StarClosetDraftController.class, StarClosetManualController.class})
@Order(Ordered.HIGHEST_PRECEDENCE)
public class StarClosetValidationExceptionHandler {
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException ex) {
        String message = ex.getBindingResult().getAllErrors().stream()
            .map(error -> {
                String detail = error.getDefaultMessage() == null ? "Invalid value" : error.getDefaultMessage();
                return error instanceof FieldError field ? field.getField() + ": " + detail : detail;
            })
            .distinct()
            .collect(Collectors.joining("; "));
        if (message.isBlank()) message = "Invalid request";
        // Keep the shared API error shape, without echoing rejected values or exception details.
        return ResponseEntity.badRequest().body(Map.of(
            "timestamp", Instant.now().toString(),
            "code", "API-400",
            "message", message,
            "reason", message
        ));
    }
}
