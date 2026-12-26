package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.llm.LlmException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Problem details for the search, evaluation, and image endpoints. */
@RestControllerAdvice(basePackages = "net.peaxy.gata.intake.search")
public class SearchExceptionHandler {

    @ExceptionHandler(SearchException.class)
    ProblemDetail handle(SearchException e) {
        HttpStatus status = switch (e) {
            case SearchException.Invalid _ -> HttpStatus.BAD_REQUEST;
            case SearchException.ProjectNotFound _, SearchException.ImageNotFound _ -> HttpStatus.NOT_FOUND;
            case SearchException.NoActiveSpace _, SearchException.SpaceNotServed _, SearchException.NotBuilt _ ->
                    HttpStatus.CONFLICT;
            case SearchException.RerankerUnusable _ -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        return ProblemDetail.forStatusAndDetail(status, e.getMessage());
    }

    /** The embedding server, or the reranker of an evaluation, is down or overloaded: try again later. */
    @ExceptionHandler(LlmException.Unavailable.class)
    ProblemDetail unavailable(LlmException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }

    @ExceptionHandler(LlmException.Rejected.class)
    ProblemDetail rejected(LlmException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, e.getMessage());
    }
}
