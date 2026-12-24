package net.peaxy.gata.intake.tenant;

import net.peaxy.gata.intake.security.access.AccessGuard;
import net.peaxy.gata.intake.tenant.TenantResponses.CustomerResponse;
import net.peaxy.gata.intake.tenant.TenantResponses.TenantEventResponse;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Customers (Phase 1 design, section 9). Soft-deleted customers behave as if they did not exist:
 * every lookup returns 404 and their names can be reused. The purge job removes them later.
 *
 * <p>With {@code gata.tenancy.single-customer} on, a second active customer is refused
 * (docs/intake/tenancy-readiness.md, "Single-customer guard").
 */
@Service
@EnableConfigurationProperties(TenancyProperties.class)
public class CustomerService {

    private static final Logger LOG = LoggerFactory.getLogger(CustomerService.class);
    private static final int MAX_EVENTS = 1000;

    private final CustomerRepository customers;
    private final ProjectRepository projects;
    private final TenantMetaWriter meta;
    private final AccessGuard access;
    private final TenancyProperties tenancy;
    private final TenantKeyRevoker keys;
    private final TenantEventRepository events;

    public CustomerService(CustomerRepository customers, ProjectRepository projects, TenantMetaWriter meta,
                           AccessGuard access, TenancyProperties tenancy, TenantKeyRevoker keys,
                           TenantEventRepository events) {
        this.customers = customers;
        this.projects = projects;
        this.meta = meta;
        this.access = access;
        this.tenancy = tenancy;
        this.keys = keys;
        this.events = events;
        if (tenancy.singleCustomer()) {
            LOG.info("Single-customer guard on (gata.tenancy.single-customer): a second active customer is refused");
        }
    }

    @Transactional
    public CustomerResponse create(TenantRequests.Create request) {
        requireRoomForCustomer();
        String name = request.name().strip();
        requireNameFree(name, null);
        Customer customer = new Customer(name, request.description(), request.metadata());
        flush(() -> customers.saveAndFlush(customer), name);
        meta.customer(customer);
        LOG.info("Created customer {} ({})", customer.getId(), customer.getObjectName());
        return CustomerResponse.of(customer);
    }

    @Transactional(readOnly = true)
    public CustomerResponse get(UUID customerId) {
        return CustomerResponse.of(active(customerId));
    }

    /**
     * Active customers the caller can reach, or the one with this name (case-insensitive) as a list
     * of zero or one. A customer or project key sees only its own customer, so another customer's
     * name finds nothing rather than revealing that it exists.
     */
    @Transactional(readOnly = true)
    public List<CustomerResponse> list(String name) {
        UUID only = access.reach().customerId();
        List<Customer> found = name == null || name.isBlank()
                ? only == null ? customers.findAllActive() : customers.findActive(only).stream().toList()
                : customers.findActiveByName(name.strip()).stream().toList();
        return found.stream()
                .filter(c -> only == null || only.equals(c.getId()))
                .map(CustomerResponse::of)
                .toList();
    }

    @Transactional
    public CustomerResponse update(UUID customerId, TenantRequests.Update request) {
        Customer customer = active(customerId);
        String name = request.name() == null ? null : request.name().strip();
        if (name != null) {
            requireNameFree(name, customerId);
        }
        boolean renamed = customer.update(name, request.description(), request.metadata());
        flush(customers::flush, name);
        if (renamed) {
            meta.customer(customer);
        }
        return CustomerResponse.of(customer);
    }

    /**
     * Soft deletes the customer and all its projects with the same timestamp, and revokes their API
     * keys and sync keys.
     *
     * @param remoteAddr client address, recorded with the event and the revocations
     */
    @Transactional
    public void delete(UUID customerId, @Nullable String remoteAddr) {
        Customer customer = customers.lockActive(customerId).orElseThrow(() -> notFound(customerId));
        Instant now = Instant.now();
        customer.softDelete(now);
        int deletedProjects = projects.softDeleteByCustomer(customerId, now);
        TenantKeyRevoker.Revoked revoked = keys.ofCustomer(customerId, remoteAddr);
        events.record(TenantEvent.DELETED, customerId, null, access.caller().keyRef(), remoteAddr, null);
        LOG.info("Soft deleted customer {} and {} projects; revoked {} API keys and {} sync keys", customerId,
                deletedProjects, revoked.apiKeys(), revoked.syncKeys());
    }

