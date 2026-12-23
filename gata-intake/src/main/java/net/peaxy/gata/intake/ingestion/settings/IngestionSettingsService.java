package net.peaxy.gata.intake.ingestion.settings;

import com.fasterxml.jackson.annotation.JsonProperty;
import net.peaxy.gata.intake.extraction.language.ProjectLanguage;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService.ProfileSummary;
import net.peaxy.gata.intake.ingestion.IngestionRepository;
import net.peaxy.gata.intake.ingestion.IngestionService;
import net.peaxy.gata.intake.ingestion.model.ProjectRef;
import net.peaxy.gata.intake.ingestion.model.RunStatus;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsRepository.DocumentRef;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsRepository.RunCounts;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsRepository.Settings;
import net.peaxy.gata.intake.ingestion.step.ModelService;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.ingestion.worker.RunQueue;
import net.peaxy.gata.intake.ingestion.worker.RunQueue.ProjectLane;
import net.peaxy.gata.intake.ingestion.worker.ServiceStatusRepository;
import net.peaxy.gata.intake.learning.LearningException;
import net.peaxy.gata.intake.learning.LearningSession;
import net.peaxy.gata.intake.learning.LearningSessionRepository;
import net.peaxy.gata.intake.learning.ProjectMode;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A project's ingestion settings, the hold workflow, and a document's own profile.
 *
 * <p>The hold workflow by hand:
 *
 * <ol>
 * <li>Set {@code holdAfterStep} to {@code parse_mineru} (200) or {@code parse_authored} (210). Runs
 *     created from then on stop after parsing.</li>
 * <li>Upload sample documents and wait until they are held.</li>
 * <li>Ask for a profile recommendation, compare previews, and set {@code candidateProfileIds}
 *     (saving a new profile first if none fits).</li>
 * <li>Release the project. Held runs continue at their next step, and new uploads no longer stop.</li>
 * </ol>
 *
 * A learning session ({@code LearningSessionService}) runs the same workflow and records it. While
 * one is open the project is in LEARNING mode and the session owns the hold: a settings change that
 * would move the hold, and a release that would clear it, are refused (409). The candidates and the
 * language may still be changed.
 *
 * <p>A run copies the hold point when it is created, so changing the setting affects new uploads
 * only; releasing is what lets existing runs continue. Profiles are not copied: a run takes its
 * profile when step 400 (chunk) starts, from the document's profile or the project's candidates at that time.
 *
 * <p>A run copies the project's language when it is created, so a changed language applies to new
 * uploads. A document already ingested takes it when it is uploaded again as a new run.
 */
@Service
public class IngestionSettingsService {

    private static final Logger LOG = LoggerFactory.getLogger(IngestionSettingsService.class);

    /**
     * Enough choice for a project mixing a few document families; a longer list is a sign the
     * project should be split, and every candidate costs a structure build per document.
     */
    public static final int MAX_CANDIDATES = 10;

    /** How extraction chooses a profile for the project's documents that have no profile of their own. */
    public enum ProfileSelection {
        /** No candidates: the best-scoring profile visible to the customer. */
        ANY_VISIBLE,
        /** One candidate: that profile, for every document. */
        PINNED,
        /** Several candidates: the best-scoring of them. */
        BEST_OF_CANDIDATES;

        static ProfileSelection of(List<?> candidates) {
            return switch (candidates.size()) {
                case 0 -> ANY_VISIBLE;
                case 1 -> PINNED;
                default -> BEST_OF_CANDIDATES;
            };
        }
    }

    /**
     * @param holdAfterStep     written as its id, with {@code holdAfterStepCode} beside it; null when runs do not stop
     * @param mode              LEARNING while a learning session is open, which then owns the hold
     * @param learningSessionId the open learning session; null in ACTIVE mode
     * @param language          the language of the project's documents, as its code; {@code en} when none was chosen
     */
    public record SettingsResponse(UUID projectId, @Nullable Step holdAfterStep, ProfileSelection profileSelection,
                                   List<ProfileSummary> candidateProfiles, ProjectMode mode,
                                   @Nullable UUID learningSessionId, ProjectLanguage language) {

        @JsonProperty
        public @Nullable String holdAfterStepCode() {
            return holdAfterStep == null ? null : holdAfterStep.code();
        }
    }

    /**
     * Settings plus the state of each document's latest run, and what the project's runs wait for.
     *
     * @param lanes          each lane with the project's runs in it and waiting for it
     * @param pausedServices services paused now; runs at their steps wait without using attempts
     */
    public record IngestionOverview(SettingsResponse settings, RunCounts runs, List<ProjectLane> lanes,
                                    List<PausedServiceSummary> pausedServices) {
    }

