package net.peaxy.gata.intake.security.keys;

import jakarta.servlet.http.HttpServletRequest;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.AccessPolicy.Holder;
import net.peaxy.gata.intake.security.access.ResourceType;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.ApiKeyView;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.CreateRequest;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.CreatedKey;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.KeyEventView;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.RevokeRequest;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.UpdateRequest;
import org.jspecify.annotations.Nullable;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.List;
import java.util.UUID;

/**
 * Customer and project API keys of one customer. Every operation needs a customer key of that
 * customer or a platform key (D4): a project key neither creates keys nor sees its siblings' keys.
 * Reading needs READ, changing needs WRITE.
 *
 * <p>The {@code /{keyId}} endpoints are checked on the key, whose owner decides; the service then
 * requires the key to belong to the customer in the path, so a mismatched pair is 404.
 */
@RestController
@RequestMapping("/api/v1/customers/{customerId}/api-keys")
public class ApiKeyController {

    private final ApiKeyService keys;

    public ApiKeyController(ApiKeyService keys) {
        this.keys = keys;
    }

    /**
     * 201 with the key text, shown only in this response. {@code no-store}, so no proxy or browser
     * cache keeps a copy of the key.
     */
    @Access(type = ResourceType.CUSTOMER, param = "customerId", level = Level.WRITE, holder = Holder.CUSTOMER_KEY)
    @PostMapping
    public ResponseEntity<CreatedKey> create(@PathVariable UUID customerId, @RequestBody CreateRequest request,
                                             HttpServletRequest http, UriComponentsBuilder uri) {
        CreatedKey created = keys.create(customerId, request, http.getRemoteAddr());
        return ResponseEntity
                .created(uri.path("/api/v1/customers/{customerId}/api-keys/{keyId}")
                        .buildAndExpand(customerId, created.apiKey().id()).toUri())
                .cacheControl(CacheControl.noStore())
                .body(created);
    }

    /**
     * @param state          ACTIVE, DISABLED, EXPIRED or REVOKED
     * @param expiringWithin ISO-8601 duration such as P14D: keys that are not revoked and expire
     *                       within it, already expired ones included
     */
    @Access(type = ResourceType.CUSTOMER, param = "customerId", level = Level.READ, holder = Holder.CUSTOMER_KEY)
    @GetMapping
    public List<ApiKeyView> list(@PathVariable UUID customerId, @RequestParam(required = false) @Nullable UUID projectId,
                                 @RequestParam(required = false) @Nullable KeyState state,
                                 @RequestParam(required = false) @Nullable String expiringWithin) {
        return keys.list(customerId, projectId, state, expiringWithin);
    }

    @Access(type = ResourceType.API_KEY, param = "keyId", level = Level.READ, holder = Holder.CUSTOMER_KEY)
    @GetMapping("/{keyId}")
    public ApiKeyView get(@PathVariable UUID customerId, @PathVariable UUID keyId) {
        return keys.get(customerId, keyId);
    }

    /** Title, description, owner contact and address list; scope, level, project and expiry never change. */
    @Access(type = ResourceType.API_KEY, param = "keyId", level = Level.WRITE, holder = Holder.CUSTOMER_KEY)
    @PutMapping("/{keyId}")
    public ApiKeyView update(@PathVariable UUID customerId, @PathVariable UUID keyId,
                             @RequestBody UpdateRequest request, HttpServletRequest http) {
        return keys.update(customerId, keyId, request, http.getRemoteAddr());
    }

    /** Takes effect on the key's next request. Revoking a revoked key answers with its revocation. */
    @Access(type = ResourceType.API_KEY, param = "keyId", level = Level.WRITE, holder = Holder.CUSTOMER_KEY,
            whileDisabled = true)
    @PostMapping("/{keyId}/revoke")
    public ApiKeyView revoke(@PathVariable UUID customerId, @PathVariable UUID keyId,
                             @RequestBody RevokeRequest request, HttpServletRequest http) {
        return keys.revoke(customerId, keyId, request, http.getRemoteAddr());
    }

    /** Administration, refused authentications (throttled), newest first. */
    @Access(type = ResourceType.API_KEY, param = "keyId", level = Level.READ, holder = Holder.CUSTOMER_KEY)
    @GetMapping("/{keyId}/events")
    public List<KeyEventView> events(@PathVariable UUID customerId, @PathVariable UUID keyId,
                                     @RequestParam(defaultValue = "100") int limit) {
        return keys.events(customerId, keyId, limit);
    }
}
