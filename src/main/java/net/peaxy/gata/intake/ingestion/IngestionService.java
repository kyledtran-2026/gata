package net.peaxy.gata.intake.ingestion;

import net.peaxy.gata.intake.common.ObjectNames;
import net.peaxy.gata.intake.common.util.FileNames;
import net.peaxy.gata.intake.ingestion.model.DocType;
import net.peaxy.gata.intake.ingestion.model.DocumentRow;
import net.peaxy.gata.intake.ingestion.model.ProjectRef;
import net.peaxy.gata.intake.ingestion.model.RunRow;
import net.peaxy.gata.intake.ingestion.model.RunStatus;
import net.peaxy.gata.intake.ingestion.model.StepStatus;
import net.peaxy.gata.intake.ingestion.model.UploadAction;
import net.peaxy.gata.intake.ingestion.model.UploadResult;
import net.peaxy.gata.intake.ingestion.model.VersionRow;
import net.peaxy.gata.intake.objectstore.ObjectKeys;
import net.peaxy.gata.intake.objectstore.ObjectStoreProperties;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import net.peaxy.gata.intake.objectstore.StoredObject;
import org.apache.tika.Tika;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Upload of documents (Phase 1 design, section 5) and run status. Processing after upload is done
 * by the worker, which polls gata_ingestion_runs; nothing here starts threads or sends events.
 */
@Service
public class IngestionService {

    private static final Logger LOG = LoggerFactory.getLogger(IngestionService.class);
    // The Tika facade is safe to share between threads.
    private static final Tika TIKA = new Tika();
    private static final int MAX_ATTEMPTS = 2;

    private final IngestionRepository repository;
    private final ObjectStoreService store;
    private final ObjectStoreProperties storeProps;
    private final TransactionTemplate tx;
    private final JsonMapper json;

    public IngestionService(IngestionRepository repository, ObjectStoreService store, ObjectStoreProperties storeProps,
                            PlatformTransactionManager transactionManager, JsonMapper json) {
        this.repository = repository;
        this.store = store;
        this.storeProps = storeProps;
        this.tx = new TransactionTemplate(transactionManager);
        this.json = json;
    }

