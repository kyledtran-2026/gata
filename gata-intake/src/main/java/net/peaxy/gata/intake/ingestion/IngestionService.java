package net.peaxy.gata.intake.ingestion;

import net.peaxy.gata.intake.common.ObjectNames;
import net.peaxy.gata.intake.common.util.FileNames;
import net.peaxy.gata.intake.ingestion.model.DocType;
import net.peaxy.gata.intake.ingestion.model.DocumentRow;
import net.peaxy.gata.intake.ingestion.model.IngestRequest;
import net.peaxy.gata.intake.ingestion.model.ProjectRef;
import net.peaxy.gata.intake.ingestion.model.RunRow;
import net.peaxy.gata.intake.ingestion.model.RunStatus;
import net.peaxy.gata.intake.ingestion.model.SourceContent;
import net.peaxy.gata.intake.ingestion.model.StepStatus;
import net.peaxy.gata.intake.ingestion.model.UploadAction;
import net.peaxy.gata.intake.ingestion.model.UploadResult;
import net.peaxy.gata.intake.ingestion.model.VersionRow;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.ingestion.worker.RunQueue;
import net.peaxy.gata.intake.learning.LearningSessionRepository;
import net.peaxy.gata.intake.objectstore.ObjectKeys;
import net.peaxy.gata.intake.objectstore.ObjectStoreProperties;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import net.peaxy.gata.intake.objectstore.StoredObject;
import org.apache.tika.Tika;
import org.jspecify.annotations.Nullable;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The ingest path shared by uploads and syncs (source design, section 7), and run status.
 * Processing after ingest is done by the worker, which polls gata_ingestion_runs; nothing here
 * starts threads or sends events.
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
    private final RunQueue queue;
    private final LearningSessionRepository learning;

    public IngestionService(IngestionRepository repository, ObjectStoreService store, ObjectStoreProperties storeProps,
                            PlatformTransactionManager transactionManager, JsonMapper json, RunQueue queue,
                            LearningSessionRepository learning) {
        this.repository = repository;
        this.store = store;
        this.storeProps = storeProps;
        this.tx = new TransactionTemplate(transactionManager);
        this.json = json;
        this.queue = queue;
        this.learning = learning;
    }

    /**
     * Ingests an uploaded file into the project's upload source. The lowercased filename is the
     * external id, so an upload of the same name in any letter case reaches the same document. An
     * upload has no version token, so the file is always read and its hash decides.
     */
    public UploadResult upload(UUID projectId, MultipartFile file, boolean incrementRun) {
        ProjectRef project = project(projectId)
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
        UUID sourceId = repository.ensureUploadSource(projectId);
        IngestRequest request = new IngestRequest(sourceId, filename.toLowerCase(Locale.ROOT), filename, ext,
                null, null, null, null, null,
                () -> new SourceContent(file.getSize(), file::getInputStream, Map.of()),
                incrementRun, true);
        return ingest(project, request);
    }

    /**
     * Stores an item and registers a version and run according to the re-upload rules.
     *
     * <ol>
     *   <li>Check that GATA processes the item's type.</li>
     *   <li>If the item has a version token equal to the stored one, record the source fields and
     *       return {@code UNCHANGED} without reading the content.</li>
     *   <li>Open the content, check its detected type, and stream it to a staging key, computing
     *       SHA-256 on the way.</li>
     *   <li>In one transaction: find or create the document and lock it, apply the rules, copy the
     *       staged file to its version key, insert the version and run, make the document a sample
     *       of the project's open learning session when a run was created, and record the source
     *       fields.</li>
     *   <li>Delete the staged file.</li>
     * </ol>
     *
     * @throws ResponseStatusException for an unsupported type (415) or empty content (400)
     */
    public UploadResult ingest(ProjectRef project, IngestRequest request) {
        DocType docType = repository.findDocType(request.ext())
                .filter(DocType::hasSteps)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                        "Unsupported file type: ." + request.ext()));

        Optional<UploadResult> settled = request.versionToken() == null ? Optional.empty()
                : Optional.ofNullable(tx.execute(status -> settleWithoutContent(request).orElse(null)));
        if (settled.isPresent()) {
            return settled.get();
        }

        SourceContent content = request.content().get();
        Path spooled = null;
        String stagingKey = ObjectKeys.staging(storeProps.stagingPrefix(), UUID.randomUUID());
        try {
            StoredObject staged;
            String contentType;
            if (content.size() == SourceContent.UNKNOWN_SIZE) {
                Path file = spool(content, request.title());
                spooled = file;
                contentType = checkedType(docType, request, () -> Files.newInputStream(file), Files.size(file));
                staged = store.put(stagingKey, file, contentType);
            } else {
                contentType = checkedType(docType, request, content.content()::open, content.size());
                staged = store.put(stagingKey, () -> open(content), content.size(), contentType);
            }
            UploadResult result = registerWithRetry(project, request, contentType, staged, content.metadata());
            LOG.info("Ingest {} ({}) to project {}: {} (document {}, v{}, run {}{})", request.title(), request.externalId(),
                    project.projectId(), result.action(), result.documentId(), result.versionNo(), result.runNo(),
                    result.restored() ? ", restored" : "");
            return result;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + request.title(), e);
        } finally {
            deleteQuietly(stagingKey);
            if (spooled != null) {
                try {
                    Files.deleteIfExists(spooled);
                } catch (IOException e) {
                    LOG.warn("Could not delete temporary file {}: {}", spooled, e.getMessage());
                }
            }
        }
    }

    /** The project and its customer object names, if neither is soft deleted. */
    public Optional<ProjectRef> project(UUID projectId) {
        return repository.findActiveProject(projectId);
    }

    /** Extensions GATA processes; a sync ignores items of other types instead of failing them. */
    public Set<String> processableExtensions() {
        return repository.processableExtensions();
    }

    /** Status of a run with its step attempts, and the lane or paused service it waits for. */
    public RunStatus runStatus(UUID runId) {
        return repository.findRunStatus(runId)
                .map(queue::annotate)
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

    // ---------------------------------------------------------------- without content

    /**
     * Settles an item from its row alone, under the row lock: {@code SKIPPED} for a document
     * retired by hand that this request may not restore, {@code UNCHANGED} when the token matches.
     * Empty when the content has to be read (a new document, or a changed token).
     */
    private Optional<UploadResult> settleWithoutContent(IngestRequest request) {
        DocumentRow document = repository.lockDocument(request.sourceId(), request.externalId()).orElse(null);
        if (document == null) {
            return Optional.empty();
        }
        if (document.retiredByHand() && !request.restoreManual()) {
            return Optional.of(current(UploadAction.SKIPPED, document, false));
        }
        if (!request.versionToken().equals(document.versionToken())) {
            return Optional.empty();
        }
        boolean restored = restoreIfAllowed(document, request);
        repository.updateDocumentSource(document.id(), request.title(), request.link(), request.path(),
                parentId(request), request.versionToken());
        return Optional.of(current(UploadAction.UNCHANGED, document, restored));
    }

    // ---------------------------------------------------------------- registration

    /**
     * Two items that normalize to the same object name at the same moment can collide on the
     * object-name constraint; the second attempt sees the first one's row and picks another name.
     */
    private UploadResult registerWithRetry(ProjectRef project, IngestRequest request, String contentType,
                                           StoredObject staged, Map<String, Object> metadata) {
        for (int attempt = 1; ; attempt++) {
            try {
                return tx.execute(status -> register(project, request, contentType, staged, metadata));
            } catch (DuplicateKeyException e) {
                if (attempt >= MAX_ATTEMPTS) {
                    throw e;
                }
                LOG.info("Name collision registering {}, retrying", request.title());
            }
        }
    }

    private UploadResult register(ProjectRef project, IngestRequest request, String contentType, StoredObject staged,
                                  Map<String, Object> metadata) {
        boolean created = false;
        DocumentRow document = repository.lockDocument(request.sourceId(), request.externalId()).orElse(null);
        if (document == null) {
            repository.insertDocumentIfAbsent(project.projectId(), request.sourceId(), request.externalId(),
                    request.title(), request.ext(), freeObjectName(project.projectId(), request.title()));
            document = repository.lockDocument(request.sourceId(), request.externalId()).orElseThrow();
            created = true;
        }
        // Retired by hand while the content was being read: still not this request's to restore.
        if (document.retiredByHand() && !request.restoreManual()) {
            return current(UploadAction.SKIPPED, document, false);
        }

        VersionRow latestVersion = repository.latestVersion(document.id()).orElse(null);
        RunRow latestRun = latestVersion == null ? null : repository.latestRun(latestVersion.id()).orElse(null);
        UploadAction action = UploadDecision.decide(latestVersion, latestRun, staged.sha256(), request.incrementRun());
        // A source without tokens (uploads) uses the content hash, so the stored token always means something.
        String token = request.versionToken() == null ? staged.sha256() : request.versionToken();

        UploadResult result = switch (action) {
            case CREATED, NEW_VERSION -> {
                int versionNo = latestVersion == null ? 1 : latestVersion.versionNo() + 1;
                String sourceKey = ObjectKeys.source(project.customerObjectName(), project.projectObjectName(),
                        document.objectName(), versionNo, request.ext());
                // The object is written before the row that points to it is committed (design 4.4).
                store.copy(staged.key(), sourceKey);
                VersionRow version = repository.insertVersion(document.id(), versionNo, staged.sha256(), staged.size(),
                        contentType, sourceKey, token, request.modified(), json.writeValueAsString(metadata));
                // An item whose type changed is processed with the new type's steps from this version on.
                repository.updateDocumentExt(document.id(), request.ext());
                yield newRun(project, document, version, 1, request.ext(), action);
            }
            // A new run of an existing version keeps that version's type.
            case NEW_RUN -> newRun(project, document, latestVersion,
                    latestRun == null ? 1 : latestRun.runNo() + 1, document.fileExt(), action);
            case RETRIGGERED -> {
                repository.retrigger(latestRun.id());
                yield result(action, document, latestVersion, latestRun.id(), latestRun.runNo(),
                        latestRun.currentStep(), StepStatus.PENDING, false);
            }
            case EXISTING, IN_PROGRESS -> result(action, document, latestVersion, latestRun.id(), latestRun.runNo(),
                    latestRun.currentStep(), latestRun.stepStatus(), false);
            case UNCHANGED, SKIPPED -> throw new IllegalStateException(action + " is decided before the content is read");
        };

        boolean restored = restoreIfAllowed(document, request);
        repository.updateDocumentSource(document.id(), request.title(), request.link(), request.path(),
                parentId(request), token);
        if (created) {
            writeDocumentMeta(project, document);
        }
        return restored ? withRestored(result) : result;
    }

    /**
     * Inserts the run, and makes the document a sample of the project's open learning session. The
     * run copied the session's hold point, so it stops after parsing; a document that already was a
     * sample is pointed at this run, keeping a person's exclusion.
     */
    private UploadResult newRun(ProjectRef project, DocumentRow document, VersionRow version, int runNo, String ext,
                                UploadAction action) {
        String prefix = ObjectKeys.runPrefix(project.customerObjectName(), project.projectObjectName(),
                document.objectName(), version.versionNo(), runNo);
        RunRow run = repository.insertRun(version.id(), runNo, ext, prefix);
        learning.findOpen(project.projectId()).ifPresent(session -> {
            learning.addSample(session.id(), document.id(), false);
            LOG.info("Document {} is a sample of learning session {}", document.id(), session.id());
        });
        return result(action, document, version, run.id(), run.runNo(), run.currentStep(), run.stepStatus(), false);
    }

    /** The document's latest version and run, for outcomes that create neither. */
    private UploadResult current(UploadAction action, DocumentRow document, boolean restored) {
        VersionRow version = repository.latestVersion(document.id()).orElseThrow(
                () -> new IllegalStateException("Document " + document.id() + " has no version"));
        RunRow run = repository.latestRun(version.id()).orElse(null);
        return run == null
                ? new UploadResult(action, document.id(), version.id(), version.versionNo(), null, 0, version.sha256(),
                0, null, restored)
                : result(action, document, version, run.id(), run.runNo(), run.currentStep(), run.stepStatus(), restored);
    }

    /** UploadResult keeps the step as its id, which is also how JSON writes a Step. */
    private static UploadResult result(UploadAction action, DocumentRow document, VersionRow version, UUID runId,
                                       int runNo, Step currentStep, StepStatus status, boolean restored) {
        return new UploadResult(action, document.id(), version.id(), version.versionNo(), runId, runNo,
                version.sha256(), currentStep.id(), status, restored);
    }

    private static UploadResult withRestored(UploadResult r) {
        return new UploadResult(r.action(), r.documentId(), r.versionId(), r.versionNo(), r.runId(), r.runNo(),
                r.sha256(), r.currentStep(), r.stepStatus(), true);
    }

    /**
     * Restores a retired document the request may restore: any reason for an upload, MISSING or
     * PARENT for a sync, which lists the item and so proves it is back.
     */
    private boolean restoreIfAllowed(DocumentRow document, IngestRequest request) {
        if (document.retiredReason() == null) {
            return false;
        }
        if (!request.restoreManual() && !document.retiredReason().restoredBySync()) {
            return false;
        }
        return repository.restoreDocument(document.id());
    }

    /** The parent document, if the source has ingested it; attachments are listed after their parent. */
    private @Nullable UUID parentId(IngestRequest request) {
        return request.parentExternalId() == null ? null
                : repository.documentIdByExternalId(request.sourceId(), request.parentExternalId()).orElse(null);
    }

    /** The normalized stem, or the first free name-2, name-3, ... in the project. */
    private String freeObjectName(UUID projectId, String title) {
        String base = ObjectNames.normalize(FileNames.stem(title));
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
        meta.put("sourceId", document.sourceId().toString());
        meta.put("externalId", document.externalId());
        meta.put("written", Instant.now().toString());
        String key = ObjectKeys.meta(ObjectKeys.documentPrefix(project.customerObjectName(), project.projectObjectName(),
                document.objectName()));
        store.putBytes(key, json.writeValueAsBytes(meta), "application/json");
    }

    // ---------------------------------------------------------------- content

    @FunctionalInterface
    private interface Opener {
        InputStream open() throws IOException;
    }

    /**
     * Detects the type from the content (magic bytes) and checks it against the document type. The
     * name hint carries the item's extension even when its title has none (a Jira key, a page title).
     */
    private static String checkedType(DocType docType, IngestRequest request, Opener opener, long size) throws IOException {
        if (size <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "File is empty: " + request.title());
        }
        String hint = FileNames.extension(request.title()).equals(request.ext()) ? request.title() : "item." + request.ext();
        String contentType;
        try (InputStream in = new BufferedInputStream(opener.open())) {
            contentType = TIKA.detect(in, hint);
        }
        if (!docType.contentTypes().contains(contentType)) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    "Content of " + request.title() + " is " + contentType + ", which is not accepted for ." + request.ext());
        }
        return contentType;
    }

    /** Copies content of unknown length to a temporary file, whose length the object store upload needs. */
    private static Path spool(SourceContent content, String title) throws IOException {
        Path file = Files.createTempFile("gata-ingest-", ".tmp");
        try (InputStream in = content.content().open()) {
            Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
            return file;
        } catch (IOException e) {
            Files.deleteIfExists(file);
            throw new IOException("Cannot read " + title + ": " + e.getMessage(), e);
        } catch (RuntimeException e) {
            Files.deleteIfExists(file);
            throw e;
        }
    }

    private static InputStream open(SourceContent content) {
        try {
            return content.content().open();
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
