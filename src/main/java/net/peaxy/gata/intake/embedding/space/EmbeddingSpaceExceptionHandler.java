package net.peaxy.gata.intake.embedding.space;

import net.peaxy.gata.intake.llm.LlmException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Problem details for embedding space errors, for the controllers of the embedding packages (spaces,
 * backfill, query instructions). The model server errors are mapped here only for those, so other
 * controllers keep their own mapping.
 */
@RestControllerAdvice(basePackages = "net.peaxy.gata.intake.embedding")
public class EmbeddingSpaceExceptionHandler {

    @ExceptionHandler(EmbeddingSpaceException.class)
    ProblemDetail handle(EmbeddingSpaceException e) {
        return switch (e) {
            case EmbeddingSpaceException.NotFound notFound ->
                    ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, notFound.getMessage());
            case EmbeddingSpaceException.NotServed notServed ->
                    ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, notServed.getMessage());
            case EmbeddingSpaceException.InvalidState invalid ->
                    ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, invalid.getMessage());
            case EmbeddingSpaceException.NotReady notReady ->
                    ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, notReady.getMessage());
            case EmbeddingSpaceException.CanaryMismatch mismatch -> {
                ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, mismatch.getMessage());
                problem.setProperty("cosines", mismatch.result().cosines());
                yield problem;
            }
        };
    }

    /** The embedding server is down or overloaded: try again later. */
    @ExceptionHandler(LlmException.Unavailable.class)
    ProblemDetail unavailable(LlmException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }

    /** The embedding server answered with something unusable (wrong length, unknown model). */
    @ExceptionHandler(LlmException.Rejected.class)
    ProblemDetail rejected(LlmException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, e.getMessage());
    }
}
