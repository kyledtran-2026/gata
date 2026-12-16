package net.peaxy.gata.intake.questions.profile;

import net.peaxy.gata.intake.questions.profile.QuestionProfileService.ProfileDetail;
import net.peaxy.gata.intake.questions.profile.QuestionProfileService.ProfileSummary;
import net.peaxy.gata.intake.questions.profile.QuestionProfileService.ProjectProfile;
import net.peaxy.gata.intake.questions.profile.QuestionProfileService.SaveResult;
import net.peaxy.gata.intake.questions.profile.QuestionProfileService.SelectRequest;
import net.peaxy.gata.intake.questions.profile.QuestionProfileService.ValidationResult;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.AccessPolicy.Holder;
import net.peaxy.gata.intake.security.access.ResourceType;
import net.peaxy.gata.intake.security.access.Unscoped;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Question profile endpoints, shaped like the extraction profile endpoints. Profiles are sent and
 * returned as YAML text, so the file a person edits is the file GATA stores, comments included;
 * JSON is accepted too, being valid YAML.
 *
 * <pre>
 * POST   /api/v1/customers/{customerId}/question-profiles     save; 201 new version, 200 same YAML saved before
 * GET    /api/v1/customers/{customerId}/question-profiles     built-ins and the customer's own, newest version of each
 * GET    /api/v1/question-profiles                            built-ins only
 * POST   /api/v1/question-profiles/validate                   check without saving; every problem listed
 * GET    /api/v1/question-profiles/{profileId}                one version, parsed, with its system prompt
 * GET    /api/v1/question-profiles/{profileId}/source         the YAML as stored
 * GET    /api/v1/projects/{projectId}/question-profile        the project's profile, or the default
 * PUT    /api/v1/projects/{projectId}/question-profile        {"profileId": "..."} or {"name": "legal"}
 * DELETE /api/v1/projects/{projectId}/question-profile        back to the default
 * </pre>
 *
 * <p>The project's choice has its own resource rather than a field of the ingestion settings PUT,
 * which replaces every field it carries: a client setting a hold point would otherwise have to
 * repeat the question profile or silently return the project to the default.
 *
 * <p>Saving a customer profile is a customer operation (it changes what every project of the
 * customer may select), so project keys cannot. A selected profile goes through
 * {@code requireVisible}, so a project cannot select another customer's profile.
 */
@RestController
@RequestMapping("/api/v1")
public class QuestionProfileController {

    private static final String YAML = "application/yaml";

    private final QuestionProfileService profiles;

    public QuestionProfileController(QuestionProfileService profiles) {
        this.profiles = profiles;
    }

    @Access(type = ResourceType.CUSTOMER, param = "customerId", level = Level.WRITE, holder = Holder.CUSTOMER_KEY)
    @PostMapping(value = "/customers/{customerId}/question-profiles",
            consumes = {YAML, "text/yaml", MediaType.TEXT_PLAIN_VALUE, MediaType.APPLICATION_JSON_VALUE})
    public ResponseEntity<ProfileSummary> create(@PathVariable UUID customerId, @RequestBody String yaml) {
        SaveResult result = profiles.create(customerId, yaml);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.profile());
    }

    @Access(type = ResourceType.CUSTOMER, param = "customerId", level = Level.READ)
    @GetMapping("/customers/{customerId}/question-profiles")
    public List<ProfileSummary> list(@PathVariable UUID customerId) {
        return profiles.list(customerId);
    }

    @Unscoped(level = Level.READ, reason = "built-in profiles only: shared by every customer, no tenant data")
    @GetMapping("/question-profiles")
    public List<ProfileSummary> builtins() {
        return profiles.list(null);
    }

    /** Always 200, with every problem listed. */
    @Unscoped(level = Level.READ, reason = "parses the posted YAML; reads and stores nothing")
    @PostMapping(value = "/question-profiles/validate",
            consumes = {YAML, "text/yaml", MediaType.TEXT_PLAIN_VALUE, MediaType.APPLICATION_JSON_VALUE})
    public ValidationResult validate(@RequestBody String yaml) {
        return profiles.validate(yaml);
    }

    @Access(type = ResourceType.QUESTION_PROFILE, param = "profileId", level = Level.READ)
    @GetMapping("/question-profiles/{profileId}")
    public ProfileDetail get(@PathVariable UUID profileId) {
        return profiles.get(profileId);
    }

    /** The YAML as stored, ready to download, edit, and save under a new name or as the next version. */
    @Access(type = ResourceType.QUESTION_PROFILE, param = "profileId", level = Level.READ)
    @GetMapping(value = "/question-profiles/{profileId}/source", produces = YAML)
    public String source(@PathVariable UUID profileId) {
        return profiles.source(profileId);
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/projects/{projectId}/question-profile")
    public ProjectProfile projectProfile(@PathVariable UUID projectId) {
        return profiles.projectProfile(projectId);
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @PutMapping("/projects/{projectId}/question-profile")
    public ProjectProfile select(@PathVariable UUID projectId, @RequestBody SelectRequest request) {
        return profiles.select(projectId, request);
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @DeleteMapping("/projects/{projectId}/question-profile")
    public ResponseEntity<Void> clear(@PathVariable UUID projectId) {
        profiles.clear(projectId);
        return ResponseEntity.noContent().build();
    }
}
