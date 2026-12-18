package net.peaxy.gata.intake.questions.preview;

import net.peaxy.gata.intake.embedding.token.TokenCounter;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService;
import net.peaxy.gata.intake.questions.QuestionGenerator;
import net.peaxy.gata.intake.questions.QuestionGenerator.Failure;
import net.peaxy.gata.intake.questions.QuestionGenerator.Outcome;
import net.peaxy.gata.intake.questions.QuestionGenerator.Result;
import net.peaxy.gata.intake.questions.QuestionPrompt;
import net.peaxy.gata.intake.questions.preview.QuestionPreviewRepository.ChunkRow;
import net.peaxy.gata.intake.questions.profile.QuestionProfile;
import net.peaxy.gata.intake.questions.profile.QuestionProfileRepository.ProfileRow;
import net.peaxy.gata.intake.questions.profile.QuestionProfileService;
import net.peaxy.gata.intake.questions.profile.QuestionProfileService.Resolved;
import net.peaxy.gata.intake.questions.settings.ProjectQuestionSettingsRepository;
import net.peaxy.gata.intake.questions.settings.QuestionOverrides;
import net.peaxy.gata.intake.questions.settings.QuestionSettings;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Generates questions for one chunk without storing anything, so an audience, a prompt, or a model
 * can be judged on real chunks before a collection is processed.
 *
 * <p>The request is the one step 600 sends: same generator, same prompt, same profile resolution.
 * The response also says whether step 600 would generate for this chunk at all, and how many, under
 * the settings a new execution would resolve (the run's extraction profile, then the project's
 * settings, then the defaults), because a preview of a chunk step 600 skips would otherwise suggest
 * questions that will never exist.
 *
 * <p>Runs in the request thread and waits for the generator's permit like any step 600 call, so a
 * preview during ingestion queues behind the chunks that were waiting first.
 */
@Service
public class QuestionPreviewService {

    /** Most chunks per kind a sample may ask for: a review reads every question, so more is not read. */
    static final int MAX_PER_KIND = 20;

    /**
     * @param textTokens tokens of the text alone, by the embedding tokenizer: what minTokens is compared with
     */
    public record ChunkView(UUID chunkId, UUID documentId, String document, String kind, @Nullable String sectionPath,
                            List<String> pageLabels, boolean active, String header, String text, int textTokens) {
    }

    /** @param id null for a draft that is not stored */
    public record ProfileView(@Nullable UUID id, String name, @Nullable Integer version, boolean draft) {
    }

    /**
     * Whether step 600 would generate for the chunk, and how many questions.
     *
     * @param count        questions step 600 would ask for: the chunk's kind's count, 0 when none
     * @param settingsFrom the extraction profile the family settings come from, or why there are none
     * @param sources      where each setting comes from: FAMILY, PROJECT, or DEFAULT
     */
    public record QuestionStep(boolean generates, String reason, int count, QuestionSettings settings, String settingsFrom,
                         Map<String, QuestionSettings.Layer> sources) {
    }

    /**
     * @param perChunk   questions asked for: the request's, else step 600's count for the chunk, else the default
     * @param questions  empty when {@code error} is set
     * @param dropped    answers removed by cleaning
     * @param error      why the answer could not be used; null on success
     */
    public record Preview(ChunkView chunk, ProfileView profile, QuestionStep questionStep, int perChunk, String model,
                          String promptVersion, long durationMs, List<String> questions, int dropped,
                          @Nullable String error, @Nullable Integer promptTokens, @Nullable Integer outputTokens,
                          int reasoningChars) {
    }

    public record SampleChunk(UUID chunkId, String kind, String document, @Nullable String sectionPath,
                              List<String> pageLabels) {
    }

    private final QuestionPreviewRepository repository;
    private final QuestionProfileService profiles;
    private final ExtractionProfileService extractionProfiles;
    private final ProjectQuestionSettingsRepository projectSettings;
    private final QuestionGenerator generator;
    private final TokenCounter tokens;

    public QuestionPreviewService(QuestionPreviewRepository repository, QuestionProfileService profiles,
                                  ExtractionProfileService extractionProfiles,
                                  ProjectQuestionSettingsRepository projectSettings, QuestionGenerator generator,
                                  TokenCounter tokens) {
        this.repository = repository;
        this.profiles = profiles;
        this.extractionProfiles = extractionProfiles;
        this.projectSettings = projectSettings;
        this.generator = generator;
        this.tokens = tokens;
    }

    /** With a stored profile: the one given (if the chunk's customer may use it), else the project's. */
    public Preview preview(UUID chunkId, @Nullable UUID profileId, @Nullable Integer perChunk) {
        ChunkRow chunk = chunk(chunkId);
        Resolved resolved = profileId == null
                ? profiles.forProject(chunk.projectId())
                : profiles.resolve(profiles.requireVisible(profileId, chunk.customerId()));
        ProfileRow row = resolved.row();
        return preview(chunk, resolved.profile(), new ProfileView(row.id(), row.name(), row.version(), false), perChunk);
    }

