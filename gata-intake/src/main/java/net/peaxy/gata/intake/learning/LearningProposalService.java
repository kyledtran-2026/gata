package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfileException;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.ProfileRow;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService.ProfileSummary;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService.SaveResult;
import net.peaxy.gata.intake.extraction.profile.ProfileRecommendationService;
import net.peaxy.gata.intake.extraction.profile.ProfileRecommendationService.DraftPreview;
import net.peaxy.gata.intake.ingestion.IngestionRepository;
import net.peaxy.gata.intake.ingestion.model.ProjectRef;
import net.peaxy.gata.intake.learning.LearningSessionRepository.ProposalRow;
import net.peaxy.gata.intake.learning.LearningSessionService.ProposalView;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A person's decisions on a session's proposals (claude/extraction-learning-plan.md, stage 8):
 * reading one, previewing it on a sample, accepting it, rejecting it.
 *
 * <p>A proposal is never a profile until accepted. Accepting a generated proposal saves its YAML,
 * or an edited YAML, as a customer profile through {@link ExtractionProfileService#create}: the same
 * checks as any saved profile, and the same YAML saved twice gives one version. Accepting an
 * EXISTING proposal saves nothing, since its profile is stored already.
 *
 * <p>Decisions lock the session row first, so they are serialized with analyses, applies and
 * cancels: a decision is never made on a session that an analysis is rewriting or that is closing.
 */
@Service
public class LearningProposalService {

    private static final Logger LOG = LoggerFactory.getLogger(LearningProposalService.class);

    /** The top-level name line of a profile: at the start of a line, not indented. */
    private static final Pattern NAME_LINE = Pattern.compile("(?m)^name:[^\\r\\n]*");

    /**
     * @param name a new name for the saved profile; the proposal's when left out
     * @param yaml an edited profile, saved in place of the proposal's
     */
    public record AcceptRequest(@Nullable String name, @Nullable String yaml) {
    }

    /**
     * @param profile the profile the proposal now stands for
     * @param created a new profile version was stored; false when the same YAML was stored before
     *                or the proposal was an existing profile
     * @param edited  the saved YAML differs from the proposal's
     */
    public record AcceptResult(ProposalView proposal, ProfileSummary profile, boolean created, boolean edited) {
    }

    private final LearningSessionRepository sessions;
    private final LearningSessionService sessionService;
    private final IngestionRepository ingestion;
    private final ExtractionProfileService profiles;
    private final ProfileRecommendationService previews;

    public LearningProposalService(LearningSessionRepository sessions, LearningSessionService sessionService,
                                   IngestionRepository ingestion, ExtractionProfileService profiles,
                                   ProfileRecommendationService previews) {
        this.sessions = sessions;
        this.sessionService = sessionService;
        this.ingestion = ingestion;
        this.profiles = profiles;
        this.previews = previews;
    }

    @Transactional(readOnly = true)
    public ProposalView get(UUID sessionId, UUID proposalId) {
        sessions.find(sessionId).orElseThrow(() -> LearningException.NotFound.session(sessionId));
        return sessionService.view(proposal(sessionId, proposalId));
    }

    /**
     * What the proposal's profile makes of one sample of the session. A generated proposal is
     * previewed from its YAML, an existing one from its stored profile's.
     *
     * @throws LearningException.Invalid the document is not a sample of the session
     */
    public DraftPreview preview(UUID sessionId, UUID proposalId, UUID documentId) {
        LearningSession session = sessions.find(sessionId).orElseThrow(() -> LearningException.NotFound.session(sessionId));
        ProposalRow p = proposal(sessionId, proposalId);
        if (sessions.samples(sessionId).stream().noneMatch(s -> s.documentId().equals(documentId))) {
            throw new LearningException.Invalid("Document " + documentId + " is not a sample of learning session "
                    + sessionId);
        }
        String yaml = p.source() != null ? p.source()
                : profiles.requireVisible(p.baselineProfileId(), customer(session)).source();
        return previews.previewDraft(documentId, yaml);
    }

    /**
     * @throws LearningException.NotFound the session or the proposal does not exist
     * @throws LearningException.Conflict the session is closed, or the proposal was superseded
     * @throws LearningException.NotReady the session is being analyzed
     * @throws LearningException.Invalid  an edit or a name for an EXISTING proposal
     * @throws ExtractionProfileException.Invalid the YAML saved is not a valid profile
     */
    @Transactional
    public AcceptResult accept(UUID sessionId, UUID proposalId, @Nullable AcceptRequest request) {
        LearningSession session = decidable(sessionId);
        ProposalRow p = undecidedOrDecided(sessionId, proposalId);
        String name = request == null || request.name() == null || request.name().isBlank() ? null : request.name().strip();
        String edit = request == null || request.yaml() == null || request.yaml().isBlank() ? null : request.yaml();
        UUID customerId = customer(session);

        ProfileSummary profile;
        boolean created;
        boolean edited;
        if (p.generator() == ProposalGenerator.EXISTING) {
            if (name != null || edit != null) {
                throw new LearningException.Invalid("Proposal " + proposalId + " is the existing profile, accepted as it "
                        + "is; to change it, save the edited profile as a customer profile and analyze again");
            }
            ProfileRow row = profiles.requireVisible(p.baselineProfileId(), customerId);
            profile = profiles.get(row.id()).profile();
            created = false;
            edited = false;
        } else {
            String yaml = edit != null ? edit : p.source();
            if (name != null) {
                yaml = renamed(yaml, name);
            }
            SaveResult saved = profiles.create(customerId, yaml);
            profile = saved.profile();
            created = saved.created();
            edited = !yaml.equals(p.source());
        }
        if (!sessions.accept(p.id(), profile.id())) {
            throw new IllegalStateException("Proposal " + p.id() + " left its status while its session was locked");
        }
        LOG.info("Learning session {}: proposal {} ({} for group {}) accepted as {} version {}{}", sessionId, p.id(),
                p.generator(), p.groupNo(), profile.name(), profile.version(), edited ? ", edited" : "");
        return new AcceptResult(sessionService.view(proposal(sessionId, proposalId)), profile, created, edited);
    }

    /**
     * Rejects the proposal, or takes back its acceptance. A profile saved when it was accepted
     * stays the customer's: profiles are never deleted, since runs may already use them.
     */
    @Transactional
    public ProposalView reject(UUID sessionId, UUID proposalId) {
        decidable(sessionId);
        ProposalRow p = undecidedOrDecided(sessionId, proposalId);
        if (!sessions.reject(p.id())) {
            throw new IllegalStateException("Proposal " + p.id() + " left its status while its session was locked");
        }
        LOG.info("Learning session {}: proposal {} ({} for group {}) rejected", sessionId, p.id(), p.generator(),
                p.groupNo());
        return sessionService.view(proposal(sessionId, proposalId));
    }

    /**
     * The YAML with its top-level {@code name:} line replaced, everything else (comments included)
     * as it was. The name is single-quoted, so YAML reads it as text whatever it holds; whether it
     * is a valid profile name is checked when the profile is saved.
     *
     * @throws LearningException.Invalid the YAML has no top-level name line
     */
    static String renamed(String yaml, String name) {
        Matcher m = NAME_LINE.matcher(yaml);
        if (!m.find()) {
            throw new LearningException.Invalid("The profile has no top-level 'name:' line to rename");
        }
        String line = "name: '" + name.replace("'", "''") + "'";
        return yaml.substring(0, m.start()) + line + yaml.substring(m.end());
    }

    // ---------------------------------------------------------------- helpers

    /** The session, locked, if decisions may be made on it now. */
    private LearningSession decidable(UUID sessionId) {
        LearningSession session = sessions.lock(sessionId).orElseThrow(() -> LearningException.NotFound.session(sessionId));
        if (!session.open()) {
            throw new LearningException.Conflict("Learning session " + sessionId + " is " + session.status()
                    + "; its proposals can no longer be decided");
        }
        if (session.status() == LearningStatus.ANALYZING) {
            throw new LearningException.NotReady("Learning session " + sessionId
                    + " is being analyzed; decide once the analysis has finished");
        }
        return session;
    }

    /** The proposal if a decision may still be made on it: anything but SUPERSEDED. */
    private ProposalRow undecidedOrDecided(UUID sessionId, UUID proposalId) {
        ProposalRow p = proposal(sessionId, proposalId);
        if (p.status() == ProposalStatus.SUPERSEDED) {
            throw new LearningException.Conflict("Proposal " + proposalId + " was superseded by a later analysis; "
                    + "decide on the proposals of the latest report");
        }
        return p;
    }

    private ProposalRow proposal(UUID sessionId, UUID proposalId) {
        return sessions.proposal(sessionId, proposalId).orElseThrow(() -> new LearningException.NotFound(
                "Proposal " + proposalId + " not found in learning session " + sessionId));
    }

    private UUID customer(LearningSession session) {
        ProjectRef project = ingestion.findActiveProject(session.projectId())
                .orElseThrow(() -> LearningException.NotFound.project(session.projectId()));
        return project.customerId();
    }
}
