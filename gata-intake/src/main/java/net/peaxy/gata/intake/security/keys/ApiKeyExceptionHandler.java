package net.peaxy.gata.intake.security.keys;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Key administration failures as RFC 9457 problem details. */
@RestControllerAdvice
public class ApiKeyExceptionHandler {

    @ExceptionHandler(ApiKeyException.class)
    ProblemDetail refused(ApiKeyException e) {
        HttpStatus status = switch (e) {
            case ApiKeyException.Invalid i -> HttpStatus.BAD_REQUEST;
            case ApiKeyException.TitleTaken t -> HttpStatus.CONFLICT;
            case ApiKeyException.Revoked r -> HttpStatus.CONFLICT;
        };
        return ProblemDetail.forStatusAndDetail(status, e.getMessage());
    }
}
