package net.peaxy.gata.intake.tenant;

import net.peaxy.gata.intake.security.access.AccessGuard;
import net.peaxy.gata.intake.tenant.TenantResponses.ProjectResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Projects, scoped to a customer (Phase 1 design, section 9). Names are unique per customer among
 * active projects. Soft-deleted projects behave as if they did not exist.
 */
@Service
public class ProjectService {

    private static final Logger LOG = LoggerFactory.getLogger(ProjectService.class);

    private final ProjectRepository projects;
    private final CustomerService customers;
    private final TenantMetaWriter meta;
    private final AccessGuard access;

    public ProjectService(ProjectRepository projects, CustomerService customers, TenantMetaWriter meta,
                          AccessGuard access) {
        this.projects = projects;
        this.customers = customers;
        this.meta = meta;
        this.access = access;
    }

    @Transactional
    public ProjectResponse create(UUID customerId, TenantRequests.Create request) {
        // Locked so a concurrent customer delete cannot leave this project active under a deleted customer.
        Customer customer = customers.lockActive(customerId);
        String name = request.name().strip();
        requireNameFree(customerId, name, null);
        Project project = new Project(customerId, name, request.description(), request.metadata());
        flush(() -> projects.saveAndFlush(project), name);
        meta.project(customer, project);
        LOG.info("Created project {} ({}) for customer {}", project.getId(), project.getObjectName(), customerId);
        return ProjectResponse.of(project);
    }

    @Transactional(readOnly = true)
    public ProjectResponse get(UUID projectId) {
        return ProjectResponse.of(active(projectId));
    }

    /**
     * Active projects of the customer, or the one with this name (case-insensitive) as a list of zero
     * or one. 404 if the customer does not exist, so an empty list always means "no projects". A
     * project key sees only its own project; the endpoint has already checked the customer.
     */
    @Transactional(readOnly = true)
    public List<ProjectResponse> list(UUID customerId, String name) {
        customers.active(customerId);
        UUID only = access.reach().projectId();
        List<Project> found = name == null || name.isBlank()
                ? projects.findAllActive(customerId)
                : projects.findActiveByName(customerId, name.strip()).stream().toList();
        return found.stream()
                .filter(p -> only == null || only.equals(p.getId()))
                .map(ProjectResponse::of)
                .toList();
    }

    @Transactional
    public ProjectResponse update(UUID projectId, TenantRequests.Update request) {
        Project project = active(projectId);
        String name = request.name() == null ? null : request.name().strip();
        if (name != null) {
            requireNameFree(project.getCustomerId(), name, projectId);
        }
        boolean renamed = project.update(name, request.description(), request.metadata());
        flush(projects::flush, name);
        if (renamed) {
            meta.project(customers.active(project.getCustomerId()), project);
        }
        return ProjectResponse.of(project);
    }

    @Transactional
    public void delete(UUID projectId) {
        active(projectId).softDelete(Instant.now());
        LOG.info("Soft deleted project {}", projectId);
    }

    // ---------------------------------------------------------------- helpers

    private Project active(UUID projectId) {
        return projects.findActive(projectId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found"));
    }

    /** Checked first so the usual case gets a clear message; the unique index still decides races. */
    private void requireNameFree(UUID customerId, String name, UUID self) {
        projects.findActiveByName(customerId, name)
                .filter(other -> !other.getId().equals(self))
                .ifPresent(other -> {
                    throw nameTaken(name);
                });
    }

    /** Turns a unique-index violation at flush into 409 instead of a 500 at commit. */
    private static void flush(Runnable flush, String name) {
        try {
            flush.run();
        } catch (DataIntegrityViolationException e) {
            throw nameTaken(name);
        }
    }

    private static ResponseStatusException nameTaken(String name) {
        return new ResponseStatusException(HttpStatus.CONFLICT,
                "This customer already has a project named '" + name + "'");
    }
}
