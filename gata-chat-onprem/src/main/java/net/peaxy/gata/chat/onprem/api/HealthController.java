package net.peaxy.gata.chat.onprem.api;

import net.peaxy.gata.chat.onprem.access.Access;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.info.BuildProperties;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Whether this install is up, and which build runs. */
@RestController
@RequestMapping("/api/v1/health")
public class HealthController {

    /**
     * @param status  UP, or the actuator's status when something the app needs is down
     * @param version the running build; "unknown" when started from an IDE build without Maven
     */
    public record Health(String status, String application, String version) {
    }

    private final HealthEndpoint health;
    private final String application;
    private final String version;

    public HealthController(HealthEndpoint health, ObjectProvider<BuildProperties> build) {
        this.health = health;
        BuildProperties properties = build.getIfAvailable();
        this.application = properties == null || properties.getName() == null ? "gata-chat-onprem" : properties.getName();
        this.version = properties == null || properties.getVersion() == null ? "unknown" : properties.getVersion();
    }

    /** The overall health of the application: 200 when it is up, 503 when it is not. */
    @Access(value = Access.Audience.PUBLIC, reason = "monitoring has no user; reports status and build only")
    @GetMapping
    public ResponseEntity<Health> get() {
        Status status = health.health().getStatus();
        return ResponseEntity
                .status(Status.UP.equals(status) ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
                .body(new Health(status.getCode(), application, version));
    }
}
