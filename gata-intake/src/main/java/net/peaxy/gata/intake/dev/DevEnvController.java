package net.peaxy.gata.intake.dev;

import net.peaxy.gata.intake.dev.DevEnvService.OrphanResult;
import net.peaxy.gata.intake.dev.DevEnvService.PurgeResult;
import net.peaxy.gata.intake.security.access.PlatformOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Development-only operations that the regular API deliberately does not offer, such as hard deletes.
 *
 * <p>The controller, its service, and its repository exist only with {@code gata.dev.api-enabled=true}
 * (environment variable {@code GATA_DEV_API_ENABLED}). Without it these paths are not mapped at all
 * and answer 404, so a deployment cannot reach them by mistake. When enabled they still need a
 * platform key.
 */
@RestController
@RequestMapping("/api/v1/dev")
@ConditionalOnBooleanProperty(name = "gata.dev.api-enabled")
public class DevEnvController {

    private static final Logger LOG = LoggerFactory.getLogger(DevEnvController.class);

    private final DevEnvService service;

    public DevEnvController(DevEnvService service) {
        this.service = service;
        LOG.warn("Development API enabled at /api/v1/dev (gata.dev.api-enabled=true): hard deletes are possible");
    }

    /** Deletes the customer with everything below it, soft deleted or not, and its objects. */
    @PlatformOnly
    @DeleteMapping("/customers/{customerId}")
    public PurgeResult purgeCustomer(@PathVariable UUID customerId) {
        return service.purgeCustomer(customerId);
    }

    /** Deletes the project with everything below it, soft deleted or not, and its objects. */
    @PlatformOnly
    @DeleteMapping("/projects/{projectId}")
    public PurgeResult purgeProject(@PathVariable UUID projectId) {
        return service.purgeProject(projectId);
    }

    /** Folders in the bucket that no customer or project owns, for review before deleting them. */
    @PlatformOnly
    @GetMapping("/orphan-objects")
    public OrphanResult orphans() {
        return service.orphans(false);
    }

    /** Deletes the folders {@code GET /orphan-objects} lists. */
    @PlatformOnly
    @DeleteMapping("/orphan-objects")
    public OrphanResult deleteOrphans() {
        return service.orphans(true);
    }

    @ExceptionHandler(DevEnvException.class)
    ProblemDetail refused(DevEnvException e) {
        HttpStatus status = switch (e) {
            case DevEnvException.NotFound n -> HttpStatus.NOT_FOUND;
            case DevEnvException.RunsInProgress r -> HttpStatus.CONFLICT;
        };
        return ProblemDetail.forStatusAndDetail(status, e.getMessage());
    }
}
