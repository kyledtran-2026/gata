package net.peaxy.gata.intake.extraction.profile;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Problem details for profile errors, wherever they are thrown (the profile endpoints and the
 * project settings that reference a profile). An invalid profile carries every problem in
 * {@code problems}, so a client can show them all.
 */
@RestControllerAdvice
public class ExtractionProfileExceptionHandler {

    @ExceptionHandler(ExtractionProfileException.class)
    ProblemDetail handle(ExtractionProfileException e) {
        return switch (e) {
            case ExtractionProfileException.Invalid invalid -> {
                ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "The extraction profile is not valid");
                problem.setProperty("problems", invalid.problems());
                yield problem;
            }
            case ExtractionProfileException.NotFound notFound ->
                    ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, notFound.getMessage());
        };
    }
}
