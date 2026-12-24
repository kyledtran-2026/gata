package net.peaxy.gata.intake.tenant;

import jakarta.persistence.EntityManager;
import net.peaxy.gata.intake.security.ApiKeyRepository;
import net.peaxy.gata.intake.security.ApiKeys;
import net.peaxy.gata.intake.security.ApiPrincipal;
import net.peaxy.gata.intake.security.OwnerState;
import net.peaxy.gata.intake.sync.SyncKeyRepository;
import net.peaxy.gata.intake.sync.SyncKeys;
import net.peaxy.gata.intake.tenant.TenantResponses.ProjectResponse;
import net.peaxy.gata.intake.tenant.TenantResponses.TenantEventResponse;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Disabling and enabling through the services, against the real tables: keys stop and work again
 * without being written, and a project keeps its own state when its customer is disabled and enabled.
 * Every test runs in a transaction that is rolled back.
 */
@Tag("integration")
@SpringBootTest
@Transactional
class TenantDisableTest {

    @Autowired
    JdbcClient jdbc;
    @Autowired
    EntityManager entities;
    @Autowired
    CustomerService customers;
    @Autowired
    ProjectService projects;
    @Autowired
    ApiKeyRepository apiKeys;
    @Autowired
    SyncKeyRepository syncKeys;

    private static final String ADDR = "198.51.100.7";

    private UUID customer;
    private UUID manuals;
    private UUID drawings;
    private String customerKey;
    private String manualsKey;
    private String manualsSync;
    private String drawingsSync;

