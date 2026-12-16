package net.peaxy.gata.intake.source;

import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import net.peaxy.gata.intake.source.SourceApi.DocumentState;
import net.peaxy.gata.intake.source.SourceApi.Purged;
import net.peaxy.gata.intake.source.SourceApi.SourceRequest;
import net.peaxy.gata.intake.source.SourceApi.SourceView;
import net.peaxy.gata.intake.source.SourceApi.SyncStarted;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Sources, syncs, and the lifecycle of documents (source design, section 8). */
@RestController
@RequestMapping("/api/v1")
public class SourceController {

    private static final int MAX_SYNCS = 100;

    private final SourceService sources;
    private final SyncService syncs;
    private final SourceRepository repository;
    private final DocumentLifecycleService documents;

    public SourceController(SourceService sources, SyncService syncs, SourceRepository repository,
                            DocumentLifecycleService documents) {
        this.sources = sources;
        this.syncs = syncs;
        this.repository = repository;
        this.documents = documents;
    }

    // ---------------------------------------------------------------- sources

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/projects/{projectId}/sources")
    public List<SourceView> list(@PathVariable UUID projectId) {
        return sources.list(projectId);
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @PostMapping("/projects/{projectId}/sources")
    public ResponseEntity<SourceView> create(@PathVariable UUID projectId, @RequestBody SourceRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(sources.create(projectId, request));
    }

    @Access(type = ResourceType.SOURCE, param = "sourceId", level = Level.READ)
    @GetMapping("/sources/{sourceId}")
    public SourceView get(@PathVariable UUID sourceId) {
        return sources.get(sourceId);
    }

    @Access(type = ResourceType.SOURCE, param = "sourceId", level = Level.WRITE)
    @PutMapping("/sources/{sourceId}")
    public SourceView update(@PathVariable UUID sourceId, @RequestBody SourceRequest request) {
        return sources.update(sourceId, request);
    }

    /** 200 with the number of documents retired as MANUAL. */
    @Access(type = ResourceType.SOURCE, param = "sourceId", level = Level.WRITE)
    @DeleteMapping("/sources/{sourceId}")
    public Map<String, Integer> delete(@PathVariable UUID sourceId) {
        return Map.of("retiredDocuments", sources.delete(sourceId));
    }

    // ---------------------------------------------------------------- syncs

    /**
     * 202: the sync runs in the background; follow it with GET /syncs/{syncId}.
     *
     * @param allowRetire "all" lifts the retirement limit for this sync
     */
    @Access(type = ResourceType.SOURCE, param = "sourceId", level = Level.WRITE)
    @PostMapping("/sources/{sourceId}/sync")
    public ResponseEntity<SyncStarted> sync(@PathVariable UUID sourceId,
                                            @RequestParam(required = false) @Nullable String allowRetire) {
        boolean all = switch (allowRetire == null ? "" : allowRetire) {
            case "" -> false;
            case "all" -> true;
            default -> throw new SourceException.Misconfigured("allowRetire must be \"all\" or left out, not " + allowRetire);
        };
        return ResponseEntity.accepted().body(new SyncStarted(syncs.startNow(sourceId, all), sourceId));
    }

    @Access(type = ResourceType.SOURCE, param = "sourceId", level = Level.READ)
    @GetMapping("/sources/{sourceId}/syncs")
    public List<SyncRow> syncs(@PathVariable UUID sourceId, @RequestParam(defaultValue = "20") int limit) {
        sources.require(sourceId);
        return repository.syncs(sourceId, Math.clamp(limit, 1, MAX_SYNCS));
    }

    @Access(type = ResourceType.SYNC, param = "syncId", level = Level.READ)
    @GetMapping("/syncs/{syncId}")
    public SyncRow syncStatus(@PathVariable UUID syncId) {
        return repository.findSync(syncId).orElseThrow(() -> new SourceException.SyncNotFound(syncId));
    }

    // ---------------------------------------------------------------- documents

    @Access(type = ResourceType.DOCUMENT, param = "documentId", level = Level.WRITE)
    @PostMapping("/documents/{documentId}/retire")
    public DocumentState retire(@PathVariable UUID documentId) {
        return documents.retire(documentId);
    }

    @Access(type = ResourceType.DOCUMENT, param = "documentId", level = Level.WRITE)
    @PostMapping("/documents/{documentId}/restore")
    public DocumentState restore(@PathVariable UUID documentId) {
        return documents.restore(documentId);
    }

    /** Deletes the document, its attachments, and their versions, runs and objects. */
    @Access(type = ResourceType.DOCUMENT, param = "documentId", level = Level.WRITE)
    @DeleteMapping("/documents/{documentId}")
    public Purged purge(@PathVariable UUID documentId) {
        return documents.purge(documentId);
    }
}
