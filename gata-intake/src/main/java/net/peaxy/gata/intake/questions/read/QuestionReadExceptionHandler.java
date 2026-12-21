package net.peaxy.gata.intake.questions.read;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Problem details for stored-question reads. */
@RestControllerAdvice
public class QuestionReadExceptionHandler {

    @ExceptionHandler(QuestionReadException.class)
    ProblemDetail handle(QuestionReadException e) {
        return switch (e) {
            case QuestionReadException.NotFound notFound ->
                    ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, notFound.getMessage());
            case QuestionReadException.Invalid invalid ->
                    ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, invalid.getMessage());
        };
    }
}
