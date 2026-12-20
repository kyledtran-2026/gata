package net.peaxy.gata.intake.learning;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Problem details for learning requests, and for settings changes the open session refuses. */
@RestControllerAdvice(basePackages = "net.peaxy.gata.intake")
public class LearningExceptionHandler {

    @ExceptionHandler(LearningException.class)
    ProblemDetail handle(LearningException e) {
        HttpStatus status = switch (e) {
            case LearningException.NotFound n -> HttpStatus.NOT_FOUND;
            case LearningException.Conflict c -> HttpStatus.CONFLICT;
            case LearningException.NotReady n -> HttpStatus.CONFLICT;
            case LearningException.Invalid i -> HttpStatus.BAD_REQUEST;
        };
        return ProblemDetail.forStatusAndDetail(status, e.getMessage());
    }
}
