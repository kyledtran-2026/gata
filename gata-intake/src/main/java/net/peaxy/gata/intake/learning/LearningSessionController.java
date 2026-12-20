package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.learning.LearningSessionService.AnalyzeRequest;
import net.peaxy.gata.intake.learning.LearningSessionService.ApplyRequest;
import net.peaxy.gata.intake.learning.LearningSessionService.CloseResult;
import net.peaxy.gata.intake.learning.LearningSessionService.MoveRequest;
import net.peaxy.gata.intake.learning.LearningSessionService.ReportView;
import net.peaxy.gata.intake.learning.LearningSessionService.SamplesRequest;
import net.peaxy.gata.intake.learning.LearningSessionService.SessionView;
import net.peaxy.gata.intake.learning.LearningSessionService.StartRequest;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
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
import java.util.UUID;

/**
 * Learning sessions of a project. A session is project data: a project key may run one for its own
 * project, as it may set the project's hold. Profile ids in the apply body are checked against the
 * project's customer by the service, so a key cannot select another customer's profile.
 */
@RestController
@RequestMapping("/api/v1")
public class LearningSessionController {

    private final LearningSessionService service;

    public LearningSessionController(LearningSessionService service) {
        this.service = service;
    }

    /** 201: the session is COLLECTING and uploads stop after parsing. The body may be left out. */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @PostMapping("/projects/{projectId}/learning-sessions")
    public ResponseEntity<SessionView> start(@PathVariable UUID projectId,
                                             @RequestBody(required = false) StartRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.start(projectId, request));
    }

    /** The project's sessions, newest first. */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/projects/{projectId}/learning-sessions")
    public List<LearningSession> list(@PathVariable UUID projectId) {
        return service.list(projectId);
    }

    /** The session, its samples with their states, and the counts per state. */
    @Access(type = ResourceType.LEARNING_SESSION, param = "sessionId", level = Level.READ)
    @GetMapping("/learning-sessions/{sessionId}")
    public SessionView get(@PathVariable UUID sessionId) {
        return service.get(sessionId);
    }

    /** Adds documents of the project as samples, or includes excluded ones again. */
    @Access(type = ResourceType.LEARNING_SESSION, param = "sessionId", level = Level.WRITE)
    @PostMapping("/learning-sessions/{sessionId}/samples")
    public SessionView addSamples(@PathVariable UUID sessionId, @RequestBody SamplesRequest request) {
        return service.addSamples(sessionId, request);
    }

    /** Fixes the sample's group for the next analysis; {@code {"groupNo": null}} lets analysis decide again. */
    @Access(type = ResourceType.LEARNING_SESSION, param = "sessionId", level = Level.WRITE)
    @PutMapping("/learning-sessions/{sessionId}/samples/{documentId}")
    public SessionView moveSample(@PathVariable UUID sessionId, @PathVariable UUID documentId,
                                  @RequestBody MoveRequest request) {
        return service.moveSample(sessionId, documentId, request);
    }

    /** Excludes the sample from analysis; it stays in the session's record. */
    @Access(type = ResourceType.LEARNING_SESSION, param = "sessionId", level = Level.WRITE)
    @DeleteMapping("/learning-sessions/{sessionId}/samples/{documentId}")
    public SessionView excludeSample(@PathVariable UUID sessionId, @PathVariable UUID documentId) {
        return service.excludeSample(sessionId, documentId);
    }

    /** 202: the session is ANALYZING; poll the session or the report. The body may be left out. */
    @Access(type = ResourceType.LEARNING_SESSION, param = "sessionId", level = Level.WRITE)
    @PostMapping("/learning-sessions/{sessionId}/analyze")
    public ResponseEntity<SessionView> analyze(@PathVariable UUID sessionId,
                                               @RequestBody(required = false) AnalyzeRequest request) {
        return ResponseEntity.accepted().body(service.analyze(sessionId, request));
    }

    /** The last finished analysis: groups, exclusions, warnings, and every proposal with its evidence. */
    @Access(type = ResourceType.LEARNING_SESSION, param = "sessionId", level = Level.READ)
    @GetMapping("/learning-sessions/{sessionId}/report")
    public ReportView report(@PathVariable UUID sessionId) {
        return service.report(sessionId);
    }

    /** Ends the session and clears the hold; {@code release=false} leaves the held runs held. */
    @Access(type = ResourceType.LEARNING_SESSION, param = "sessionId", level = Level.WRITE)
    @PostMapping("/learning-sessions/{sessionId}/cancel")
    public CloseResult cancel(@PathVariable UUID sessionId, @RequestParam(defaultValue = "true") boolean release) {
        return service.cancel(sessionId, release);
    }

    /** Sets the candidates, clears the hold, and releases the held runs. */
    @Access(type = ResourceType.LEARNING_SESSION, param = "sessionId", level = Level.WRITE)
    @PostMapping("/learning-sessions/{sessionId}/apply")
    public CloseResult apply(@PathVariable UUID sessionId, @RequestBody ApplyRequest request) {
        return service.apply(sessionId, request);
    }
}
