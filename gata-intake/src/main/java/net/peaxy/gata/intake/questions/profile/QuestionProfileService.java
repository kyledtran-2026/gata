package net.peaxy.gata.intake.questions.profile;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import net.peaxy.gata.intake.common.ProfileScope;
import net.peaxy.gata.intake.embedding.EmbeddingProperties;
import net.peaxy.gata.intake.embedding.instruction.ProjectQueryInstructionRepository;
import net.peaxy.gata.intake.questions.QuestionProperties;
import net.peaxy.gata.intake.questions.profile.QuestionProfileRepository.ProfileRow;
import net.peaxy.gata.intake.questions.profile.QuestionProfileRepository.ProjectRef;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Stores, lists, and checks question profiles, and resolves the profile a project's questions are
 * written with. Works like {@code ExtractionProfileService}:
 *
 * <ul>
 * <li>Versions are immutable. Saving YAML under an existing name adds the next version, and saving
 *     the same YAML again returns the existing version, so a project and its runs point at an
 *     audience that never changes under them, and parsed profiles can be cached by id.</li>
 * <li>Profiles created through the API belong to a customer and are never offered to another.
 *     Built-in profiles ship with GATA and are visible to everyone.</li>
 * <li>A project stores a version id. Selecting by name resolves the name once, at selection.</li>
 * </ul>
 */
@Service
public class QuestionProfileService {

    private static final Logger LOG = LoggerFactory.getLogger(QuestionProfileService.class);
    /** Thread-safe once built; no Spring bean exists for YAML. */
    private static final YAMLMapper YAML = new YAMLMapper();
    /** A profile is a paragraph and a few questions; larger texts are not profiles. */
    static final int MAX_SOURCE_CHARS = 20_000;

    /** Where a project's profile comes from. */
    @Catalogued(name = "questionProfileSource", description = "Where a project's question profile comes from.")
    public enum Source implements CodedValue {

        /** The project selected it. */
        PROJECT("Selected",
                "The project selected this profile."),
        /** The project selected none: the built-in named by {@code gata.questions.default-profile}. */
        DEFAULT("Default",
                "The project selected none, so the configured default built-in profile applies.");

        private final String label;
        private final String description;

        Source(String label, String description) {
            this.label = label;
            this.description = description;
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return description;
        }
    }

    public record ProfileSummary(UUID id, String name, int version, String description, ProfileScope scope,
                                 @Nullable UUID customerId, Instant created) {
        static ProfileSummary of(ProfileRow row) {
            return new ProfileSummary(row.id(), row.name(), row.version(), row.description(),
                    ProfileScope.of(row.builtin()), row.customerId(), row.created());
        }
    }

    /** A version with its parsed fields and the system prompt it produces, so a reader sees what the model is told. */
    public record ProfileDetail(ProfileSummary profile, String audience, List<String> examples, String systemPrompt) {
    }

    /** @param created false when the same YAML was already stored and that version is returned */
    public record SaveResult(ProfileSummary profile, boolean created) {
    }

    public record ValidationResult(boolean valid, List<String> problems, @Nullable String name, int examples) {
    }

    /** A stored version and its parsed fields. */
    public record Resolved(ProfileRow row, QuestionProfile profile) {
    }

    /**
     * The profile a project's questions are written with, next to the project's query instruction:
     * both describe the same users, one sentence for the embedding model and one paragraph for the
     * chat model, and showing them together keeps them consistent.
     *
     * @param queryInstructionDefault true when the project has no instruction of its own
     */
    public record ProjectProfile(UUID projectId, Source source, ProfileDetail profile, String queryInstruction,
                                 boolean queryInstructionDefault) {
    }

    /** Exactly one of the two: a version id pins that version; a name takes its newest visible version. */
    public record SelectRequest(@Nullable UUID profileId, @Nullable String name) {
    }

    private final QuestionProfileRepository repository;
    private final ProjectQueryInstructionRepository instructions;
    private final EmbeddingProperties embeddingProps;
    private final QuestionProperties props;
    private final JsonMapper json;
    private final Map<UUID, QuestionProfile> parsed = new ConcurrentHashMap<>();

