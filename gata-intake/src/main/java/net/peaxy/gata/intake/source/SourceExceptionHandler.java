package net.peaxy.gata.intake.source;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Problem details for source, sync and document lifecycle errors, for the controllers of this package. */
@RestControllerAdvice(basePackages = "net.peaxy.gata.intake.source")
public class SourceExceptionHandler {

    @ExceptionHandler(SourceException.class)
    ProblemDetail handle(SourceException e) {
        HttpStatus status = switch (e) {
            case SourceException.NotFound n -> HttpStatus.NOT_FOUND;
            case SourceException.ProjectNotFound n -> HttpStatus.NOT_FOUND;
            case SourceException.DocumentNotFound n -> HttpStatus.NOT_FOUND;
            case SourceException.SyncNotFound n -> HttpStatus.NOT_FOUND;
            case SourceException.Misconfigured m -> HttpStatus.BAD_REQUEST;
            case SourceException.ListingFailed l -> HttpStatus.BAD_GATEWAY;
            case SourceException.FetchFailed f -> HttpStatus.BAD_GATEWAY;
            case SourceException.SyncInProgress s -> HttpStatus.CONFLICT;
            case SourceException.InvalidState i -> HttpStatus.CONFLICT;
            case SourceException.RunsInProgress r -> HttpStatus.CONFLICT;
        };
        return ProblemDetail.forStatusAndDetail(status, e.getMessage());
    }
}
