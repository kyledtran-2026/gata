package net.peaxy.gata.intake.security.keys;

import net.peaxy.gata.intake.security.ApiKeys;
import net.peaxy.gata.intake.security.KeyEvent;
import net.peaxy.gata.intake.security.KeyScope;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.keys.ApiKeyAdminStore.AdminEvent;
import net.peaxy.gata.intake.security.keys.ApiKeyAdminStore.KeyDetails;
import net.peaxy.gata.intake.security.keys.ApiKeyAdminStore.KeyEventRow;
import net.peaxy.gata.intake.security.keys.ApiKeyAdminStore.KeyFilter;
import net.peaxy.gata.intake.security.keys.ApiKeyAdminStore.NewKey;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link ApiKeyAdminRepository} against the real tables: what the in-memory store of
 * ApiKeyServiceTest only imitates. Each change and its event are one statement; a write that
 * matches no row writes no event; the unique title index is translated to TitleTaken. Every test
 * runs in a transaction that is rolled back.
 */
@Tag("integration")
@SpringBootTest
@Transactional
class ApiKeyAdminRepositoryTest {

    private static final AdminEvent BY_PLATFORM = new AdminEvent("config[0]", "198.51.100.7", Map.of("reason", "test"));

    @Autowired
    JdbcClient jdbc;
    @Autowired
    ApiKeyAdminRepository repository;

    private UUID customer;
    private UUID project;

    @BeforeEach
    void createTenant() {
        String tag = HexFormat.of().toHexDigits(ThreadLocalRandom.current().nextInt());
        customer = jdbc.sql("INSERT INTO gata_customers (name, object_name) VALUES (:n, :o) RETURNING id")
                .param("n", "key repository test " + tag).param("o", "key-repository-test-" + tag)
                .query(UUID.class).single();
        project = jdbc.sql("INSERT INTO gata_projects (customer_id, name, object_name) VALUES (:c, 'manuals', :o) RETURNING id")
                .param("c", customer).param("o", "manuals-" + tag)
                .query(UUID.class).single();
    }

    @Test
    void aCreatedKeyHasExactlyOneEventWrittenWithIt() {
        ApiKeyRow key = create("CI", null, List.of("10.0.0.0/8", "2001:db8:0:0:0:0:0:0/32"));

        assertThat(key.customerId()).isEqualTo(customer);
        assertThat(key.state(Instant.now())).isEqualTo(KeyState.ACTIVE);
        assertThat(key.allowedCidrs()).as("as Postgres prints them").containsExactly("10.0.0.0/8", "2001:db8::/32");
        List<KeyEventRow> events = repository.events(key.id(), 10);
        assertThat(events).extracting(KeyEventRow::event).containsExactly(KeyEvent.CREATED);
        assertThat(events.getFirst().actor()).isEqualTo("config[0]");
        assertThat(events.getFirst().remoteAddr()).isEqualTo("198.51.100.7");
        assertThat(events.getFirst().details()).containsEntry("reason", "test");
    }

    @Test
    void updateAndRevokeOfARevokedKeyChangeNothingAndWriteNothing() {
        ApiKeyRow key = create("Leaky", null, List.of());

        assertThat(repository.update(customer, key.id(), details("Leaky 2", List.of()), BY_PLATFORM)).isPresent();
        ApiKeyRow revoked = repository.revoke(customer, key.id(), RevokeReason.COMPROMISED, "in a ticket", BY_PLATFORM)
                .orElseThrow();
        assertThat(revoked.revokedBy()).isEqualTo("config[0]");

        AdminEvent later = new AdminEvent("someone-else", null, Map.of());
        assertThat(repository.update(customer, key.id(), details("Leaky 3", List.of()), later)).isEmpty();
        assertThat(repository.revoke(customer, key.id(), RevokeReason.NOT_NEEDED, null, later)).isEmpty();

        assertThat(repository.events(key.id(), 10)).extracting(KeyEventRow::event)
                .containsExactly(KeyEvent.REVOKED, KeyEvent.UPDATED, KeyEvent.CREATED);
        ApiKeyRow now = repository.find(customer, key.id()).orElseThrow();
        assertThat(now.title()).isEqualTo("Leaky 2");
        assertThat(now.revokeReason()).isEqualTo(RevokeReason.COMPROMISED);
        assertThat(now.revokeNote()).isEqualTo("in a ticket");
    }

