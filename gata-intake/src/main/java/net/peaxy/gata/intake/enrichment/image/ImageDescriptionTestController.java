package net.peaxy.gata.intake.enrichment.image;

import net.peaxy.gata.intake.common.util.ContentTypeUtil;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.security.access.PlatformOnly;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * Development endpoint for trying {@link ImageDescriber} on an image file, for example one from a
 * run's {@code mineru/images/} folder. It sits under the same path and flag as LlmTestController,
 * so it never exists in production. It lives in this package so the llm package does not depend
 * on enrichment. Platform keys only.
 */
@RestController
@RequestMapping("/api/v1/llm-test")
@ConditionalOnBooleanProperty("gata.llm.test-endpoints")
public class ImageDescriptionTestController {

    private final ImageDescriber describer;

    public ImageDescriptionTestController(ImageDescriber describer) {
        this.describer = describer;
    }

    @PlatformOnly
    @PostMapping(value = "/describe-image-structured", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ImageOutcome describe(@RequestPart("file") MultipartFile file,
                                 @RequestParam(required = false) String documentTitle,
                                 @RequestParam(required = false) String sectionPath,
                                 @RequestParam(required = false) String caption,
                                 @RequestParam(required = false) String nearbyText,
                                 @RequestParam(required = false) Integer page) throws IOException {
        // Browsers and curl often send application/octet-stream, so fall back to the file extension.
        String type = ContentTypeUtil.isImage(file.getContentType())
                ? file.getContentType()
                : ContentTypeUtil.fromFilename(file.getOriginalFilename());
        return describer.describe(file.getBytes(), type,
                new ImageContext(documentTitle, sectionPath, caption, nearbyText, page));
    }

    @ExceptionHandler(LlmException.Unavailable.class)
    ProblemDetail unavailable(LlmException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }

    @ExceptionHandler(LlmException.Rejected.class)
    ProblemDetail rejected(LlmException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, e.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }
}
