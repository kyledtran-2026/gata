package net.peaxy.gata.intake.baseline;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Baseline failures as RFC 9457 problem details. Also maps what the canary check before a build
 * throws, with the statuses {@code EmbeddingSpaceExceptionHandler} gives the embedding endpoints:
 * that advice covers the embedding packages only.
 */
@RestControllerAdvice(assignableTypes = BaselineController.class)
public class BaselineExceptionHandler {

    @ExceptionHandler(BaselineException.class)
    ProblemDetail refused(BaselineException e) {
        HttpStatus status = switch (e) {
            case BaselineException.Busy b -> HttpStatus.CONFLICT;
            case BaselineException.NoActiveSpace n -> HttpStatus.CONFLICT;
            case BaselineException.NoLevels n -> HttpStatus.BAD_REQUEST;
        };
        return ProblemDetail.forStatusAndDetail(status, e.getMessage());
    }

    @ExceptionHandler(EmbeddingSpaceException.class)
    ProblemDetail space(EmbeddingSpaceException e) {
        HttpStatus status = switch (e) {
            case EmbeddingSpaceException.NotFound n -> HttpStatus.NOT_FOUND;
            case EmbeddingSpaceException.NotServed n -> HttpStatus.CONFLICT;
            case EmbeddingSpaceException.InvalidState i -> HttpStatus.CONFLICT;
            case EmbeddingSpaceException.NotReady n -> HttpStatus.CONFLICT;
            case EmbeddingSpaceException.CanaryMismatch m -> HttpStatus.BAD_GATEWAY;
        };
        return ProblemDetail.forStatusAndDetail(status, e.getMessage());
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