    @Test
    void aKeyIsOnlyFoundThroughItsOwnCustomer() {
        ApiKeyRow key = create("Mine", null, List.of());

        assertThat(repository.find(UUID.randomUUID(), key.id())).isEmpty();
        assertThat(repository.update(UUID.randomUUID(), key.id(), details("Theirs", List.of()), BY_PLATFORM)).isEmpty();
        assertThat(repository.revoke(UUID.randomUUID(), key.id(), RevokeReason.NOT_NEEDED, null, BY_PLATFORM)).isEmpty();
        assertThat(repository.events(key.id(), 10)).hasSize(1);
    }

    @Test
    void theListFiltersByProjectStateAndExpiry() {
        ApiKeyRow customerKey = create("Customer key", null, List.of());
        ApiKeyRow projectKey = create("Project key", project, List.of());
        repository.revoke(customer, customerKey.id(), RevokeReason.NOT_NEEDED, null, BY_PLATFORM);
        Instant now = Instant.now();

        assertThat(ids(new KeyFilter(null, null, now, null))).containsExactly(projectKey.id(), customerKey.id());
        assertThat(ids(new KeyFilter(project, null, now, null))).containsExactly(projectKey.id());
        assertThat(ids(new KeyFilter(null, KeyState.REVOKED, now, null))).containsExactly(customerKey.id());
        assertThat(ids(new KeyFilter(null, KeyState.ACTIVE, now, null))).containsExactly(projectKey.id());
        assertThat(ids(new KeyFilter(null, null, now, now.plus(Duration.ofDays(31))))).containsExactly(projectKey.id());
        assertThat(ids(new KeyFilter(null, null, now, now.plus(Duration.ofDays(29))))).isEmpty();
    }

    @Test
    void keysOfASoftDeletedProjectAreLeftOut() {
        ApiKeyRow projectKey = create("Project key", project, List.of());
        jdbc.sql("UPDATE gata_projects SET deleted_at = now() WHERE id = :p").param("p", project).update();

        assertThat(repository.find(customer, projectKey.id())).isEmpty();
        assertThat(repository.find(projectKey.id())).isEmpty();
        assertThat(ids(new KeyFilter(null, null, Instant.now(), null))).isEmpty();
    }

    @Test
    void keysOfADisabledOwnerAreListedAsDisabled() {
        ApiKeyRow customerKey = create("Customer key", null, List.of());
        ApiKeyRow projectKey = create("Project key", project, List.of());
        ApiKeyRow revoked = create("Revoked", project, List.of());
        repository.revoke(customer, revoked.id(), RevokeReason.NOT_NEEDED, null, BY_PLATFORM);
        jdbc.sql("UPDATE gata_projects SET disabled_at = now(), disabled_by = 'test' WHERE id = :p").param("p", project).update();
        Instant now = Instant.now();

        assertThat(repository.find(customer, projectKey.id()).orElseThrow().state(now)).isEqualTo(KeyState.DISABLED);
        assertThat(repository.find(customer, revoked.id()).orElseThrow().state(now)).isEqualTo(KeyState.REVOKED);
        assertThat(ids(new KeyFilter(null, KeyState.DISABLED, now, null))).containsExactly(projectKey.id());
        assertThat(ids(new KeyFilter(null, KeyState.ACTIVE, now, null))).containsExactly(customerKey.id());

        jdbc.sql("UPDATE gata_customers SET disabled_at = now(), disabled_by = 'test' WHERE id = :c").param("c", customer).update();
        assertThat(ids(new KeyFilter(null, KeyState.ACTIVE, now, null))).isEmpty();
    }

