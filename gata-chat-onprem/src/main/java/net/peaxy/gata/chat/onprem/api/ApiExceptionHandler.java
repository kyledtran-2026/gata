package net.peaxy.gata.chat.onprem.api;

import net.peaxy.gata.chat.core.error.ChatException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Failures as RFC 9457 problem details. Lowest precedence, so Spring's own handler
 * ({@code spring.mvc.problemdetails}) answers framework errors such as an unreadable body first.
 */
@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
public class ApiExceptionHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler
    ProblemDetail expected(ChatException e) {
        HttpStatus status = switch (e) {
            case ChatException.InvalidRequest r -> HttpStatus.BAD_REQUEST;
            case ChatException.NotSignedIn n -> HttpStatus.UNAUTHORIZED;
            case ChatException.Forbidden f -> HttpStatus.FORBIDDEN;
            case ChatException.NotFound n -> HttpStatus.NOT_FOUND;
            case ChatException.Conflict c -> HttpStatus.CONFLICT;
            case ChatException.Unavailable u -> {
                LOG.warn("Dependency unavailable", u);
                yield HttpStatus.SERVICE_UNAVAILABLE;
            }
        };
        return ProblemDetail.forStatusAndDetail(status, e.getMessage());
    }

    /** A bug or an unmapped failure: the log has the cause, the caller gets no internals. */
    @ExceptionHandler
    ProblemDetail unexpected(Exception e) {
        LOG.error("Unexpected failure", e);
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "Unexpected error; see the server log");
    }
}
