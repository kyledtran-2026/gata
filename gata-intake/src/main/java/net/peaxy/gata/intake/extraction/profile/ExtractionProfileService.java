package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.ProfileRow;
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
 * Stores, lists, and checks extraction profiles, and turns stored versions into conventions.
 *
 * <p>Versions are immutable: saving YAML under an existing name adds the next version, and saving
 * the same YAML again returns the existing version. Projects and runs therefore point at rules that
 * never change under them, and parsed conventions can be cached by id forever.
 *
 * <p>Profiles created through the API belong to a customer, so one customer's rules are never
 * offered to another. Built-in profiles ship with GATA and are visible to everyone.
 */
@Service
public class ExtractionProfileService {

    private static final Logger LOG = LoggerFactory.getLogger(ExtractionProfileService.class);
    /** Thread-safe once built; no Spring bean exists for YAML. */
    private static final YAMLMapper YAML = new YAMLMapper();
    /** Larger texts are not rules files. */
    static final int MAX_SOURCE_CHARS = 100_000;

    public record ProfileSummary(UUID id, String name, int version, String description, Scope scope,
                                 @Nullable UUID customerId, Instant created) {
        static ProfileSummary of(ProfileRow row) {
            return new ProfileSummary(row.id(), row.name(), row.version(), row.description(),
                    row.builtin() ? Scope.BUILTIN : Scope.CUSTOMER, row.customerId(), row.created());
        }
    }

    public enum Scope {
        BUILTIN,
        CUSTOMER
    }

    public record ProfileDetail(ProfileSummary profile, String source) {
    }

    /** @param created false when the same YAML was already stored and that version is returned */
    public record SaveResult(ProfileSummary profile, boolean created) {
    }

    public record ValidationResult(boolean valid, List<String> problems, @Nullable String name, int headingRules) {
    }

    private final ExtractionProfileRepository repository;
    private final JsonMapper json;
    private final Map<UUID, PatternConventions> conventions = new ConcurrentHashMap<>();

    public ExtractionProfileService(ExtractionProfileRepository repository, JsonMapper json) {
        this.repository = repository;
        this.json = json;
    }

    /** Saves a customer's profile; 404 for an unknown customer, 400 with every problem for invalid YAML. */
    @Transactional
    public SaveResult create(UUID customerId, String yaml) {
        if (!repository.customerActive(customerId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer " + customerId + " not found");
        }
        Parsed parsed = parse(yaml);
        return save(customerId, parsed, false);
    }

    /** Checks YAML without saving it. */
    public ValidationResult validate(String yaml) {
        try {
            ExtractionProfile p = parse(yaml).profile();
            return new ValidationResult(true, List.of(), p.name(), p.structure().headings().size());
        } catch (ExtractionProfileException.Invalid e) {
            return new ValidationResult(false, e.problems(), null, 0);
        }
    }

    /** Newest version of each built-in profile and, with a customer, of each of that customer's profiles. */
    @Transactional(readOnly = true)
    public List<ProfileSummary> list(@Nullable UUID customerId) {
        return repository.listLatestVisible(customerId).stream().map(ProfileSummary::of).toList();
    }

    @Transactional(readOnly = true)
    public ProfileDetail get(UUID profileId) {
        ProfileRow row = row(profileId);
        return new ProfileDetail(ProfileSummary.of(row), row.source());
    }

    /** The stored row; NotFound if there is none. */
    public ProfileRow row(UUID profileId) {
        return repository.findById(profileId)
                .orElseThrow(() -> new ExtractionProfileException.NotFound("Extraction profile " + profileId + " not found"));
    }

    /** The profile if the customer may use it (built-in or the customer's own), else NotFound. */
    public ProfileRow requireVisible(UUID profileId, UUID customerId) {
        ProfileRow row = row(profileId);
        if (!row.builtin() && !customerId.equals(row.customerId())) {
            throw new ExtractionProfileException.NotFound("Extraction profile " + profileId + " not found for this customer");
        }
        return row;
    }

    /** Newest visible versions as rows, for recommendations and automatic choice. */
    public List<ProfileRow> candidates(UUID customerId) {
        return repository.listLatestVisible(customerId);
    }

    /** Conventions for a stored version, parsed once; versions never change, so the cache never goes stale. */
    public PatternConventions conventions(ProfileRow row) {
        return conventions.computeIfAbsent(row.id(), id -> new PatternConventions(parse(row.source()).profile()));
    }

    /**
     * Stores each built-in profile shipped with this build, as a new version when its YAML changed.
     * Called at startup, before the worker starts.
     */
    @Transactional
    public void seedBuiltins() {
        for (BuiltinProfiles.Builtin b : BuiltinProfiles.load(YAML).values()) {
            SaveResult result = save(null, parse(b.source()), true);
            if (result.created()) {
                LOG.info("Stored built-in extraction profile {} version {}", b.name(), result.profile().version());
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private record Parsed(String source, Object tree, ExtractionProfile profile) {
    }

    private Parsed parse(String yaml) {
        if (yaml == null || yaml.isBlank()) {
            throw new ExtractionProfileException.Invalid(List.of("the profile is empty"));
        }
        if (yaml.length() > MAX_SOURCE_CHARS) {
            throw new ExtractionProfileException.Invalid(List.of("the profile is longer than " + MAX_SOURCE_CHARS + " characters"));
        }
        Object tree;
        try {
            tree = YAML.readValue(yaml, Object.class);
        } catch (JacksonException e) {
            throw new ExtractionProfileException.Invalid(List.of("not valid YAML: " + e.getOriginalMessage()));
        }
        return new Parsed(yaml, tree, ProfileParser.parse(tree));
    }

    private SaveResult save(@Nullable UUID customerId, Parsed parsed, boolean builtin) {
        String name = parsed.profile().name();
        String sha = sha256(parsed.source());
        repository.lockName(customerId, name);
        ProfileRow latest = repository.latest(customerId, name).orElse(null);
        if (latest != null && latest.sha256().equals(sha)) {
            return new SaveResult(ProfileSummary.of(latest), false);
        }
        ProfileRow row = repository.insertNextVersion(customerId, name, parsed.profile().description(), parsed.source(),
                json.writeValueAsString(parsed.tree()), sha, builtin);
        return new SaveResult(ProfileSummary.of(row), true);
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
