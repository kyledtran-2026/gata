package net.peaxy.gata.intake.sync;

import net.peaxy.gata.intake.release.ReleaseApiException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Creates, lists, revokes, and checks sync keys. A project has at most two active keys, so one can
 * replace the other without a gap: create the new key, move the installs, revoke the old one.
 */
@Service
public class SyncKeyService {

    static final int MAX_ACTIVE = 2;

    /** A new key; {@code key} is shown here once and never again. */
    public record CreatedKey(UUID id, String label, String prefix, Instant created, String key) {
    }

    private final SyncKeyRepository repository;
    private final SyncProperties props;
    private final TransactionTemplate tx;
    /** When each key's last_used_at was last written by this instance. */
    private final Map<UUID, Instant> touched = new ConcurrentHashMap<>();

    public SyncKeyService(SyncKeyRepository repository, SyncProperties props, TransactionTemplate tx) {
        this.repository = repository;
        this.props = props;
        this.tx = tx;
    }

    public CreatedKey create(UUID projectId, String label) {
        if (label == null || label.isBlank()) {
            throw new ReleaseApiException.Invalid("A sync key needs a label naming where it is used");
        }
        String key = SyncKeys.generate();
        SyncKeyRepository.KeyRow row = tx.execute(status -> {
            if (!repository.lockProject(projectId)) {
                throw new ReleaseApiException.ProjectNotFound(projectId);
            }
            if (repository.activeCount(projectId) >= MAX_ACTIVE) {
                throw new ReleaseApiException.InvalidState("Project " + projectId + " has " + MAX_ACTIVE
                        + " active sync keys; revoke one before creating another");
            }
            return repository.insert(projectId, label.strip(), SyncKeys.sha256(key), SyncKeys.prefix(key));
        });
        return new CreatedKey(row.id(), row.label(), row.prefix(), row.created(), key);
    }

    public List<SyncKeyRepository.KeyRow> list(UUID projectId) {
        return repository.list(projectId);
    }

    public void revoke(UUID projectId, UUID keyId) {
        if (!repository.revoke(projectId, keyId)) {
            throw new ReleaseApiException.InvalidState("Key " + keyId + " is not an active key of project " + projectId);
        }
        touched.remove(keyId);
    }

    /**
     * The key's principal when the token is an active key. Text that does not have a key's form is
     * refused without a lookup; a found key's last use is recorded at most once per resolution.
     */
    public Optional<SyncPrincipal> authenticate(String token) {
        if (!SyncKeys.looksLikeKey(token)) {
            return Optional.empty();
        }
        Optional<SyncPrincipal> principal = repository.findActive(SyncKeys.sha256(token));
        principal.ifPresent(p -> {
            Instant now = Instant.now();
            Instant last = touched.get(p.keyId());
            if (last == null || last.plus(props.lastUsedResolution()).isBefore(now)) {
                touched.put(p.keyId(), now);
                repository.touch(p.keyId());
            }
        });
        return principal;
    }
}
