package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.ingestion.IngestionRepository;
import net.peaxy.gata.intake.ingestion.model.ProjectRef;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsRepository;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsRepository.Settings;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsService;
import net.peaxy.gata.intake.ingestion.step.Step;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Learning sessions: a project's attempt to choose its extraction profiles from sample documents
 * (claude/extraction-learning-plan.md, stage 4).
 *
 * <p>A session owns the project's hold point while it is open. Starting one sets the hold to
 * {@link Step#PARSE_MINERU}, so documents uploaded from then on stop after parsing; those uploads
 * become samples ({@code IngestionService} adds them), and parsed documents already in the project
 * can be added. Applying sets the chosen profiles as the project's candidates, clears the hold and
 * releases the held runs, which continue at their next step without parsing again. Cancelling
 * clears the hold and, unless asked not to, releases the runs too. Both happen in one transaction,
 * so the hold and the session cannot disagree. While a session is open,
 * {@link IngestionSettingsService} refuses to change the hold.
 *
 * <p>Session-changing calls lock the session row first, so two requests on one session run one
 * after the other and each sees the status the other left.
 */
@Service
public class LearningSessionService {

    private static final Logger LOG = LoggerFactory.getLogger(LearningSessionService.class);

    /** Used when a start names no method; the deterministic generator needs no model server. */
    static final ProposalMethod DEFAULT_METHOD = ProposalMethod.DETERMINISTIC;

    /** @param method how proposals are made; null for {@link #DEFAULT_METHOD} */
    public record StartRequest(@Nullable ProposalMethod method) {
    }

    /** @param documentIds documents of the session's project */
    public record SamplesRequest(@Nullable List<UUID> documentIds) {
    }

    /** @param candidateProfileIds profile versions visible to the project's customer */
    public record ApplyRequest(@Nullable List<UUID> candidateProfileIds) {
    }

    /** How many samples are in each state. */
    public record SampleCounts(int waiting, int parsed, int failed, int excluded) {

        static SampleCounts of(List<LearningSample> samples) {
            int waiting = 0;
            int parsed = 0;
            int failed = 0;
            int excluded = 0;
            for (LearningSample s : samples) {
                switch (s.state()) {
                    case WAITING -> waiting++;
                    case PARSED -> parsed++;
                    case FAILED -> failed++;
                    case EXCLUDED -> excluded++;
                }
            }
            return new SampleCounts(waiting, parsed, failed, excluded);
        }
    }

    /** A session with its samples in the order they were added. */
    public record SessionView(LearningSession session, SampleCounts counts, List<LearningSample> samples) {
    }

    /** @param runsReleased runs of the project that lost their hold point; 0 when not released */
    public record CloseResult(SessionView session, int runsReleased) {
    }

    private final LearningSessionRepository sessions;
    private final IngestionRepository ingestion;
    private final IngestionSettingsRepository settings;
    private final IngestionSettingsService settingsService;

    public LearningSessionService(LearningSessionRepository sessions, IngestionRepository ingestion,
                                  IngestionSettingsRepository settings, IngestionSettingsService settingsService) {
        this.sessions = sessions;
        this.ingestion = ingestion;
        this.settings = settings;
        this.settingsService = settingsService;
    }

    /**
     * Opens a session in COLLECTING and sets the project's hold to {@code parse_mineru}. A hold the
     * project had is replaced: the session owns it from now on.
     *
     * @throws LearningException.Conflict the project already has an open session
     */
    @Transactional
    public SessionView start(UUID projectId, @Nullable StartRequest request) {
        project(projectId);
        ProposalMethod method = request == null || request.method() == null ? DEFAULT_METHOD : request.method();
        UUID sessionId = sessions.insertOpen(projectId, LearningSessionKind.EXTRACTION_PROFILE, method)
                .orElseThrow(() -> new LearningException.Conflict("Project " + projectId
                        + " already has an open learning session"
                        + sessions.findOpen(projectId).map(s -> " (" + s.id() + ", " + s.status() + ")").orElse("")
                        + "; apply or cancel it first"));
        settings.saveHold(projectId, Step.PARSE_MINERU);
        LOG.info("Project {}: learning session {} started ({}), hold after {}", projectId, sessionId, method,
                Step.PARSE_MINERU);
        return view(sessionId);
    }

    /** The project's sessions, newest first, without their samples. */
    @Transactional(readOnly = true)
    public List<LearningSession> list(UUID projectId) {
        project(projectId);
        return sessions.list(projectId);
    }

    @Transactional(readOnly = true)
    public SessionView get(UUID sessionId) {
        sessions.find(sessionId).orElseThrow(() -> LearningException.NotFound.session(sessionId));
        return view(sessionId);
    }

    /**
     * Adds documents of the project as samples. A document that already is a sample is pointed at
     * its newest run and included again if a person had excluded it. A document still parsing is
     * accepted and waits; one with no parsing step (an image) is excluded at once.
     *
     * @throws LearningException.Invalid  no ids, a null id, or a document of another project
     * @throws LearningException.Conflict the session is closed
     */
    @Transactional
    public SessionView addSamples(UUID sessionId, SamplesRequest request) {
        List<UUID> requested = request == null || request.documentIds() == null ? List.of() : request.documentIds();
        if (requested.isEmpty()) {
            throw new LearningException.Invalid("documentIds must name at least one document");
        }
        // Not requested.contains(null): immutable lists throw on a null query.
        if (requested.stream().anyMatch(Objects::isNull)) {
            throw new LearningException.Invalid("documentIds must not contain null");
        }
        List<UUID> ids = List.copyOf(new LinkedHashSet<>(requested));
        LearningSession session = requireOpen(lock(sessionId));
        List<UUID> foreign = sessions.notInProject(session.projectId(), ids);
        if (!foreign.isEmpty()) {
            throw new LearningException.Invalid("Not documents of project " + session.projectId() + ": " + foreign);
        }
        ids.forEach(id -> sessions.addSample(sessionId, id, true));
        LOG.info("Learning session {}: {} samples added", sessionId, ids.size());
        return view(sessionId);
    }

    /**
     * Leaves a sample out of analysis. It stays in the session's record with the reason
     * {@code EXCLUDED_BY_USER}; adding it again includes it.
     *
     * @throws LearningException.NotFound the document is not a sample of the session
     * @throws LearningException.Conflict the session is closed
     */
    @Transactional
    public SessionView excludeSample(UUID sessionId, UUID documentId) {
        requireOpen(lock(sessionId));
        if (!sessions.exclude(sessionId, documentId, SampleExclusion.EXCLUDED_BY_USER)) {
            throw new LearningException.NotFound("Document " + documentId + " is not a sample of learning session "
                    + sessionId);
        }
        LOG.info("Learning session {}: sample {} excluded", sessionId, documentId);
        return view(sessionId);
    }

    /**
     * Ends the session without choosing profiles and clears the hold. With {@code release} the held
     * runs continue with the candidates the project already has; without it they stay held until
     * released by hand ({@code POST /projects/{id}/ingestion/release}), while new uploads no longer stop.
     *
     * @throws LearningException.Conflict the session is closed
     */
    @Transactional
    public CloseResult cancel(UUID sessionId, boolean release) {
        LearningSession session = requireOpen(lock(sessionId));
        close(session, LearningStatus.CANCELLED);
        settings.saveHold(session.projectId(), null);
        int released = release ? ingestion.releaseProject(session.projectId()) : 0;
        LOG.info("Learning session {} cancelled; hold cleared, {} runs released", sessionId, released);
        return new CloseResult(view(sessionId), released);
    }

    /**
     * Sets the given profiles as the project's candidates, clears the hold, releases every held run,
     * and closes the session as APPLIED. The candidates are checked as the settings PUT checks them:
     * visible to the customer, at most {@link IngestionSettingsService#MAX_CANDIDATES}, duplicates
     * ignored.
     *
     * @throws LearningException.Invalid  no candidate profiles
     * @throws LearningException.NotReady an analysis is running
     * @throws LearningException.Conflict the session is closed
     */
    @Transactional
    public CloseResult apply(UUID sessionId, ApplyRequest request) {
        List<UUID> requested = request == null || request.candidateProfileIds() == null ? List.of()
                : request.candidateProfileIds();
        if (requested.isEmpty()) {
            throw new LearningException.Invalid("candidateProfileIds must name at least one profile");
        }
        LearningSession session = requireOpen(lock(sessionId));
        if (session.status() == LearningStatus.ANALYZING) {
            throw new LearningException.NotReady("Learning session " + sessionId
                    + " is being analyzed; apply once the analysis has finished");
        }
        ProjectRef project = project(session.projectId());
        List<UUID> candidates = settingsService.checkedCandidates(project.customerId(), requested);
        close(session, LearningStatus.APPLIED);
        settings.save(session.projectId(), new Settings(null, candidates));
        int released = ingestion.releaseProject(session.projectId());
        LOG.info("Learning session {} applied: candidate profiles {}, hold cleared, {} runs released", sessionId,
                candidates, released);
        return new CloseResult(view(sessionId), released);
    }

    // ---------------------------------------------------------------- helpers

    private void close(LearningSession session, LearningStatus to) {
        // The row is locked, so the status read with the lock is still the status.
        if (!sessions.transition(session.id(), session.status(), to, null)) {
            throw new IllegalStateException("Learning session " + session.id() + " left " + session.status()
                    + " while locked");
        }
    }

    private LearningSession lock(UUID sessionId) {
        return sessions.lock(sessionId).orElseThrow(() -> LearningException.NotFound.session(sessionId));
    }

    private static LearningSession requireOpen(LearningSession session) {
        if (!session.open()) {
            throw new LearningException.Conflict("Learning session " + session.id() + " is " + session.status()
                    + "; start a new session to learn again");
        }
        return session;
    }

    private ProjectRef project(UUID projectId) {
        return ingestion.findActiveProject(projectId).orElseThrow(() -> LearningException.NotFound.project(projectId));
    }

    private SessionView view(UUID sessionId) {
        LearningSession session = sessions.find(sessionId)
                .orElseThrow(() -> LearningException.NotFound.session(sessionId));
        List<LearningSample> samples = sessions.samples(sessionId);
        return new SessionView(session, SampleCounts.of(samples), samples);
    }
}
