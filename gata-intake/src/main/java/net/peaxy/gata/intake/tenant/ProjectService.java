package net.peaxy.gata.intake.tenant;

import net.peaxy.gata.intake.security.access.AccessGuard;
import net.peaxy.gata.intake.tenant.TenantResponses.ProjectResponse;
import org.jspecify.annotations.Nullable;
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
    private final TenantKeyRevoker keys;
    private final TenantEventRepository events;

    public ProjectService(ProjectRepository projects, CustomerService customers, TenantMetaWriter meta,
                          AccessGuard access, TenantKeyRevoker keys, TenantEventRepository events) {
        this.projects = projects;
        this.customers = customers;
        this.meta = meta;
        this.access = access;
        this.keys = keys;
        this.events = events;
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
        return ProjectResponse.of(project, customer);
    }

    @Transactional(readOnly = true)
    public ProjectResponse get(UUID projectId) {
        return response(active(projectId));
    }

    /**
     * Active projects of the customer, or the one with this name (case-insensitive) as a list of zero
     * or one. 404 if the customer does not exist, so an empty list always means "no projects". A
     * project key sees only its own project; the endpoint has already checked the customer.
     */
    @Transactional(readOnly = true)
    public List<ProjectResponse> list(UUID customerId, String name) {
        Customer customer = customers.active(customerId);
        UUID only = access.reach().projectId();
        List<Project> found = name == null || name.isBlank()
                ? projects.findAllActive(customerId)
                : projects.findActiveByName(customerId, name.strip()).stream().toList();
        return found.stream()
                .filter(p -> only == null || only.equals(p.getId()))
                .map(p -> ProjectResponse.of(p, customer))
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
        return response(project);
    }

    /**
     * Disables the project: its project and sync keys are refused, and nothing below it can be changed.
     * Keys of the customer still read it. Disabling a disabled project changes nothing.
     *
     * @param remoteAddr client address, recorded with the event
     */
    @Transactional
    public ProjectResponse disable(UUID projectId, @Nullable String note, @Nullable String remoteAddr) {
        Project project = lockActive(projectId);
        String by = access.caller().keyRef();
        if (project.disable(Instant.now(), by, note)) {
            projects.flush();
            events.record(TenantEvent.DISABLED, project.getCustomerId(), projectId, by, remoteAddr,
                    project.getDisabledNote());
            LOG.info("Disabled project {} by {}", projectId, by);
        }
        return response(project);
    }

    /**
     * Enables the project; the keys that worked before work again. While its customer is disabled, its
     * state becomes CUSTOMER_DISABLED and it stays unusable.
     */
    @Transactional
    public ProjectResponse enable(UUID projectId, @Nullable String remoteAddr) {
        Project project = lockActive(projectId);
        String by = access.caller().keyRef();
        if (project.enable()) {
            projects.flush();
            events.record(TenantEvent.ENABLED, project.getCustomerId(), projectId, by, remoteAddr, null);
            LOG.info("Enabled project {} by {}", projectId, by);
        }
        return response(project);
    }

    /**
     * Soft deletes the project and revokes its project keys and sync keys. Keys of the customer are
     * left as they are.
     *
     * @param remoteAddr client address, recorded with the event and the revocations
     */
    @Transactional
    public void delete(UUID projectId, @Nullable String remoteAddr) {
        Project project = lockActive(projectId);
        project.softDelete(Instant.now());
        TenantKeyRevoker.Revoked revoked = keys.ofProject(project.getCustomerId(), projectId, remoteAddr);
        events.record(TenantEvent.DELETED, project.getCustomerId(), projectId, access.caller().keyRef(), remoteAddr, null);
        LOG.info("Soft deleted project {}; revoked {} API keys and {} sync keys", projectId, revoked.apiKeys(),
                revoked.syncKeys());
    }

    // ---------------------------------------------------------------- helpers

    private ProjectResponse response(Project project) {
        return ProjectResponse.of(project, customers.active(project.getCustomerId()));
    }

    private Project active(UUID projectId) {
        return projects.findActive(projectId).orElseThrow(() -> notFound(projectId));
    }

    /** Like {@link #active} but locks the row, for changes that must not overlap. */
    private Project lockActive(UUID projectId) {
        return projects.lockActive(projectId).orElseThrow(() -> notFound(projectId));
    }

    private static ResponseStatusException notFound(UUID projectId) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found");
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
