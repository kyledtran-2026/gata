package net.peaxy.gata.intake.questions.settings;

import net.peaxy.gata.intake.questions.settings.ProjectQuestionSettingsService.SettingsResponse;
import net.peaxy.gata.intake.questions.settings.ProjectQuestionSettingsService.UpdateRequest;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * A project's question settings. A resource of its own rather than fields of the ingestion settings
 * PUT, which replaces every field it carries: a client setting a hold point would otherwise have to
 * repeat the question counts or silently reset them.
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/question-settings")
public class ProjectQuestionSettingsController {

    private final ProjectQuestionSettingsService service;

    public ProjectQuestionSettingsController(ProjectQuestionSettingsService service) {
        this.service = service;
    }

    /** What the project sets, the defaults, and the counts a family that sets nothing gets. */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping
    public SettingsResponse get(@PathVariable UUID projectId) {
        return service.get(projectId);
    }

    /** Replaces the project's settings; a field left out or null is not set and takes the default. */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @PutMapping
    public SettingsResponse update(@PathVariable UUID projectId, @RequestBody UpdateRequest request) {
        return service.update(projectId, request);
    }

    /** Removes the project's settings: families that set nothing get the defaults. */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @DeleteMapping
    public SettingsResponse clear(@PathVariable UUID projectId) {
        return service.clear(projectId);
    }
}