    /** With a profile that is not stored, sent as YAML. */
    public Preview previewDraft(UUID chunkId, String yaml, @Nullable Integer perChunk) {
        ChunkRow chunk = chunk(chunkId);
        QuestionProfile draft = profiles.draft(yaml);
        return preview(chunk, draft, new ProfileView(null, draft.name(), null, true), perChunk);
    }

    /** Chunk ids to review: up to {@code perKind} random active chunks of each kind. */
    public List<SampleChunk> sample(UUID projectId, int perKind) {
        if (perKind < 1 || perKind > MAX_PER_KIND) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "perKind must be between 1 and " + MAX_PER_KIND);
        }
        if (!repository.projectActive(projectId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found");
        }
        return repository.sample(projectId, perKind).stream()
                .map(s -> new SampleChunk(s.chunkId(), s.kind().name(), s.document(), s.sectionPath(), s.pageLabels()))
                .toList();
    }

    private Preview preview(ChunkRow chunk, QuestionProfile profile, ProfileView profileView, @Nullable Integer perChunk) {
        int textTokens = tokens.count(chunk.text());
        QuestionStep questionStep = questionStep(chunk, textTokens);
        int count = count(perChunk, questionStep, chunk);
        ChunkView view = new ChunkView(chunk.chunkId(), chunk.documentId(), chunk.document(), chunk.kind().name(),
                chunk.sectionPath(), chunk.pageLabels(), chunk.active(), chunk.header(), chunk.text(), textTokens);
        if (chunk.text().isBlank()) {
            return new Preview(view, profileView, questionStep, count, generator.model(), QuestionPrompt.version(profile), 0,
                    List.of(), 0, "The chunk has no text to ask about", null, null, 0);
        }
        Outcome outcome = generator.generate(new QuestionGenerator.Input(chunk.header(), chunk.kind(), chunk.text()),
                profile, count);
        return switch (outcome) {
            case Result r -> new Preview(view, profileView, questionStep, count, r.model(), r.promptVersion(), r.durationMs(),
                    r.questions(), r.dropped(), null, r.promptTokens(), r.outputTokens(), r.reasoningChars());
            case Failure f -> new Preview(view, profileView, questionStep, count, f.model(), f.promptVersion(), f.durationMs(),
                    List.of(), 0, f.error(), null, f.outputTokens(), 0);
        };
    }

    /** What a new step 600 execution would decide for the chunk. */
    private QuestionStep questionStep(ChunkRow chunk, int textTokens) {
        QuestionOverrides family;
        String from;
        if (chunk.extractionProfileId() == null) {
            family = QuestionOverrides.NONE;
            from = "none: the chunk's run recorded no extraction profile";
        } else {
            var row = extractionProfiles.row(chunk.extractionProfileId());
            family = extractionProfiles.conventions(row).profile().questions();
            from = row.name() + " version " + row.version();
        }
        QuestionSettings.Resolution resolved = QuestionSettings.resolve(family, projectSettings.find(chunk.projectId()));
        QuestionSettings settings = resolved.settings();
        int count = settings.countFor(chunk.kind());
        String reason;
        boolean generates = false;
        if (!settings.enabled()) {
            reason = "questions are off (perChunk 0)";
        } else if (count == 0) {
            reason = settings.kinds().contains(chunk.kind())
                    ? "kind " + chunk.kind() + " has a count of 0"
                    : "kind " + chunk.kind() + " is not in " + settings.kinds();
        } else if (textTokens < settings.minTokens()) {
            reason = "text has " + textTokens + " tokens, below minTokens " + settings.minTokens();
        } else {
            generates = true;
            reason = "kind and length qualify";
        }
        return new QuestionStep(generates, reason, count, settings, from, new TreeMap<>(resolved.sources()));
    }

    /** The request's count, else step 600's for this chunk, else the default for its kind, so a skipped chunk still previews. */
    private static int count(@Nullable Integer requested, QuestionStep questionStep, ChunkRow chunk) {
        if (requested != null) {
            if (requested < 1 || requested > QuestionSettings.MAX_PER_CHUNK) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "perChunk must be between 1 and " + QuestionSettings.MAX_PER_CHUNK);
            }
            return requested;
        }
        if (questionStep.count() > 0) {
            return questionStep.count();
        }
        int fallback = QuestionSettings.DEFAULT.countFor(chunk.kind());
        return fallback > 0 ? fallback : QuestionSettings.DEFAULT.perChunk();
    }

    private ChunkRow chunk(UUID chunkId) {
        return repository.chunk(chunkId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Chunk " + chunkId + " not found"));
    }
}
