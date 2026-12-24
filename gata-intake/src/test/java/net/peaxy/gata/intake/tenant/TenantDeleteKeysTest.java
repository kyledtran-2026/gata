package net.peaxy.gata.intake.tenant;

import jakarta.persistence.EntityManager;
import net.peaxy.gata.intake.security.ApiKeyRepository;
import net.peaxy.gata.intake.security.ApiKeys;
import net.peaxy.gata.intake.security.ApiPrincipal;
import net.peaxy.gata.intake.security.OwnerState;
import net.peaxy.gata.intake.security.StoredKey;
import net.peaxy.gata.intake.sync.SyncKeyRepository;
import net.peaxy.gata.intake.sync.SyncKeys;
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
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Deleting a customer or project through its service, against the real tables: the JPA soft delete
 * and the JDBC revocations are one transaction, and afterwards neither kind of key authenticates.
 * Every test runs in a transaction that is rolled back.
 */
@Tag("integration")
@SpringBootTest
@Transactional
class TenantDeleteKeysTest {

    private static final String ADDR = "198.51.100.7";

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
                .param("n", "tenant delete test " + tag).param("o", "tenant-delete-test-" + tag)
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
    void deletingAProjectEndsItsKeysAndLeavesTheOthers() {
        projects.delete(manuals, ADDR);
        entities.flush();

        assertEnded(manualsKey);
        assertThat(syncKeys.findActive(SyncKeys.sha256(manualsSync))).isEmpty();
        StoredKey other = apiKeys.findByHash(ApiKeys.sha256(customerKey)).orElseThrow();
        assertThat(other.revokedAt()).isNull();
        assertThat(other.owner()).isEqualTo(OwnerState.LIVE);
        assertThat(syncKeys.findActive(SyncKeys.sha256(drawingsSync))).isPresent();
    }

    @Test
    void deletingACustomerEndsEveryKeyAndRecordsWhoDidIt() {
        customers.delete(customer, ADDR);
        entities.flush();

        assertEnded(customerKey);
        assertEnded(manualsKey);
        assertThat(syncKeys.findActive(SyncKeys.sha256(manualsSync))).isEmpty();
        assertThat(syncKeys.findActive(SyncKeys.sha256(drawingsSync))).isEmpty();
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM gata_api_key_events
                        WHERE customer_id = :c AND event = 'REVOKED' AND actor = 'config[0]'
                          AND host(remote_addr) = :addr AND details ->> 'reason' = 'OWNER_DELETED'
                        """)
                .param("c", customer).param("addr", ADDR).query(Integer.class).single()).isEqualTo(2);
    }

    /** What only the owner check catches: keys that were never revoked, as if created during the delete. */
    @Test
    void aKeyLeftUnrevokedUnderADeletedOwnerDoesNotAuthenticate() {
        jdbc.sql("UPDATE gata_customers SET deleted_at = now() WHERE id = :c").param("c", customer).update();

        assertThat(apiKeys.findByHash(ApiKeys.sha256(customerKey)).orElseThrow().owner()).isEqualTo(OwnerState.DELETED);
        assertThat(syncKeys.findActive(SyncKeys.sha256(manualsSync))).isEmpty();
    }

    // ---------------------------------------------------------------- helpers

    private void assertEnded(String key) {
        StoredKey stored = apiKeys.findByHash(ApiKeys.sha256(key)).orElseThrow();
        assertThat(stored.revokedAt()).isNotNull();
        assertThat(stored.owner()).isEqualTo(OwnerState.DELETED);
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