    /**
     * Disables the customer: its keys and its projects' keys are refused, and nothing below it can be
     * changed. Its projects' own state is not touched, so one disabled on its own stays disabled when
     * the customer is enabled. Disabling a disabled customer changes nothing.
     *
     * @param remoteAddr client address, recorded with the event
     */
    @Transactional
    public CustomerResponse disable(UUID customerId, @Nullable String note, @Nullable String remoteAddr) {
        Customer customer = lockActive(customerId);
        String by = access.caller().keyRef();
        if (customer.disable(Instant.now(), by, note)) {
            customers.flush();
            events.record(TenantEvent.DISABLED, customerId, null, by, remoteAddr, customer.getDisabledNote());
            LOG.info("Disabled customer {} by {}", customerId, by);
        }
        return CustomerResponse.of(customer);
    }

    /** Enables the customer; the keys that worked before work again. */
    @Transactional
    public CustomerResponse enable(UUID customerId, @Nullable String remoteAddr) {
        Customer customer = lockActive(customerId);
        String by = access.caller().keyRef();
        if (customer.enable()) {
            customers.flush();
            events.record(TenantEvent.ENABLED, customerId, null, by, remoteAddr, null);
            LOG.info("Enabled customer {} by {}", customerId, by);
        }
        return CustomerResponse.of(customer);
    }

    /**
     * When the customer and its projects were disabled, enabled and deleted, by which key and why;
     * newest first. The endpoint has checked who may read it.
     *
     * @param customerId null for every customer
     */
    @Transactional(readOnly = true)
    public List<TenantEventResponse> events(@Nullable UUID customerId, int limit) {
        if (limit < 1 || limit > MAX_EVENTS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be between 1 and " + MAX_EVENTS);
        }
        return events.list(customerId, limit);
    }

    // ---------------------------------------------------------------- shared with ProjectService

    /** The customer, or 404 if it does not exist or is soft deleted. */
    Customer active(UUID customerId) {
        return customers.findActive(customerId).orElseThrow(() -> notFound(customerId));
    }

    /** Like {@link #active} but locks the row; used for changes that must not overlap. */
    Customer lockActive(UUID customerId) {
        return customers.lockActive(customerId).orElseThrow(() -> notFound(customerId));
    }

    // ---------------------------------------------------------------- helpers

    /**
     * The single-customer guard. Checked before the name, so a second customer is refused for what
     * it is, not because its name happens to be taken. The advisory lock is taken only when the
     * guard is on, so shared deployments create customers without waiting on each other.
     */
    private void requireRoomForCustomer() {
        if (!tenancy.singleCustomer()) {
            return;
        }
        customers.lockCustomerCreation();
        if (customers.countActive() > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This deployment serves one customer (gata.tenancy.single-customer=true); "
                            + "a second active customer cannot be created");
        }
    }

    /** Checked first so the usual case gets a clear message; the unique index still decides races. */
    private void requireNameFree(String name, UUID self) {
        customers.findActiveByName(name)
                .filter(other -> !other.getId().equals(self))
                .ifPresent(other -> {
                    throw nameTaken(name);
                });
    }

    /**
     * Runs the flush so a unique-index violation (two requests creating the same name at once)
     * surfaces here as 409 instead of as a 500 at commit.
     */
    private static void flush(Runnable flush, String name) {
        try {
            flush.run();
        } catch (DataIntegrityViolationException e) {
            throw nameTaken(name);
        }
    }

    private static ResponseStatusException nameTaken(String name) {
        return new ResponseStatusException(HttpStatus.CONFLICT, "A customer named '" + name + "' already exists");
    }

    private static ResponseStatusException notFound(UUID customerId) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer " + customerId + " not found");
    }
}