    /**
     * A paused service as a project sees it. The error and the server's address are left out: they
     * describe the platform, and GET /services shows them to platform keys.
     *
     * @param steps       the steps that wait for it, in pipeline order; written as their ids in JSON
     * @param nextProbeAt when GATA next checks whether it answers
     */
    public record PausedServiceSummary(ModelService service, List<Step> steps, Instant pausedSince,
                                       Instant nextProbeAt) {
    }

    /** @param holdCleared the project setting was removed too, so new uploads no longer stop */
    public record ReleaseResult(UUID projectId, int runsReleased, boolean holdCleared) {
    }

    /**
     * Replaces the hold and the candidates, which are written as given: a null hold removes the hold,
     * and a null or empty list removes the candidates, so any visible profile may be chosen. The
     * language is different: left out or null, it stays as it is. A project always has one, so there
     * is nothing to remove, and a client that knows only the other two fields cannot reset it.
     *
     * @param holdAfterStep       a step after upload and before completed, as its code or id:
     *                            {@code "parse_mineru"} or {@code 200} stops runs after parsing
     * @param candidateProfileIds profile versions visible to the project's customer; duplicates are ignored
     * @param language            code of the documents' language, such as {@code "fr"}; null keeps the current one
     */
    public record UpdateRequest(@Nullable Step holdAfterStep, @Nullable List<UUID> candidateProfileIds,
                                @Nullable ProjectLanguage language) {
    }

    /** @param profile the document's own profile; null when the project's candidates decide */
    public record DocumentProfileResponse(UUID documentId, UUID projectId, @Nullable ProfileSummary profile) {
    }

    public record DocumentProfileRequest(UUID profileId) {
    }

    private final IngestionSettingsRepository settings;
    private final IngestionRepository ingestion;
    private final IngestionService ingestionService;
    private final ExtractionProfileService profiles;
    private final RunQueue queue;
    private final ServiceStatusRepository services;
    private final LearningSessionRepository learning;

    public IngestionSettingsService(IngestionSettingsRepository settings, IngestionRepository ingestion,
                                    IngestionService ingestionService, ExtractionProfileService profiles,
                                    RunQueue queue, ServiceStatusRepository services,
                                    LearningSessionRepository learning) {
        this.settings = settings;
        this.ingestion = ingestion;
        this.ingestionService = ingestionService;
        this.profiles = profiles;
        this.queue = queue;
        this.services = services;
        this.learning = learning;
    }

    @Transactional(readOnly = true)
    public SettingsResponse get(UUID projectId) {
        project(projectId);
        return response(projectId, settings.find(projectId));
    }