    public QuestionProfileService(QuestionProfileRepository repository, ProjectQueryInstructionRepository instructions,
                                  EmbeddingProperties embeddingProps, QuestionProperties props, JsonMapper json) {
        this.repository = repository;
        this.instructions = instructions;
        this.embeddingProps = embeddingProps;
        this.props = props;
        this.json = json;
    }

    // ---------------------------------------------------------------- library

    /** Saves a customer's profile; 404 for an unknown customer, 400 with every problem for invalid YAML. */
    @Transactional
    public SaveResult create(UUID customerId, String yaml) {
        if (!repository.customerActive(customerId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer " + customerId + " not found");
        }
        return save(customerId, parse(yaml), false);
    }

    /** Checks YAML without saving it. */
    public ValidationResult validate(String yaml) {
        try {
            QuestionProfile p = parse(yaml).profile();
            return new ValidationResult(true, List.of(), p.name(), p.examples().size());
        } catch (QuestionProfileException.Invalid e) {
            return new ValidationResult(false, e.problems(), null, 0);
        }
    }

    /**
     * Parses a profile that is not stored, for trying a draft on chunks before saving it. Checked
     * exactly as a profile being saved is; 400 with every problem when invalid.
     */
    public QuestionProfile draft(String yaml) {
        return parse(yaml).profile();
    }

    /** Newest version of each built-in profile and, with a customer, of each of that customer's profiles. */
    @Transactional(readOnly = true)
    public List<ProfileSummary> list(@Nullable UUID customerId) {
        if (customerId != null && !repository.customerActive(customerId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer " + customerId + " not found");
        }
        return repository.listLatestVisible(customerId).stream().map(ProfileSummary::of).toList();
    }

    @Transactional(readOnly = true)
    public ProfileDetail get(UUID profileId) {
        return detail(resolve(row(profileId)));
    }

    /** The YAML as stored, comments included. */
    @Transactional(readOnly = true)
    public String source(UUID profileId) {
        return row(profileId).source();
    }

    /** The stored row; NotFound if there is none. */
    public ProfileRow row(UUID profileId) {
        return repository.findById(profileId)
                .orElseThrow(() -> new QuestionProfileException.NotFound("Question profile " + profileId + " not found"));
    }

    /** The profile if the customer may use it (built-in or the customer's own), else NotFound. */
    public ProfileRow requireVisible(UUID profileId, UUID customerId) {
        ProfileRow row = row(profileId);
        if (!row.builtin() && !customerId.equals(row.customerId())) {
            throw new QuestionProfileException.NotFound("Question profile " + profileId + " not found for this customer");
        }
        return row;
    }

    /** Parsed fields of a stored version, parsed once: versions never change, so the cache never goes stale. */
    public Resolved resolve(ProfileRow row) {
        return new Resolved(row, parsed.computeIfAbsent(row.id(), id -> parse(row.source()).profile()));
    }

    // ---------------------------------------------------------------- projects

    /** The profile the project's questions are written with: its own, else the default. */
    @Transactional(readOnly = true)
    public Resolved forProject(UUID projectId) {
        ProjectRef project = project(projectId);
        return resolve(project.questionProfileId() == null ? defaultRow() : row(project.questionProfileId()));
    }

    @Transactional(readOnly = true)
    public ProjectProfile projectProfile(UUID projectId) {
        return projectProfile(project(projectId));
    }

    /**
     * Selects a profile for the project. By id, that exact version; by name, the newest version the
     * customer may use (its own before a built-in of the same name), stored as its id so a later
     * version does not change the project until it is selected.
     */
    @Transactional
    public ProjectProfile select(UUID projectId, SelectRequest request) {
        ProjectRef project = project(projectId);
        boolean byId = request.profileId() != null;
        boolean byName = request.name() != null && !request.name().isBlank();
        if (byId == byName) {
            throw new QuestionProfileException.BadSelection(
                    "Give exactly one of profileId or name; DELETE returns the project to the default profile");
        }
        ProfileRow row = byId
                ? requireVisible(request.profileId(), project.customerId())
                : repository.latestVisible(project.customerId(), request.name().strip())
                .orElseThrow(() -> new QuestionProfileException.NotFound(
                        "No question profile named '" + request.name().strip() + "' for this customer"));
        repository.setProjectProfile(projectId, row.id());
        LOG.info("Project {}: question profile {} version {} ({})", projectId, row.name(), row.version(), row.id());
        return projectProfile(new ProjectRef(projectId, project.customerId(), row.id()));
    }

    /** Returns the project to the default profile. */
    @Transactional
    public void clear(UUID projectId) {
        project(projectId);
        repository.setProjectProfile(projectId, null);
        LOG.info("Project {}: question profile removed; the default '{}' applies", projectId, props.defaultProfile());
    }

    // ---------------------------------------------------------------- built-ins

    /**
     * Stores each built-in profile shipped with this build, as a new version when its YAML changed,
     * and checks that the configured default is one of them. Called at startup, before the worker starts.
     */
    @Transactional
    public void seedBuiltins() {
        if (!BuiltinQuestionProfiles.NAMES.contains(props.defaultProfile())) {
            throw new IllegalStateException("gata.questions.default-profile is '" + props.defaultProfile()
                    + "'; it must name a built-in question profile: " + BuiltinQuestionProfiles.NAMES);
        }
        for (BuiltinQuestionProfiles.Builtin b : BuiltinQuestionProfiles.load(YAML).values()) {
            SaveResult result = save(null, parse(b.source()), true);
            if (result.created()) {
                LOG.info("Stored built-in question profile {} version {}", b.name(), result.profile().version());
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private record Parsed(String source, Object tree, QuestionProfile profile) {
    }

    private Parsed parse(String yaml) {
        if (yaml == null || yaml.isBlank()) {
            throw new QuestionProfileException.Invalid(List.of("the profile is empty"));
        }
        if (yaml.length() > MAX_SOURCE_CHARS) {
            throw new QuestionProfileException.Invalid(List.of("the profile is longer than " + MAX_SOURCE_CHARS + " characters"));
        }
        Object tree;
        try {
            tree = YAML.readValue(yaml, Object.class);
        } catch (JacksonException e) {
            throw new QuestionProfileException.Invalid(List.of("not valid YAML: " + e.getOriginalMessage()));
        }
        return new Parsed(yaml, tree, QuestionProfileParser.parse(tree));
    }

    private SaveResult save(@Nullable UUID customerId, Parsed p, boolean builtin) {
        String name = p.profile().name();
        String sha = sha256(p.source());
        repository.lockName(customerId, name);
        ProfileRow latest = repository.latest(customerId, name).orElse(null);
        if (latest != null && latest.sha256().equals(sha)) {
            return new SaveResult(ProfileSummary.of(latest), false);
        }
        ProfileRow row = repository.insertNextVersion(customerId, name, p.profile().description(), p.source(),
                json.writeValueAsString(p.tree()), sha, builtin);
        return new SaveResult(ProfileSummary.of(row), true);
    }

    private ProfileRow defaultRow() {
        return repository.latest(null, props.defaultProfile())
                .orElseThrow(() -> new IllegalStateException("Built-in question profile '" + props.defaultProfile()
                        + "' is not stored; startup seeds it"));
    }

    private ProjectRef project(UUID projectId) {
        return repository.project(projectId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found"));
    }

    private ProjectProfile projectProfile(ProjectRef project) {
        boolean own = project.questionProfileId() != null;
        Resolved resolved = resolve(own ? row(project.questionProfileId()) : defaultRow());
        var instruction = instructions.current(project.projectId());
        return new ProjectProfile(project.projectId(), own ? Source.PROJECT : Source.DEFAULT, detail(resolved),
                instruction.map(ProjectQueryInstructionRepository.InstructionRow::instruction)
                        .orElse(embeddingProps.defaultQueryInstruction()),
                instruction.isEmpty());
    }

    private static ProfileDetail detail(Resolved r) {
        return new ProfileDetail(ProfileSummary.of(r.row()), r.profile().audience(), r.profile().examples(),
                r.profile().systemPrompt());
    }

    private static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }
}
