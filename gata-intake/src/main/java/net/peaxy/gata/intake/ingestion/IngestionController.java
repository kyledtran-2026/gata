package net.peaxy.gata.intake.ingestion;

import net.peaxy.gata.intake.ingestion.model.RunStatus;
import net.peaxy.gata.intake.ingestion.model.UploadResult;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.UUID;

/**
 * Upload and run endpoints (Phase 1 design, section 10). Errors are thrown as
 * ResponseStatusException and rendered as RFC 9457 problem details.
 */
@RestController
@RequestMapping("/api/v1")
public class IngestionController {

    private final IngestionService service;

    public IngestionController(IngestionService service) {
        this.service = service;
    }

    /**
     * 201 CREATED / NEW_VERSION / NEW_RUN, 200 EXISTING, 202 RETRIGGERED, 409 IN_PROGRESS.
     * The body is the UploadResult in every case, so a client can follow the run. An upload has no
     * version token and may restore a document retired by hand, so it never ends UNCHANGED or SKIPPED.
     */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @PostMapping(value = "/projects/{projectId}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<UploadResult> upload(@PathVariable UUID projectId,
                                               @RequestPart("file") MultipartFile file,
                                               @RequestParam(defaultValue = "false") boolean incrementRun) {
        UploadResult result = service.upload(projectId, file, incrementRun);
        HttpStatus status = switch (result.action()) {
            case CREATED, NEW_VERSION, NEW_RUN -> HttpStatus.CREATED;
            case EXISTING, UNCHANGED, SKIPPED -> HttpStatus.OK;
            case RETRIGGERED -> HttpStatus.ACCEPTED;
            case IN_PROGRESS -> HttpStatus.CONFLICT;
        };
        return ResponseEntity.status(status).body(result);
    }

    @Access(type = ResourceType.RUN, param = "runId", level = Level.READ)
    @GetMapping("/runs/{runId}")
    public RunStatus run(@PathVariable UUID runId) {
        return service.runStatus(runId);
    }

    @Access(type = ResourceType.RUN, param = "runId", level = Level.WRITE)
    @PostMapping("/runs/{runId}/retrigger")
    public ResponseEntity<RunStatus> retrigger(@PathVariable UUID runId) {
        return ResponseEntity.accepted().body(service.retrigger(runId));
    }
}