    @BeforeEach
    void tenant() {
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                new ApiPrincipal.Platform("config[0]"), null, AuthorityUtils.NO_AUTHORITIES));
        String tag = HexFormat.of().toHexDigits(ThreadLocalRandom.current().nextInt());
        customer = jdbc.sql("INSERT INTO gata_customers (name, object_name) VALUES (:n, :o) RETURNING id")
                .param("n", "tenant disable test " + tag).param("o", "tenant-disable-test-" + tag)
                .query(UUID.class).single();
        manuals = project("manuals", tag);
        drawings = project("drawings", tag);
        customerKey = apiKey("Customer key", null);
        manualsKey = apiKey("Manuals key", manuals);
        manualsSync = syncKey(manuals);
        drawingsSync = syncKey(drawings);
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void aDisabledProjectStopsItsKeysOnlyAndEnablingRestoresThem() {
        ProjectResponse disabled = projects.disable(manuals, "  contract ended ", ADDR);
        entities.flush();

        assertThat(disabled.state()).isEqualTo(TenantState.DISABLED);
        assertThat(disabled.disabledNote()).isEqualTo("contract ended");
        assertThat(owner(manualsKey)).isEqualTo(OwnerState.DISABLED);
        assertThat(syncs(manualsSync)).isFalse();
        assertThat(owner(customerKey)).isEqualTo(OwnerState.LIVE);
        assertThat(syncs(drawingsSync)).isTrue();

        assertThat(projects.disable(manuals, "again", ADDR).disabledNote()).as("the first reason stays").isEqualTo("contract ended");

        ProjectResponse enabled = projects.enable(manuals, ADDR);
        assertThat(enabled.state()).isEqualTo(TenantState.ENABLED);
        assertThat(enabled.disabledAt()).isNull();
        assertThat(owner(manualsKey)).isEqualTo(OwnerState.LIVE);
        assertThat(syncs(manualsSync)).isTrue();
    }

    @Test
    void enablingACustomerLeavesAProjectDisabledOnItsOwnDisabled() {
        projects.disable(manuals, null, ADDR);
        customers.disable(customer, null, ADDR);

        assertThat(projects.get(manuals).state()).isEqualTo(TenantState.DISABLED);
        assertThat(projects.get(drawings).state()).isEqualTo(TenantState.CUSTOMER_DISABLED);
        assertThat(owner(customerKey)).isEqualTo(OwnerState.DISABLED);
        assertThat(syncs(drawingsSync)).isFalse();

        assertThat(customers.enable(customer, ADDR).state()).isEqualTo(TenantState.ENABLED);
        assertThat(projects.get(manuals).state()).isEqualTo(TenantState.DISABLED);
        assertThat(projects.get(drawings).state()).isEqualTo(TenantState.ENABLED);
        assertThat(owner(manualsKey)).isEqualTo(OwnerState.DISABLED);
        assertThat(owner(customerKey)).isEqualTo(OwnerState.LIVE);
        assertThat(syncs(drawingsSync)).isTrue();
    }

    @Test
    void everyChangeLeavesOneEventThatOutlivesTheTenant() {
        projects.disable(manuals, "contract ended", ADDR);
        projects.disable(manuals, "again", ADDR);
        projects.enable(manuals, ADDR);
        projects.enable(manuals, ADDR);
        projects.delete(manuals, ADDR);
        customers.delete(customer, ADDR);
        entities.flush();

        List<TenantEventResponse> events = customers.events(customer, 100);
        assertThat(events).extracting(TenantEventResponse::event).as("a repeated request changes nothing")
                .containsExactlyInAnyOrder(TenantEvent.DISABLED, TenantEvent.ENABLED, TenantEvent.DELETED, TenantEvent.DELETED);
        assertThat(events).allSatisfy(e -> {
            assertThat(e.actor()).isEqualTo("config[0]");
            assertThat(e.remoteAddr()).isEqualTo(ADDR);
        });
        assertThat(events).filteredOn(e -> e.event() == TenantEvent.DISABLED).singleElement().satisfies(e -> {
            assertThat(e.note()).isEqualTo("contract ended");
            assertThat(e.project()).isEqualTo("manuals");
        });
        assertThat(events).filteredOn(e -> e.projectId() == null).extracting(TenantEventResponse::event)
                .containsExactly(TenantEvent.DELETED);
    }

    @Test
    void anEventCannotBeChanged() {
        customers.disable(customer, null, ADDR);
        assertThatThrownBy(() -> jdbc.sql("UPDATE gata_tenant_events SET actor = 'other' WHERE customer_id = :c")
                .param("c", customer).update()).hasMessageContaining("cannot be changed");
    }

    // ---------------------------------------------------------------- helpers

    private OwnerState owner(String key) {
        return apiKeys.findByHash(ApiKeys.sha256(key)).orElseThrow().owner();
    }

    private boolean syncs(String key) {
        return syncKeys.findActive(SyncKeys.sha256(key)).isPresent();
    }

    private UUID project(String name, String tag) {
        return jdbc.sql("INSERT INTO gata_projects (customer_id, name, object_name) VALUES (:c, :n, :o) RETURNING id")
                .param("c", customer).param("n", name).param("o", name + "-" + tag)
                .query(UUID.class).single();
    }

    private String apiKey(String title, @Nullable UUID projectId) {
        String key = ApiKeys.generate();
        jdbc.sql("""
                        INSERT INTO gata_api_keys (customer_id, project_id, scope, access_level, title, owner_contact,
                                                   key_sha256, key_prefix, created_by, expires_at)
                        VALUES (:c, CAST(:p AS uuid), :scope, 'READ', :title, 'ops@example', :sha, :prefix, 'config[0]',
                                now() + interval '30 days')
                        """)
                .param("c", customer).param("p", projectId).param("scope", projectId == null ? "CUSTOMER" : "PROJECT")
                .param("title", title).param("sha", ApiKeys.sha256(key)).param("prefix", ApiKeys.prefix(key))
                .update();
        return key;
    }

    private String syncKey(UUID projectId) {
        String key = SyncKeys.generate();
        syncKeys.insert(projectId, "Site 7", SyncKeys.sha256(key), SyncKeys.prefix(key));
        return key;
    }
}
