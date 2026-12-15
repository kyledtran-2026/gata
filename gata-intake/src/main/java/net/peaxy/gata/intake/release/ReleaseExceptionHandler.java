package net.peaxy.gata.intake.release;

import net.peaxy.gata.core.release.ReleaseException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Problem details for release requests, and for packages and bundles that are refused (core's
 * {@link ReleaseException}, which feedback import and the sync API raise too).
 */
@RestControllerAdvice(basePackages = "net.peaxy.gata.intake")
public class ReleaseExceptionHandler {

    @ExceptionHandler(ReleaseApiException.class)
    ProblemDetail handle(ReleaseApiException e) {
        HttpStatus status = switch (e) {
            case ReleaseApiException.NotFound n -> HttpStatus.NOT_FOUND;
            case ReleaseApiException.ProjectNotFound n -> HttpStatus.NOT_FOUND;
            case ReleaseApiException.DocumentNotFound n -> HttpStatus.NOT_FOUND;
            case ReleaseApiException.Blocked b -> HttpStatus.CONFLICT;
            case ReleaseApiException.InvalidState i -> HttpStatus.CONFLICT;
            case ReleaseApiException.Invalid i -> HttpStatus.BAD_REQUEST;
            case ReleaseApiException.NoActiveSpace n -> HttpStatus.CONFLICT;
        };
        return ProblemDetail.forStatusAndDetail(status, e.getMessage());
    }

    @ExceptionHandler(ReleaseException.class)
    ProblemDetail handle(ReleaseException e) {
        HttpStatus status = switch (e) {
            case ReleaseException.Corrupt c -> HttpStatus.UNPROCESSABLE_ENTITY;
            case ReleaseException.Unsupported u -> HttpStatus.UNSUPPORTED_MEDIA_TYPE;
            case ReleaseException.SignatureInvalid s -> HttpStatus.UNPROCESSABLE_ENTITY;
            case ReleaseException.Unsigned u -> HttpStatus.UNPROCESSABLE_ENTITY;
            case ReleaseException.ChannelRefused c -> HttpStatus.UNPROCESSABLE_ENTITY;
            case ReleaseException.CanaryFailed c -> HttpStatus.SERVICE_UNAVAILABLE;
            case ReleaseException.UnknownRelease u -> HttpStatus.UNPROCESSABLE_ENTITY;
        };
        return ProblemDetail.forStatusAndDetail(status, e.getMessage());
    }
}
