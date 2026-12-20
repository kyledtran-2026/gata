package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.ingestion.IngestionRepository;
import net.peaxy.gata.intake.ingestion.model.ProjectRef;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsRepository;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsRepository.Settings;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsService;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.learning.LearningSessionRepository.Placement;
import net.peaxy.gata.intake.learning.LearningSessionRepository.ProposalRow;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Learning sessions: a project's attempt to choose its extraction profiles from sample documents
 * (claude/extraction-learning-plan.md, stages 4 and 5).
 *
 * <p>A session owns the project's hold point while it is open. Starting one sets the hold to
 * {@link Step#PARSE_AUTHORED}, the last parsing step, so documents uploaded from then on stop after
 * parsing, whichever parsing step their type has (a run waits when its next step comes after the
 * hold: a PDF after {@code parse_mineru}, a Markdown or CSV file after {@code parse_authored}, an
 * image after upload, since it has no parsing step); those uploads
 * become samples ({@code IngestionService} adds them), and parsed documents already in the project
 * can be added. Analyzing moves the session to ANALYZING, where {@link LearningJobRunner} picks it
 * up, groups the samples and makes proposals; the session is then PROPOSED, and may be analyzed
 * again after samples are added, excluded or moved between groups. Applying sets the chosen profiles
 * as the project's candidates, clears the hold and releases the held runs, which continue at their
 * next step without parsing again. Cancelling clears the hold and, unless asked not to, releases the
 * runs too. Both happen in one transaction, so the hold and the session cannot disagree. While a
 * session is open, {@link IngestionSettingsService} refuses to change the hold.
 *
 * <p>Session-changing calls lock the session row first, so two requests on one session run one
 * after the other and each sees the status the other left.
 */
@Service
public class LearningSessionService {

    /**
     * The hold a session sets: the last parsing step. Holding at {@code parse_mineru} would stop an
     * authored file before its own parsing step ({@code parse_authored}, 210, comes after 200), and
     * it would never become a parsed sample.
     */
    static final Step HOLD = Step.PARSE_AUTHORED;

    private static final Logger LOG = LoggerFactory.getLogger(LearningSessionService.class);

    /** Analysis needs two parsed samples: one sample is a family of one, with nothing to compare. */
    static final int MIN_PARSED_TO_ANALYZE = 2;

    /** @param method how proposals are made; null for gata.learning.default-method */
    public record StartRequest(@Nullable ProposalMethod method) {
    }

    /** @param method how proposals are made this time; null for the session's method */
    public record AnalyzeRequest(@Nullable ProposalMethod method) {
    }

    /** @param documentIds documents of the session's project */
    public record SamplesRequest(@Nullable List<UUID> documentIds) {
    }

    /**
     * @param groupNo a group of the last analysis to join, or a number no group has to start one of
     *                the sample's own; null to let analysis decide again
     */
    public record MoveRequest(@Nullable Integer groupNo) {
    }

    /**
     * @param candidateProfileIds profile versions visible to the project's customer; left out or
     *                            empty, the profiles of the session's accepted proposals
     */
    public record ApplyRequest(@Nullable List<UUID> candidateProfileIds) {
    }

    /**
     * Completed documents that the new candidates change.
     *
     * @param documents   completed documents whose recorded profile is not a candidate and that have
     *                    no profile of their own: their next run gets another profile. Documents
     *                    whose profile is a candidate may change too, if another scores better; the
     *                    suggestions say which.
     * @param suggestions where to find, page by page, every document that would change, with scores
     *                    and the step to refresh from
     */
    public record Rerun(int documents, String suggestions) {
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

    /**
     * @param runsReleased runs of the project that lost their hold point; 0 when not released
     * @param rerun        after an apply, the completed documents the new candidates change; null
     *                     after a cancel, which changes no candidates
     */
    public record CloseResult(SessionView session, int runsReleased, @Nullable Rerun rerun) {

        /** A close that changed no candidates. */
        public CloseResult(SessionView session, int runsReleased) {
            this(session, runsReleased, null);
        }
    }

    /**
     * A proposal with its evidence.
     *
     * @param holdoutScore null when the group has no holdout (flag UNVALIDATED)
     * @param source       the generated profile's YAML, with the evidence of each rule in its comments;
     *                     null on an EXISTING proposal, whose profile is {@code baselineProfileId}
     * @param model        the chat model it was written with, its prompt version and tokens; null otherwise
     */
    public record ProposalView(UUID id, int analysisNo, int groupNo, ProposalGenerator generator, ProposalStatus status,
                               UUID baselineProfileId, double trainScore, @Nullable Double holdoutScore,
                               double baselineTrainScore, @Nullable Double baselineHoldoutScore,
                               @Nullable Double agreement, @Nullable Double baselineAgreement, List<ProposalFlag> flags,
                               LearningReport.Evidence evidence, @Nullable String source, String generatorVersion,
                               long durationMs, @Nullable UUID acceptedProfileId, Instant created,
                               @Nullable ModelUse model) {
    }

    /**
     * The last finished analysis: its report and proposals.
     *
     * @param report    null before the first analysis has finished
     * @param proposals of the analysis the report describes
     */
    public record ReportView(LearningSession session, @Nullable LearningReport report, List<ProposalView> proposals) {
    }

    private final LearningSessionRepository sessions;
    private final IngestionRepository ingestion;
    private final IngestionSettingsRepository settings;
    private final IngestionSettingsService settingsService;
    private final LearningProperties props;
    private final JsonMapper json;

    public LearningSessionService(LearningSessionRepository sessions, IngestionRepository ingestion,
                                  IngestionSettingsRepository settings, IngestionSettingsService settingsService,
                                  LearningProperties props, JsonMapper json) {
        this.sessions = sessions;
        this.ingestion = ingestion;
        this.settings = settings;
        this.settingsService = settingsService;
        this.props = props;
        this.json = json;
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
        ProposalMethod method = request == null || request.method() == null ? props.defaultMethod() : request.method();
        UUID sessionId = sessions.insertOpen(projectId, LearningSessionKind.EXTRACTION_PROFILE, method)
                .orElseThrow(() -> new LearningException.Conflict("Project " + projectId
                        + " already has an open learning session"
                        + sessions.findOpen(projectId).map(s -> " (" + s.id() + ", " + s.status() + ")").orElse("")
                        + "; apply or cancel it first"));
        settings.saveHold(projectId, HOLD);
        LOG.info("Project {}: learning session {} started ({}), hold after {}", projectId, sessionId, method,
                HOLD);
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
     * {@code EXCLUDED_BY_USER}; adding it again includes it. An analysis running meanwhile leaves the
     * exclusion as it is.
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
     * Starts an analysis: the session moves to ANALYZING and the job picks it up. Samples still
     * parsing are left out and listed in the report.
     *
     * @throws LearningException.NotReady fewer than two samples are parsed
     * @throws LearningException.Conflict the session is closed, or an analysis is running
     */
    @Transactional
    public SessionView analyze(UUID sessionId, @Nullable AnalyzeRequest request) {
        LearningSession session = requireOpen(lock(sessionId));
        if (session.status() == LearningStatus.ANALYZING) {
            throw new LearningException.Conflict("Learning session " + sessionId + " is already being analyzed");
        }
        SampleCounts counts = SampleCounts.of(sessions.samples(sessionId));
        if (counts.parsed() < MIN_PARSED_TO_ANALYZE) {
            throw new LearningException.NotReady("Learning session " + sessionId + " needs at least "
                    + MIN_PARSED_TO_ANALYZE + " parsed samples to analyze; " + counts.parsed() + " parsed, "
                    + counts.waiting() + " still parsing");
        }
        ProposalMethod method = request == null || request.method() == null ? session.method() : request.method();
        int analysisNo = sessions.requestAnalysis(sessionId, session.status(), method)
                .orElseThrow(() -> new IllegalStateException("Learning session " + sessionId + " left "
                        + session.status() + " while locked"));
        LOG.info("Learning session {}: analysis {} requested ({}, {} parsed samples)", sessionId, analysisNo, method,
                counts.parsed());
        return view(sessionId);
    }

    /**
     * Fixes a sample's group for the next analysis, by pinning it. Groups are numbered again by
     * every analysis, so a pin is a label of its own: the sample joins the group it is moved to by
     * taking that group's pin, or a new pin that the group's samples take too. A number no group of
     * the last analysis has starts a group of the sample's own; null removes the pin.
     *
     * @throws LearningException.Invalid  a group number below 1
     * @throws LearningException.NotFound the document is not a sample of the session
     * @throws LearningException.NotReady an analysis is running; move samples once it has finished
     * @throws LearningException.Conflict the session is closed
     */
    @Transactional
    public SessionView moveSample(UUID sessionId, UUID documentId, MoveRequest request) {
        @Nullable Integer groupNo = request == null ? null : request.groupNo();
        if (groupNo != null && groupNo < 1) {
            throw new LearningException.Invalid("groupNo must be at least 1, or null to let analysis decide");
        }
        LearningSession session = requireOpen(lock(sessionId));
        if (session.status() == LearningStatus.ANALYZING) {
            throw new LearningException.NotReady("Learning session " + sessionId
                    + " is being analyzed; move samples once the analysis has finished");
        }
        List<Placement> placements = sessions.placements(sessionId);
        if (placements.stream().noneMatch(p -> p.documentId().equals(documentId))) {
            throw new LearningException.NotFound("Document " + documentId + " is not a sample of learning session "
                    + sessionId);
        }
        if (groupNo == null) {
            sessions.pin(sessionId, List.of(documentId), null);
            LOG.info("Learning session {}: sample {} unpinned", sessionId, documentId);
            return view(sessionId);
        }
        List<Placement> members = placements.stream()
                .filter(p -> groupNo.equals(p.groupNo()) && !p.documentId().equals(documentId))
                .toList();
        int pin = members.stream().map(Placement::pinNo).filter(Objects::nonNull).findFirst()
                .orElseGet(() -> placements.stream().map(Placement::pinNo).filter(Objects::nonNull)
                        .mapToInt(Integer::intValue).max().orElse(0) + 1);
        List<UUID> pinned = new ArrayList<>();
        pinned.add(documentId);
        // The group's unpinned samples take the pin too, so the group holds together around the sample.
        members.stream().filter(p -> p.pinNo() == null).map(Placement::documentId).forEach(pinned::add);
        sessions.pin(sessionId, pinned, pin);
        LOG.info("Learning session {}: sample {} moved to group {} (pin {}, {} samples pinned)", sessionId, documentId,
                groupNo, pin, pinned.size());
        return view(sessionId);
    }

    /** The report and proposals of the session's last finished analysis. */
    @Transactional(readOnly = true)
    public ReportView report(UUID sessionId) {
        LearningSession session = sessions.find(sessionId)
                .orElseThrow(() -> LearningException.NotFound.session(sessionId));
        LearningReport report = sessions.report(sessionId)
                .map(text -> json.readValue(text, LearningReport.class))
                .orElse(null);
        List<ProposalView> proposals = report == null ? List.of()
                : sessions.proposals(sessionId, report.analysisNo()).stream().map(this::view).toList();
        return new ReportView(session, report, proposals);
    }

    /**
     * Ends the session without choosing profiles and clears the hold. With {@code release} the held
     * runs continue with the candidates the project already has; without it they stay held until
     * released by hand ({@code POST /projects/{id}/ingestion/release}), while new uploads no longer stop.
     * An analysis running meanwhile stops at its next heartbeat and writes nothing.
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
     * Sets the project's candidates, clears the hold, releases every held run, and closes the session
     * as APPLIED. The candidates are the given profiles or, when none are given, the profiles of the
     * session's accepted proposals. They are checked as the settings PUT checks them: visible to the
     * customer, at most {@link IngestionSettingsService#MAX_CANDIDATES}, duplicates ignored. The
     * session's report stays as the record of what the choice was made from.
     *
     * <p>Completed documents keep the profile their runs recorded until they are refreshed; the
     * result counts those that certainly change and says where the full list is.
     *
     * @throws LearningException.Invalid  no profiles given and no proposal accepted
     * @throws LearningException.NotReady an analysis is running
     * @throws LearningException.Conflict the session is closed
     */
    @Transactional
    public CloseResult apply(UUID sessionId, @Nullable ApplyRequest request) {
        List<UUID> given = request == null || request.candidateProfileIds() == null ? List.of()
                : request.candidateProfileIds();
        LearningSession session = requireOpen(lock(sessionId));
        if (session.status() == LearningStatus.ANALYZING) {
            throw new LearningException.NotReady("Learning session " + sessionId
                    + " is being analyzed; apply once the analysis has finished");
        }
        List<UUID> requested = given.isEmpty() ? sessions.acceptedProfiles(sessionId) : given;
        if (requested.isEmpty()) {
            throw new LearningException.Invalid("No proposal of learning session " + sessionId
                    + " is accepted; accept proposals, or name candidateProfileIds");
        }
        ProjectRef project = project(session.projectId());
        List<UUID> candidates = settingsService.checkedCandidates(project.customerId(), requested);
        close(session, LearningStatus.APPLIED);
        settings.save(session.projectId(), new Settings(null, candidates));
        int released = ingestion.releaseProject(session.projectId());
        int changed = sessions.documentsOutsideCandidates(session.projectId(), candidates);
        LOG.info("Learning session {} applied: candidate profiles {}{}, hold cleared, {} runs released, "
                        + "{} completed documents recorded another profile", sessionId, candidates,
                given.isEmpty() ? " (the accepted proposals')" : "", released, changed);
        return new CloseResult(view(sessionId), released, new Rerun(changed,
                "/api/v1/projects/" + session.projectId() + "/extraction-profiles/rerun-suggestions"));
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

    /** A stored proposal as the API returns it, its evidence read from JSON. Shared with {@link LearningProposalService}. */
    ProposalView view(ProposalRow p) {
        return new ProposalView(p.id(), p.analysisNo(), p.groupNo(), p.generator(), p.status(), p.baselineProfileId(),
                p.trainScore(), p.holdoutScore(), p.baselineTrainScore(), p.baselineHoldoutScore(), p.agreement(),
                p.baselineAgreement(), p.flags(), json.readValue(p.evidence(), LearningReport.Evidence.class),
                p.source(), p.generatorVersion(), p.durationMs(), p.acceptedProfileId(), p.created(), p.model());
    }
}
