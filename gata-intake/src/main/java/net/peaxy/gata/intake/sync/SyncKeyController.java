package net.peaxy.gata.intake.sync;

import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.AccessPolicy.Holder;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Sync key administration, under admin API keys. Creating and revoking sync keys mints and ends
 * credentials, so it needs a customer key (decision D4); a project key may list them.
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/sync-keys")
public class SyncKeyController {

    private final SyncKeyService keys;

    public SyncKeyController(SyncKeyService keys) {
        this.keys = keys;
    }

    public record CreateRequest(String label) {
    }

    /** 201 with the key text, which is shown only here. */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE, holder = Holder.CUSTOMER_KEY)
    @PostMapping
    public ResponseEntity<SyncKeyService.CreatedKey> create(@PathVariable UUID projectId, @RequestBody CreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(keys.create(projectId, request.label()));
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping
    public List<SyncKeyRepository.KeyRow> list(@PathVariable UUID projectId) {
        return keys.list(projectId);
    }

    /** Revokes the key; its next request gets 401. */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE, holder = Holder.CUSTOMER_KEY,
            whileDisabled = true)
    @DeleteMapping("/{keyId}")
    public ResponseEntity<Void> revoke(@PathVariable UUID projectId, @PathVariable UUID keyId) {
        keys.revoke(projectId, keyId);
        return ResponseEntity.noContent().build();
    }
}