    @Test
    void deletingAProjectRevokesItsKeysOnly() {
        ApiKeyRow customerKey = create("Customer key", null, List.of());
        ApiKeyRow projectKey = create("Project key", project, List.of());

        assertThat(repository.revokeOwned(customer, project, BY_PLATFORM)).isEqualTo(1);

        ApiKeyRow revoked = repository.find(customer, projectKey.id()).orElseThrow();
        assertThat(revoked.revokeReason()).isEqualTo(RevokeReason.OWNER_DELETED);
        assertThat(revoked.revokedBy()).isEqualTo("config[0]");
        assertThat(repository.find(customer, customerKey.id()).orElseThrow().revoked()).isFalse();
        assertThat(repository.events(projectKey.id(), 10)).extracting(KeyEventRow::event)
                .containsExactlyInAnyOrder(KeyEvent.REVOKED, KeyEvent.CREATED);
        assertThat(repository.events(customerKey.id(), 10)).extracting(KeyEventRow::event)
                .containsExactly(KeyEvent.CREATED);
    }

    @Test
    void deletingACustomerRevokesEveryLiveKeyOnceAndKeepsEarlierRevocations() {
        ApiKeyRow leaked = create("Leaked", null, List.of());
        repository.revoke(customer, leaked.id(), RevokeReason.COMPROMISED, null, BY_PLATFORM);
        create("Customer key", null, List.of());
        create("Project key", project, List.of());

        assertThat(repository.revokeOwned(UUID.randomUUID(), null, BY_PLATFORM)).as("another customer").isZero();
        assertThat(repository.revokeOwned(customer, null, BY_PLATFORM)).isEqualTo(2);
        assertThat(repository.revokeOwned(customer, null, BY_PLATFORM)).as("nothing left").isZero();
        assertThat(repository.find(customer, leaked.id()).orElseThrow().revokeReason())
                .isEqualTo(RevokeReason.COMPROMISED);
    }

    @Test
    void aRevokedKeyGivesItsTitleBack() {
        ApiKeyRow first = create("CI pipeline", null, List.of());
        assertThat(repository.titleTaken(customer, "ci PIPELINE", null)).isTrue();
        assertThat(repository.titleTaken(customer, "ci PIPELINE", first.id())).as("except itself").isFalse();

        repository.revoke(customer, first.id(), RevokeReason.ROTATED, null, BY_PLATFORM);
        assertThat(repository.titleTaken(customer, "CI pipeline", null)).isFalse();
        assertThat(create("ci pipeline", null, List.of()).title()).isEqualTo("ci pipeline");
    }

    /** Last in its transaction: the failed insert aborts it, and the rollback ends it. */
    @Test
    void aDuplicateLiveTitleIsTitleTaken() {
        create("CI pipeline", null, List.of());

        assertThatThrownBy(() -> create("CI PIPELINE", null, List.of()))
                .isInstanceOf(ApiKeyException.TitleTaken.class)
                .hasMessageContaining("CI PIPELINE");
    }

    // ---------------------------------------------------------------- helpers

    private ApiKeyRow create(String title, @Nullable UUID projectId, List<String> cidrs) {
        String key = ApiKeys.generate();
        return repository.create(new NewKey(customer, projectId, projectId == null ? KeyScope.CUSTOMER : KeyScope.PROJECT,
                Level.READ, details(title, cidrs), ApiKeys.sha256(key), ApiKeys.prefix(key), null, "config[0]",
                Instant.now().plus(Duration.ofDays(30)).truncatedTo(ChronoUnit.SECONDS)), BY_PLATFORM);
    }

    private static KeyDetails details(String title, List<String> cidrs) {
        return new KeyDetails(title, null, "ops@example", cidrs);
    }

    private List<UUID> ids(KeyFilter filter) {
        return repository.list(customer, filter).stream().map(ApiKeyRow::id).toList();
    }
}
