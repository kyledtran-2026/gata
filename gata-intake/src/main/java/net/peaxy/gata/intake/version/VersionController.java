package net.peaxy.gata.intake.version;

import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Unscoped;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/v1/version}: the running build, prompt versions, and configured models.
 *
 * <pre>
 * {"application":"gata","version":"0.0.1-SNAPSHOT","buildTime":"2026-12-07T21:04:11Z",
 *  "prompts":{"image_description":"3f9a1c0b7d2e","table_extraction":"a81c44e0f913"},
 *  "models":{"chat":"gemma-4-31B-it-Q3_K_M","vision":"gemma-4-31B-it-Q3_K_M"}}
 * </pre>
 *
 * The same build data is also under "build" in /actuator/info.
 */
@RestController
@RequestMapping("/api/v1/version")
public class VersionController {

    private final AppVersion version;

    public VersionController(AppVersion version) {
        this.version = version;
    }

    @Unscoped(level = Level.READ, reason = "build and model names of the deployment; no tenant data")
    @GetMapping
    public AppVersion.Info get() {
        return version.info();
    }
}
