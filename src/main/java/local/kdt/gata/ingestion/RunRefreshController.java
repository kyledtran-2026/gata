package local.kdt.gata.ingestion;

import local.kdt.gata.ingestion.model.RunStatus;
import local.kdt.gata.ingestion.step.Refresh;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * {@code POST /api/v1/runs/{runId}/refresh?fromStep=25&mode=STALE}: re-runs a DONE or FAILED run
 * from {@code fromStep} with its document type's current step list, so steps added to the
 * pipeline since the run was created run too. STALE redoes descriptions written by another model
 * or prompt version, ALL redoes every description, FAILED only failed and missing ones. 202 with
 * the run status; 400 for a step after which nothing can be refreshed or that is not in the
 * document type's step list; 404 for an unknown run; 409 while the run is being worked on.
 */
@RestController
@RequestMapping("/api/v1/runs")
public class RunRefreshController {

    private final RunRefreshService service;

    public RunRefreshController(RunRefreshService service) {
        this.service = service;
    }

    @PostMapping("/{runId}/refresh")
    public ResponseEntity<RunStatus> refresh(@PathVariable UUID runId,
                                             @RequestParam(defaultValue = "25") int fromStep,
                                             @RequestParam(defaultValue = "STALE") Refresh.Mode mode) {
        return ResponseEntity.accepted().body(service.refresh(runId, fromStep, mode));
    }
}
