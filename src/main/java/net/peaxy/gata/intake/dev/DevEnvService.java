package net.peaxy.gata.intake.dev;

import net.peaxy.gata.intake.objectstore.ObjectInfo;
import net.peaxy.gata.intake.objectstore.ObjectStoreException;
import net.peaxy.gata.intake.objectstore.ObjectStoreProperties;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Purges a customer or project from the database and the object store, and finds objects that
 * belong to nothing.
 *
 * <p>The database goes first, in its own transaction, and the objects after it commits. In the other
 * order a failed delete would leave rows pointing at files that are gone, which breaks the
 * application. In this order a failed cleanup leaves only unreferenced files, which the response
 * names and {@code DELETE /api/v1/dev/orphan-objects} removes later.
 */
@Service
@ConditionalOnBooleanProperty(name = "gata.dev.api-enabled")
public class DevEnvService {

    private static final Logger LOG = LoggerFactory.getLogger(DevEnvService.class);

    /**
     * @param objectStoreError why removing the objects failed; null when every object was removed. The
     *                         rows are deleted either way.
     */
    public record PurgeResult(String kind, UUID id, String name, int projects, int documents, int runs,
                              String objectPrefix, int objectsDeleted, @Nullable String objectStoreError) {
    }

    /** Folders in the bucket that no customer or project owns. */
    public record OrphanResult(List<String> folders, int objectsDeleted, boolean deleted) {
    }

    private final DevEnvRepository repository;
    private final ObjectStoreService store;
    private final ObjectStoreProperties props;

    public DevEnvService(DevEnvRepository repository, ObjectStoreService store, ObjectStoreProperties props) {
        this.repository = repository;
        this.store = store;
        this.props = props;
    }

    public PurgeResult purgeCustomer(UUID customerId) {
        return cleanUp("Customer", repository.purgeCustomer(customerId));
    }

    public PurgeResult purgeProject(UUID projectId) {
        return cleanUp("Project", repository.purgeProject(projectId));
    }

    /** The orphan folders; with {@code delete}, also removes them. */
    public OrphanResult orphans(boolean delete) {
        List<String> orphans = orphanFolders();
        int deleted = 0;
        if (delete) {
            for (String folder : orphans) {
                deleted += store.deletePrefix(folder);
            }
            LOG.warn("Dev API: deleted {} objects in {} orphan folder(s) {}", deleted, orphans.size(), orphans);
        }
        return new OrphanResult(orphans, deleted, delete);
    }

    // ---------------------------------------------------------------- helpers

    private PurgeResult cleanUp(String kind, DevEnvRepository.Purged p) {
        LOG.warn("Dev API: deleted {} {} ({}) with {} project(s), {} document(s), {} run(s); removing {}",
                kind.toLowerCase(), p.id(), p.name(), p.projects(), p.documents(), p.runs(), p.objectPrefix());
        int deleted = 0;
        String error = null;
        try {
            deleted += store.deletePrefix(p.objectPrefix());
            for (String key : p.exportKeys()) {
                store.delete(key);
                deleted++;
            }
        } catch (ObjectStoreException | IllegalArgumentException e) {
            error = e.getMessage();
            LOG.error("Dev API: rows of {} {} are deleted but objects under {} were not all removed: {}",
                    kind.toLowerCase(), p.id(), p.objectPrefix(), error);
        }
        return new PurgeResult(kind, p.id(), p.name(), p.projects(), p.documents(), p.runs(), p.objectPrefix(),
                deleted, error);
    }

    /**
     * Customer folders the database does not know, and project folders inside known customers that
     * the database does not know. Files at those levels (a customer's {@code _meta.json}) are not
     * folders and stay; the staging and export prefixes have their own cleanup.
     */
    private List<String> orphanFolders() {
        Set<String> known = repository.knownFolders();
        Set<String> orphans = new TreeSet<>();
        try (Stream<ObjectInfo> objects = store.list("")) {
            objects.map(ObjectInfo::key).forEach(key -> {
                String customer = folder(key, 0);
                if (customer == null || customer.equals(props.stagingPrefix()) || customer.equals(props.exportPrefix())) {
                    return;
                }
                if (!known.contains(customer)) {
                    orphans.add(customer);
                    return;
                }
                String project = folder(key, customer.length());
                if (project != null && !known.contains(customer + project)) {
                    orphans.add(customer + project);
                }
            });
        }
        return List.copyOf(orphans);
    }

    /** The folder segment of {@code key} starting at {@code from}, with its slash; null when the key is a file there. */
    private static @Nullable String folder(String key, int from) {
        int slash = key.indexOf('/', from);
        return slash > from ? key.substring(from, slash + 1) : null;
    }
}
