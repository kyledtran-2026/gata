package net.peaxy.gata.intake.security.access;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Access failures as RFC 9457 problem details. Handles them whether thrown by
 * {@link AccessInterceptor} before the handler runs or by {@link AccessGuard} inside it: exceptions
 * from an interceptor's preHandle go through the same exception resolvers as handler exceptions.
 *
 * <p>Highest precedence, so an advice for broader exception types never turns a 404 or 403 into
 * something else.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AccessExceptionHandler {

    @ExceptionHandler(AccessException.class)
    ProblemDetail accessDenied(AccessException e) {
        HttpStatus status = switch (e) {
            case AccessException.NotFound n -> HttpStatus.NOT_FOUND;
            case AccessException.Forbidden f -> HttpStatus.FORBIDDEN;
            case AccessException.Disabled d -> HttpStatus.CONFLICT;
            case AccessException.InvalidId i -> HttpStatus.BAD_REQUEST;
        };
        return ProblemDetail.forStatusAndDetail(status, e.getMessage());
    }
}
