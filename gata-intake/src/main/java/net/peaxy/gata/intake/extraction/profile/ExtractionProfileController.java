package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService.ProfileDetail;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService.ProfileSummary;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService.SaveResult;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService.ValidationResult;
import net.peaxy.gata.intake.extraction.profile.ProfileRecommendationService.DraftPreview;
import net.peaxy.gata.intake.extraction.profile.ProfileRecommendationService.Preview;
import net.peaxy.gata.intake.extraction.profile.ProfileRecommendationService.Recommendation;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.AccessPolicy.Holder;
import net.peaxy.gata.intake.security.access.ResourceType;
import net.peaxy.gata.intake.security.access.Unscoped;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Extraction profile endpoints. Profiles are sent and returned as YAML text, so the file a person
 * edits is the file GATA stores, comments included; JSON is accepted too, being valid YAML.
 *
 * <p>Saving a customer profile is a customer operation, so project keys cannot. A {@code profileId}
 * given to the preview goes through {@code requireVisible} against the document's customer; a
 * profile posted to the preview is only parsed and applied, never stored, so it needs no more than
 * read access to the document.
 */
@RestController
@RequestMapping("/api/v1")
public class ExtractionProfileController {

    private static final String YAML = "application/yaml";

    private final ExtractionProfileService profiles;
    private final ProfileRecommendationService recommendations;

    public ExtractionProfileController(ExtractionProfileService profiles, ProfileRecommendationService recommendations) {
        this.profiles = profiles;
        this.recommendations = recommendations;
    }

    /** 201 with the new version, or 200 with the existing one when the same YAML was saved before. */
    @Access(type = ResourceType.CUSTOMER, param = "customerId", level = Level.WRITE, holder = Holder.CUSTOMER_KEY)
    @PostMapping(value = "/customers/{customerId}/extraction-profiles",
            consumes = {YAML, "text/yaml", MediaType.TEXT_PLAIN_VALUE, MediaType.APPLICATION_JSON_VALUE})
    public ResponseEntity<ProfileSummary> create(@PathVariable UUID customerId, @RequestBody String yaml) {
        SaveResult result = profiles.create(customerId, yaml);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.profile());
    }

    /** Built-in profiles and the customer's own, newest version of each. */
    @Access(type = ResourceType.CUSTOMER, param = "customerId", level = Level.READ)
    @GetMapping("/customers/{customerId}/extraction-profiles")
    public List<ProfileSummary> list(@PathVariable UUID customerId) {
        return profiles.list(customerId);
    }

    /** Built-in profiles only. */
    @Unscoped(level = Level.READ, reason = "built-in profiles only: shared by every customer, no tenant data")
    @GetMapping("/extraction-profiles")
    public List<ProfileSummary> builtins() {
        return profiles.list(null);
    }

    /** Checks YAML without saving it; always 200, with every problem listed. */
    @Unscoped(level = Level.READ, reason = "parses the posted YAML; reads and stores nothing")
    @PostMapping(value = "/extraction-profiles/validate",
            consumes = {YAML, "text/yaml", MediaType.TEXT_PLAIN_VALUE, MediaType.APPLICATION_JSON_VALUE})
    public ValidationResult validate(@RequestBody String yaml) {
        return profiles.validate(yaml);
    }

    @Access(type = ResourceType.EXTRACTION_PROFILE, param = "profileId", level = Level.READ)
    @GetMapping("/extraction-profiles/{profileId}")
    public ProfileDetail get(@PathVariable UUID profileId) {
        return profiles.get(profileId);
    }

    /** The YAML as stored, ready to download, edit, and save as the next version. */
    @Access(type = ResourceType.EXTRACTION_PROFILE, param = "profileId", level = Level.READ)
    @GetMapping(value = "/extraction-profiles/{profileId}/source", produces = YAML)
    public String source(@PathVariable UUID profileId) {
        return profiles.get(profileId).source();
    }

    /** Ranks the profiles the project's customer may use on the project's parsed documents. */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/projects/{projectId}/extraction-profiles/recommendations")
    public Recommendation recommend(@PathVariable UUID projectId, @RequestParam(required = false) Integer sample) {
        return recommendations.recommend(projectId, sample);
    }

    /** What a profile makes of a document: the project's profile, or the best-scoring one, unless one is given. */
    @Access(type = ResourceType.DOCUMENT, param = "documentId", level = Level.READ)
    @GetMapping("/documents/{documentId}/extraction-preview")
    public Preview preview(@PathVariable UUID documentId, @RequestParam(required = false) UUID profileId) {
        return recommendations.preview(documentId, profileId);
    }

    /**
     * What an unsaved profile, posted as YAML, makes of a document: for trying an edit before saving
     * it or accepting it in a learning session. 400 with every problem when the YAML is not valid.
     */
    @Access(type = ResourceType.DOCUMENT, param = "documentId", level = Level.READ)
    @PostMapping(value = "/documents/{documentId}/extraction-preview",
            consumes = {YAML, "text/yaml", MediaType.TEXT_PLAIN_VALUE, MediaType.APPLICATION_JSON_VALUE})
    public DraftPreview previewDraft(@PathVariable UUID documentId, @RequestBody String yaml) {
        return recommendations.previewDraft(documentId, yaml);
    }
}
