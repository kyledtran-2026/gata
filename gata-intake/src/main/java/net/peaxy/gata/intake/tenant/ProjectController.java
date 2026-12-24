package net.peaxy.gata.intake.tenant;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.AccessPolicy.Holder;
import net.peaxy.gata.intake.security.access.ResourceType;
import net.peaxy.gata.intake.tenant.TenantResponses.ProjectResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Project endpoints addressed by project id (Phase 1 design, section 10). Creating and listing
 * projects is under /customers/{customerId}/projects; uploading documents is in IngestionController.
 */
@RestController
@RequestMapping("/api/v1/projects")
public class ProjectController {

    private final ProjectService projects;

    public ProjectController(ProjectService projects) {
        this.projects = projects;
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/{projectId}")
    public ProjectResponse get(@PathVariable UUID projectId) {
        return projects.get(projectId);
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @PutMapping("/{projectId}")
    public ProjectResponse update(@PathVariable UUID projectId, @Valid @RequestBody TenantRequests.Update request) {
        return projects.update(projectId, request);
    }

    /** Refuses the project's keys and every change below it until it is enabled. Safe to repeat. */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE, holder = Holder.CUSTOMER_KEY,
            whileDisabled = true)
    @PostMapping("/{projectId}/disable")
    public ProjectResponse disable(@PathVariable UUID projectId,
                                   @Valid @RequestBody(required = false) TenantRequests.Disable request,
                                   HttpServletRequest http) {
        return projects.disable(projectId, request == null ? null : request.note(), http.getRemoteAddr());
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE, holder = Holder.CUSTOMER_KEY,
            whileDisabled = true)
    @PostMapping("/{projectId}/enable")
    public ProjectResponse enable(@PathVariable UUID projectId, HttpServletRequest http) {
        return projects.enable(projectId, http.getRemoteAddr());
    }

    /**
     * Soft deletes the project and revokes its project keys and sync keys; 204. A customer operation:
     * a project key cannot delete its own project.
     */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE, holder = Holder.CUSTOMER_KEY,
            whileDisabled = true)
    @DeleteMapping("/{projectId}")
    public ResponseEntity<Void> delete(@PathVariable UUID projectId, HttpServletRequest http) {
        projects.delete(projectId, http.getRemoteAddr());
        return ResponseEntity.noContent().build();
    }
}
