package net.peaxy.gata.intake.tenant;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.AccessPolicy.Holder;
import net.peaxy.gata.intake.security.access.PlatformOnly;
import net.peaxy.gata.intake.security.access.ResourceType;
import net.peaxy.gata.intake.security.access.Unscoped;
import net.peaxy.gata.intake.tenant.TenantResponses.CustomerResponse;
import net.peaxy.gata.intake.tenant.TenantResponses.ProjectResponse;
import net.peaxy.gata.intake.tenant.TenantResponses.TenantEventResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;
import java.util.List;
import java.util.UUID;

/**
 * Customer endpoints, and project endpoints that are addressed through their customer
 * (Phase 1 design, section 10). Errors are rendered as RFC 9457 problem details.
 *
 * <p>Customers themselves are created, changed and deleted with platform keys only; a customer key
 * reads its own customer and manages its projects.
 */
@RestController
@RequestMapping("/api/v1/customers")
public class CustomerController {

    private final CustomerService customers;
    private final ProjectService projects;

    public CustomerController(CustomerService customers, ProjectService projects) {
        this.customers = customers;
        this.projects = projects;
    }

    /** 201 with a Location header; 409 if an active customer already has the name. */
    @PlatformOnly
    @PostMapping
    public ResponseEntity<CustomerResponse> create(@Valid @RequestBody TenantRequests.Create request) {
        CustomerResponse created = customers.create(request);
        return ResponseEntity.created(location("/api/v1/customers/{id}", created.id())).body(created);
    }

    @Unscoped(level = Level.READ, reason = "CustomerService.list narrows a tenant key to its own customer")
    @GetMapping
    public List<CustomerResponse> list(@RequestParam(required = false) String name) {
        return customers.list(name);
    }

    @Access(type = ResourceType.CUSTOMER, param = "customerId", level = Level.READ)
    @GetMapping("/{customerId}")
    public CustomerResponse get(@PathVariable UUID customerId) {
        return customers.get(customerId);
    }

    @PlatformOnly
    @PutMapping("/{customerId}")
    public CustomerResponse update(@PathVariable UUID customerId, @Valid @RequestBody TenantRequests.Update request) {
        return customers.update(customerId, request);
    }

    /** Soft deletes the customer and its projects, and revokes their API keys and sync keys; 204. */
    @PlatformOnly
    @DeleteMapping("/{customerId}")
    public ResponseEntity<Void> delete(@PathVariable UUID customerId, HttpServletRequest http) {
        customers.delete(customerId, http.getRemoteAddr());
        return ResponseEntity.noContent().build();
    }

    /** Refuses the customer's keys and every change below it until it is enabled. Safe to repeat. */
    @PlatformOnly
    @PostMapping("/{customerId}/disable")
    public CustomerResponse disable(@PathVariable UUID customerId,
                                    @Valid @RequestBody(required = false) TenantRequests.Disable request,
                                    HttpServletRequest http) {
        return customers.disable(customerId, request == null ? null : request.note(), http.getRemoteAddr());
    }

    @PlatformOnly
    @PostMapping("/{customerId}/enable")
    public CustomerResponse enable(@PathVariable UUID customerId, HttpServletRequest http) {
        return customers.enable(customerId, http.getRemoteAddr());
    }

    /** When the customer and its projects were disabled, enabled and deleted, newest first. */
    @Access(type = ResourceType.CUSTOMER, param = "customerId", level = Level.READ, holder = Holder.CUSTOMER_KEY)
    @GetMapping("/{customerId}/events")
    public List<TenantEventResponse> events(@PathVariable UUID customerId,
                                            @RequestParam(defaultValue = "100") int limit) {
        return customers.events(customerId, limit);
    }

    /**
     * The same for every customer, or for one that is deleted and so has no resource of its own any
     * more: that is why the id is a filter here.
     */
    @PlatformOnly
    @GetMapping("/events")
    public List<TenantEventResponse> allEvents(@RequestParam(required = false) UUID customerId,
                                               @RequestParam(defaultValue = "100") int limit) {
        return customers.events(customerId, limit);
    }

    @Access(type = ResourceType.CUSTOMER, param = "customerId", level = Level.WRITE, holder = Holder.CUSTOMER_KEY)
    @PostMapping("/{customerId}/projects")
    public ResponseEntity<ProjectResponse> createProject(@PathVariable UUID customerId,
                                                         @Valid @RequestBody TenantRequests.Create request) {
        ProjectResponse created = projects.create(customerId, request);
        return ResponseEntity.created(location("/api/v1/projects/{id}", created.id())).body(created);
    }

    /** A project key gets its own project only (ProjectService.list). */
    @Access(type = ResourceType.CUSTOMER, param = "customerId", level = Level.READ)
    @GetMapping("/{customerId}/projects")
    public List<ProjectResponse> listProjects(@PathVariable UUID customerId,
                                              @RequestParam(required = false) String name) {
        return projects.list(customerId, name);
    }

    private static URI location(String path, UUID id) {
        return ServletUriComponentsBuilder.fromCurrentContextPath().path(path).buildAndExpand(id).toUri();
    }
}
