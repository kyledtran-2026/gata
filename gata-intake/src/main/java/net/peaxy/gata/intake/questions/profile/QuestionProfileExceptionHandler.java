package net.peaxy.gata.intake.questions.profile;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Problem details for question profile errors, wherever they are thrown (the profile endpoints,
 * the project selection, and later the preview). An invalid profile carries every problem in
 * {@code problems}, so a client can show them all.
 */
@RestControllerAdvice
public class QuestionProfileExceptionHandler {

    @ExceptionHandler(QuestionProfileException.class)
    ProblemDetail handle(QuestionProfileException e) {
        return switch (e) {
            case QuestionProfileException.Invalid invalid -> {
                ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                        "The question profile is not valid");
                problem.setProperty("problems", invalid.problems());
                yield problem;
            }
            case QuestionProfileException.NotFound notFound ->
                    ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, notFound.getMessage());
            case QuestionProfileException.BadSelection bad ->
                    ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, bad.getMessage());
        };
    }
}