    /**
     * Stores the file and registers a version and run according to the re-upload rules.
     *
     * <ol>
     *   <li>Validate the project, the extension, and the detected content type.</li>
     *   <li>Stream the file to a staging key, computing SHA-256 on the way.</li>
     *   <li>In one transaction: find or create the document and lock it, apply the rules, copy the
     *       staged file to its version key, and insert the version and run.</li>
     *   <li>Delete the staged file.</li>
     * </ol>
     */
    public UploadResult upload(UUID projectId, MultipartFile file, boolean incrementRun) {
        ProjectRef project = repository.findActiveProject(projectId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found"));

        String filename;
        try {
            filename = FileNames.filenameOnly(file.getOriginalFilename());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        String ext = FileNames.extension(filename);
        if (ext.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "File name must have an extension: " + file.getOriginalFilename());
        }
        DocType docType = repository.findDocType(ext)
                .filter(DocType::hasSteps)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported file type: ." + ext));
        if (file.getSize() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "File is empty: " + filename);
        }
        String contentType = detectContentType(file, filename);
        if (!docType.contentTypes().contains(contentType)) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    "Content of " + filename + " is " + contentType + ", which is not accepted for ." + ext);
        }

        String stagingKey = ObjectKeys.staging(storeProps.stagingPrefix(), UUID.randomUUID());
        StoredObject staged = store.put(stagingKey, () -> open(file), file.getSize(), contentType);
        try {
            UploadResult result = registerWithRetry(project, filename, ext, contentType, staged, incrementRun);
            LOG.info("Upload {} to project {}: {} (document {}, v{}, run {})", filename, projectId, result.action(),
                    result.documentId(), result.versionNo(), result.runNo());
            return result;
        } finally {
            deleteQuietly(stagingKey);
        }
    }

    /** Status of a run with its step attempts. */
    public RunStatus runStatus(UUID runId) {
        return repository.findRunStatus(runId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Run " + runId + " not found"));
    }

    /** Continues a FAILED run from its failed step. */
    public RunStatus retrigger(UUID runId) {
        RunStatus status = runStatus(runId);
        if (!repository.retrigger(runId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Run " + runId + " is " + status.stepStatus() + ", only FAILED runs can be retriggered");
        }
        return runStatus(runId);
    }

    // ---------------------------------------------------------------- registration

    /**
     * Two uploads of different files that normalize to the same object name at the same moment can
     * collide on the object-name constraint; the second attempt sees the first one's row and picks
     * another name.
     */
    private UploadResult registerWithRetry(ProjectRef project, String filename, String ext, String contentType,
                                           StoredObject staged, boolean incrementRun) {
        for (int attempt = 1; ; attempt++) {
            try {
                return tx.execute(status -> register(project, filename, ext, contentType, staged, incrementRun));
            } catch (DuplicateKeyException e) {
                if (attempt >= MAX_ATTEMPTS) {
                    throw e;
                }
                LOG.info("Name collision registering {}, retrying", filename);
            }
        }
    }

    private UploadResult register(ProjectRef project, String filename, String ext, String contentType,
                                  StoredObject staged, boolean incrementRun) {
        boolean created = false;
        DocumentRow document = repository.lockDocument(project.projectId(), filename).orElse(null);
        if (document == null) {
            repository.insertDocumentIfAbsent(project.projectId(), filename, ext, freeObjectName(project.projectId(), filename));
            document = repository.lockDocument(project.projectId(), filename).orElseThrow();
            created = true;
        }

        VersionRow latestVersion = repository.latestVersion(document.id()).orElse(null);
        RunRow latestRun = latestVersion == null ? null : repository.latestRun(latestVersion.id()).orElse(null);
        UploadAction action = UploadDecision.decide(latestVersion, latestRun, staged.sha256(), incrementRun);

        UploadResult result = switch (action) {
            case CREATED, NEW_VERSION -> {
                int versionNo = latestVersion == null ? 1 : latestVersion.versionNo() + 1;
                String sourceKey = ObjectKeys.source(project.customerObjectName(), project.projectObjectName(),
                        document.objectName(), versionNo, ext);
                // The object is written before the row that points to it is committed (design 4.4).
                store.copy(staged.key(), sourceKey);
                VersionRow version = repository.insertVersion(document.id(), versionNo, staged.sha256(), staged.size(),
                        contentType, sourceKey);
                yield newRun(project, document, version, 1, ext, action);
            }
            case NEW_RUN -> newRun(project, document, latestVersion,
                    latestRun == null ? 1 : latestRun.runNo() + 1, ext, action);
            case RETRIGGERED -> {
                repository.retrigger(latestRun.id());
                yield result(action, document, latestVersion, latestRun.id(), latestRun.runNo(),
                        latestRun.currentStep(), StepStatus.PENDING);
            }
            case EXISTING, IN_PROGRESS -> result(action, document, latestVersion, latestRun.id(), latestRun.runNo(),
                    latestRun.currentStep(), latestRun.stepStatus());
        };
        if (created) {
            writeDocumentMeta(project, document);
        }
        return result;
    }

    private UploadResult newRun(ProjectRef project, DocumentRow document, VersionRow version, int runNo, String ext,
                                UploadAction action) {
        String prefix = ObjectKeys.runPrefix(project.customerObjectName(), project.projectObjectName(),
                document.objectName(), version.versionNo(), runNo);
        RunRow run = repository.insertRun(version.id(), runNo, ext, prefix);
        return result(action, document, version, run.id(), run.runNo(), run.currentStep(), run.stepStatus());
    }

    private static UploadResult result(UploadAction action, DocumentRow document, VersionRow version, UUID runId,
                                       int runNo, int currentStep, StepStatus status) {
        return new UploadResult(action, document.id(), version.id(), version.versionNo(), runId, runNo,
                version.sha256(), currentStep, status);
    }

    /** The normalized stem, or the first free name-2, name-3, ... in the project. */
    private String freeObjectName(UUID projectId, String filename) {
        String base = ObjectNames.normalize(FileNames.stem(filename));
        Set<String> taken = repository.objectNamesLike(projectId, base);
        for (int n = 1; ; n++) {
            String candidate = ObjectNames.withSuffix(base, n);
            if (!taken.contains(candidate)) {
                return candidate;
            }
        }
    }

    private void writeDocumentMeta(ProjectRef project, DocumentRow document) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("type", "document");
        meta.put("id", document.id().toString());
        meta.put("name", document.originalFilename());
        meta.put("objectName", document.objectName());
        meta.put("written", Instant.now().toString());
        String key = ObjectKeys.meta(ObjectKeys.documentPrefix(project.customerObjectName(), project.projectObjectName(),
                document.objectName()));
        store.putBytes(key, json.writeValueAsBytes(meta), "application/json");
    }

    // ---------------------------------------------------------------- helpers

    /** Detects the type from the content (magic bytes), using the name only as a hint. */
    private static String detectContentType(MultipartFile file, String filename) {
        try (InputStream in = new BufferedInputStream(file.getInputStream())) {
            return TIKA.detect(in, filename);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read upload " + filename, e);
        }
    }

    private static InputStream open(MultipartFile file) {
        try {
            return file.getInputStream();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void deleteQuietly(String key) {
        try {
            store.delete(key);
        } catch (RuntimeException e) {
            // The purge job removes leftover staging objects.
            LOG.warn("Could not delete staging object {}: {}", key, e.getMessage());
        }
    }
}
