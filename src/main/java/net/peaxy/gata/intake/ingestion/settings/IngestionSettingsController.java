package net.peaxy.gata.intake.ingestion.settings;

import net.peaxy.gata.intake.ingestion.model.RunStatus;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsService.DocumentProfileRequest;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsService.DocumentProfileResponse;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsService.IngestionOverview;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsService.ReleaseResult;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsService.SettingsResponse;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsService.UpdateRequest;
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

import java.util.UUID;

/** Project ingestion settings, the hold workflow, releasing runs, and a document's own extraction profile. */
@RestController
@RequestMapping("/api/v1")
public class IngestionSettingsController {

    private final IngestionSettingsService service;

    public IngestionSettingsController(IngestionSettingsService service) {
        this.service = service;
    }

    @GetMapping("/projects/{projectId}/ingestion-settings")
    public SettingsResponse get(@PathVariable UUID projectId) {
        return service.get(projectId);
    }

    /** Replaces the hold and the candidate profiles; null removes the hold, null or [] the candidates. */
    @PutMapping("/projects/{projectId}/ingestion-settings")
    public SettingsResponse update(@PathVariable UUID projectId, @RequestBody UpdateRequest request) {
        return service.update(projectId, request);
    }

    /** Settings and how many documents are held, in progress, failed, and completed. */
    @GetMapping("/projects/{projectId}/ingestion")
    public IngestionOverview overview(@PathVariable UUID projectId) {
        return service.overview(projectId);
    }

    /** 202: held runs continue; by default the project stops holding new uploads too. */
    @PostMapping("/projects/{projectId}/ingestion/release")
    public ResponseEntity<ReleaseResult> releaseProject(@PathVariable UUID projectId,
                                                        @RequestParam(defaultValue = "true") boolean clearHold) {
        return ResponseEntity.accepted().body(service.releaseProject(projectId, clearHold));
    }

    /** 202: this run continues past its hold point. */
    @PostMapping("/runs/{runId}/release")
    public ResponseEntity<RunStatus> releaseRun(@PathVariable UUID runId) {
        return ResponseEntity.accepted().body(service.releaseRun(runId));
    }

    /** The document's own profile; {@code profile} is null when the project's candidates decide. */
    @GetMapping("/documents/{documentId}/extraction-profile")
    public DocumentProfileResponse documentProfile(@PathVariable UUID documentId) {
        return service.documentProfile(documentId);
    }

    /** Overrides the project's candidates for this document's runs that have not yet recorded a profile. */
    @PutMapping("/documents/{documentId}/extraction-profile")
    public DocumentProfileResponse setDocumentProfile(@PathVariable UUID documentId,
                                                      @RequestBody DocumentProfileRequest request) {
        return service.setDocumentProfile(documentId, request);
    }

    /** 204: the project's candidates decide this document's profile again. */
    @DeleteMapping("/documents/{documentId}/extraction-profile")
    public ResponseEntity<Void> clearDocumentProfile(@PathVariable UUID documentId) {
        service.clearDocumentProfile(documentId);
        return ResponseEntity.noContent().build();
    }
}