    /**
     * @throws LearningException.Conflict the hold would change while a learning session owns it
     */
    @Transactional
    public SettingsResponse update(UUID projectId, UpdateRequest request) {
        ProjectRef project = project(projectId);
        // An unknown step or language never gets here: reading the body refuses it (400).
        @Nullable Step hold = request.holdAfterStep();
        if (hold == Step.first() || hold == Step.last()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "holdAfterStep must be a step after "
                    + Step.first() + " and before " + Step.last() + ", for example " + Step.PARSE_MINERU
                    + " to stop after parsing");
        }
        List<UUID> candidates = checkedCandidates(project.customerId(), request.candidateProfileIds());
        Optional<LearningSession> open = learning.findOpen(projectId);
        if (open.isPresent() && !Objects.equals(hold, settings.find(projectId).holdAfterStep())) {
            throw new LearningException.Conflict("Learning session " + open.get().id()
                    + " owns the hold point of project " + projectId
                    + "; send the current holdAfterStep, or apply or cancel the session first");
        }
        Settings saved = new Settings(hold, candidates);
        settings.save(projectId, saved);
        if (request.language() != null) {
            settings.saveLanguage(projectId, request.language());
        }
        SettingsResponse response = response(projectId, saved);
        LOG.info("Project {} ingestion settings: hold after {}, candidate profiles {}, language {}", projectId, hold,
                candidates, response.language().code());
        return response;
    }

    /**
     * The candidate list as the project will store it: duplicates removed, order kept, at most
     * {@link #MAX_CANDIDATES}, every profile visible to the customer. Shared with a learning
     * session's apply, so both ways of setting candidates check them the same way.
     *
     * @param requested null or empty for no candidates
     * @throws ResponseStatusException 400 for a null id or too many profiles; the profile service's
     *                                 error for a profile that is not visible
     */
    public List<UUID> checkedCandidates(UUID customerId, @Nullable List<UUID> requested) {
        List<UUID> ids = requested == null ? List.of() : requested;
        // Not ids.contains(null): List.of(), used for a missing list, throws on a null query.
        if (ids.stream().anyMatch(Objects::isNull)) { // List.copyOf below would throw a NullPointerException, a 500
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "candidateProfileIds must not contain null");
        }
        List<UUID> candidates = List.copyOf(new LinkedHashSet<>(ids));
        if (candidates.size() > MAX_CANDIDATES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "At most " + MAX_CANDIDATES
                    + " candidate profiles; a project mixing more document families is better split into several projects");
        }
        candidates.forEach(id -> profiles.requireVisible(id, customerId));
        return candidates;
    }

    @Transactional(readOnly = true)
    public IngestionOverview overview(UUID projectId) {
        project(projectId);
        List<PausedServiceSummary> paused = services.all().stream()
                .map(p -> new PausedServiceSummary(p.service(), p.service().steps(),
                        p.pausedAt(), p.nextProbeAt()))
                .toList();
        return new IngestionOverview(response(projectId, settings.find(projectId)), settings.counts(projectId),
                queue.project(projectId), paused);
    }

    /**
     * Lets every run of the project continue past its hold point. With {@code clearHold} the
     * project setting is removed too; without it, documents uploaded later still stop, which suits
     * releasing calibrated samples while more samples come in.
     *
     * @throws LearningException.Conflict {@code clearHold} while a learning session owns the hold
     */
    @Transactional
    public ReleaseResult releaseProject(UUID projectId, boolean clearHold) {
        project(projectId);
        if (clearHold) {
            learning.findOpen(projectId).ifPresent(open -> {
                throw new LearningException.Conflict("Learning session " + open.id()
                        + " owns the hold point of project " + projectId
                        + "; release with clearHold=false, or apply or cancel the session");
            });
            settings.saveHold(projectId, null);
        }
        int released = ingestion.releaseProject(projectId);
        LOG.info("Project {}: released {} runs{}", projectId, released, clearHold ? ", hold removed" : "");
        return new ReleaseResult(projectId, released, clearHold);
    }

    /** Lets one run continue past its hold point; 409 if it has none. */
    @Transactional
    public RunStatus releaseRun(UUID runId) {
        RunStatus status = ingestionService.runStatus(runId); // 404 for an unknown run
        if (!ingestion.releaseRun(runId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Run " + runId + " has no hold point");
        }
        LOG.info("Run {} released at step {}", runId, status.currentStep());
        return ingestionService.runStatus(runId);
    }

    @Transactional(readOnly = true)
    public DocumentProfileResponse documentProfile(UUID documentId) {
        return response(document(documentId));
    }

    /**
     * Gives the document its own profile. Any profile visible to the customer is accepted, inside the
     * project's candidates or not: this is how a person overrules the candidates for one file. It
     * applies to runs that have not yet recorded a profile; to change a run that has, ingest the
     * document again.
     */
    @Transactional
    public DocumentProfileResponse setDocumentProfile(UUID documentId, DocumentProfileRequest request) {
        if (request.profileId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "profileId is required; DELETE removes the document's profile");
        }
        DocumentRef doc = document(documentId);
        profiles.requireVisible(request.profileId(), doc.customerId());
        settings.setDocumentProfile(documentId, request.profileId());
        LOG.info("Document {}: extraction profile {}", documentId, request.profileId());
        return response(new DocumentRef(doc.documentId(), doc.projectId(), doc.customerId(), request.profileId()));
    }

    /** Removes the document's own profile, so the project's candidates decide again. */
    @Transactional
    public void clearDocumentProfile(UUID documentId) {
        document(documentId);
        settings.setDocumentProfile(documentId, null);
        LOG.info("Document {}: extraction profile removed", documentId);
    }

    private ProjectRef project(UUID projectId) {
        return ingestion.findActiveProject(projectId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found"));
    }

    private DocumentRef document(UUID documentId) {
        return settings.findDocument(documentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Document " + documentId + " not found"));
    }

    private SettingsResponse response(UUID projectId, Settings s) {
        List<ProfileSummary> candidates = s.candidateProfileIds().stream().map(id -> profiles.get(id).profile()).toList();
        @Nullable UUID sessionId = learning.findOpen(projectId).map(LearningSession::id).orElse(null);
        return new SettingsResponse(projectId, s.holdAfterStep(), ProfileSelection.of(candidates), candidates,
                sessionId == null ? ProjectMode.ACTIVE : ProjectMode.LEARNING, sessionId,
                settings.language(projectId));
    }

    private DocumentProfileResponse response(DocumentRef doc) {
        ProfileSummary profile = doc.profileId() == null ? null : profiles.get(doc.profileId()).profile();
        return new DocumentProfileResponse(doc.documentId(), doc.projectId(), profile);
    }
}
