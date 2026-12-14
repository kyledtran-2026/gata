package net.peaxy.gata.intake.source;

import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import net.peaxy.gata.intake.source.DocumentLifecycleRepository.DocumentRef;
import net.peaxy.gata.intake.source.SourceApi.DocumentState;
import net.peaxy.gata.intake.source.SourceApi.Purged;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

/**
 * Retiring, restoring and purging one document through the API (source design, section 5).
 * Retiring and restoring change only the status; the status trigger makes the document's chunks
 * and vectors unsearchable or searchable in the same transaction, and nothing is reprocessed.
 */
@Service
public class DocumentLifecycleService {

    private static final Logger LOG = LoggerFactory.getLogger(DocumentLifecycleService.class);

    private final DocumentLifecycleRepository documents;
    private final SourceRepository sources;
    private final ObjectStoreService store;
    private final TransactionTemplate tx;

    public DocumentLifecycleService(DocumentLifecycleRepository documents, SourceRepository sources,
                                    ObjectStoreService store, PlatformTransactionManager transactionManager) {
        this.documents = documents;
        this.sources = sources;
        this.store = store;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** Retires the document as MANUAL, so no sync brings it back, and its attachments as PARENT. */
    public DocumentState retire(UUID documentId) {
        return tx.execute(status -> {
            require(documentId, true);
            documents.retireManual(documentId);
            int children = sources.retireDescendants(List.of(documentId));
            LOG.info("Document {} retired by hand; {} attachments retired with it", documentId, children);
            return state(documentId, children);
        });
    }

    /** Makes the document active again whatever its reason, with the attachments retired because of it. */
    public DocumentState restore(UUID documentId) {
        return tx.execute(status -> {
            DocumentRef doc = require(documentId, true);
            if (doc.retiredReason() == null) {
                return state(documentId, 0);
            }
            documents.restore(documentId);
            int children = sources.restoreDescendants(List.of(documentId));
            LOG.info("Document {} restored; {} attachments restored with it", documentId, children);
            return state(documentId, children);
        });
    }

    /**
     * Deletes the document, its attachments, and all their versions, runs and objects. The rows go
     * in one transaction; the objects after it commits, so a failed delete leaves nothing pointing
     * at missing objects. Objects left behind by a failure belong to nothing, and the development
     * cleanup removes them.
     */
    public Purged purge(UUID documentId) {
        record Deleted(int documents, int runs, List<String> prefixes) {
        }
        Deleted deleted = tx.execute(status -> {
            DocumentRef doc = require(documentId, true);
            int[] runs = documents.lockRuns(documentId);
            if (runs[1] > 0) {
                throw new SourceException.RunsInProgress(documentId, runs[1]);
            }
            List<String> prefixes = documents.objectPrefixes(doc);
            return new Deleted(documents.delete(documentId), runs[0], prefixes);
        });
        int objects = 0;
        for (String prefix : deleted.prefixes()) {
            try {
                objects += store.deletePrefix(prefix);
            } catch (RuntimeException e) {
                LOG.warn("Document {} purged, but objects under {} could not be deleted: {}", documentId, prefix, e.getMessage());
            }
        }
        LOG.info("Document {} purged: {} documents, {} runs, {} objects", documentId, deleted.documents(), deleted.runs(), objects);
        return new Purged(documentId, deleted.documents(), deleted.runs(), objects, deleted.prefixes());
    }

    private DocumentRef require(UUID documentId, boolean lock) {
        return documents.find(documentId, lock).orElseThrow(() -> new SourceException.DocumentNotFound(documentId));
    }

    private DocumentState state(UUID documentId, int descendantsChanged) {
        DocumentRef doc = require(documentId, false);
        return new DocumentState(documentId, doc.status(), doc.retiredReason(), doc.retiredAt(), descendantsChanged);
    }
}
