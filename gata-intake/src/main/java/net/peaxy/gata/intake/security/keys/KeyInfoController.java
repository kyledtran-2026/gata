package net.peaxy.gata.intake.security.keys;

import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.PlatformOnly;
import net.peaxy.gata.intake.security.access.Unscoped;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.PlatformKeyView;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.WhoAmI;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** What the calling key is, and which platform keys are configured. */
@RestController
@RequestMapping("/api/v1")
public class KeyInfoController {

    private final ApiKeyService keys;

    public KeyInfoController(ApiKeyService keys) {
        this.keys = keys;
    }

    /** Tools call this at startup to check their key: scope, level, customer, project and expiry. */
    @Unscoped(level = Level.READ, reason = "describes only the calling key")
    @GetMapping("/whoami")
    public WhoAmI whoami() {
        return keys.whoami();
    }

    /** Read only: platform keys change through gata.security.api-keys, never through the API (D3). */
    @PlatformOnly
    @GetMapping("/platform-keys")
    public List<PlatformKeyView> platformKeys() {
        return keys.platformKeys();
    }
}
