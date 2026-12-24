package net.peaxy.gata.intake.security.access;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * {@link JdbcTenantResolver} against the real schema, after Flyway. Every test runs in a transaction
 * that is rolled back, so the rows it creates never reach the stack's database.
 *
 * <p>Every resource type's query runs, which catches a renamed table or column. Owners are checked on
 * the chain customer, project, upload source, document, version, run, chunk, on API keys, and on
 * profiles; the soft-delete rule on all of them. The rows are inserted as the application inserts
 * them, so a new required column fails here first: add it to the fixture.
 */
@Tag("integration")
@SpringBootTest
@Transactional
class TenantResolverTest {

    @Autowired
    JdbcClient jdbc;
    @Autowired
    JdbcTenantResolver resolver;

    private UUID customer;
    private UUID project;
    private UUID source;
    private UUID document;
    private UUID run;
    private UUID chunk;
    private UUID apiKey;

    @BeforeEach
    void createRows() {
        String tag = HexFormat.of().toHexDigits(ThreadLocalRandom.current().nextInt());
        customer = id("INSERT INTO gata_customers (name, object_name) VALUES (:n, :o) RETURNING id",
                "resolver test " + tag, "resolver-test-" + tag);
        project = jdbc.sql("INSERT INTO gata_projects (customer_id, name, object_name) VALUES (:c, :n, :o) RETURNING id")
                .param("c", customer).param("n", "manuals").param("o", "manuals-" + tag)
                .query(UUID.class).single();
        // Every document belongs to a source; uploads go to the project's one UPLOAD source.
        source = jdbc.sql("INSERT INTO gata_sources (project_id, type, name) VALUES (:p, 'UPLOAD', 'Uploads') RETURNING id")
                .param("p", project).query(UUID.class).single();
        document = jdbc.sql("""
                        INSERT INTO gata_documents (project_id, source_id, external_id, original_filename, file_ext,
                                                    object_name)
                        SELECT :p, :s, lower('TM-1234.' || t.id), 'TM-1234.' || t.id, t.id, 'tm-1234'
                        FROM gata_doctypes t ORDER BY t.id LIMIT 1
                        RETURNING id
                        """)
                .param("p", project).param("s", source).query(UUID.class).single();
        UUID version = jdbc.sql("""
                        INSERT INTO gata_document_versions (document_id, version_no, sha256, size_bytes, source_key)
                        VALUES (:d, 1, repeat('a', 64), 1, 'resolver-test/source')
                        RETURNING id
                        """)
                .param("d", document).query(UUID.class).single();
        run = jdbc.sql("""
                        INSERT INTO gata_ingestion_runs (version_id, run_no, steps, current_step, step_status, object_prefix)
                        VALUES (:v, 1, ARRAY[gata_first_step(), gata_last_step()], gata_first_step(), 'PENDING',
                                'resolver-test/')
                        RETURNING id
                        """)
                .param("v", version).query(UUID.class).single();
        chunk = jdbc.sql("""
                        INSERT INTO gata_chunks (ingestion_run_id, project_id, document_id, ordinal, kind, section_no,
                                                 text, token_count, tokenizer_sha256, first_page_idx, last_page_idx,
                                                 embed_sha256, chunker_version)
                        VALUES (:r, :p, :d, 1, 'TEXT', 0, 'Torque', 1, repeat('a', 64), 0, 0,
                                encode(sha256(convert_to(gata_chunk_embed_text('', 'Torque'), 'UTF8')), 'hex'), 'test')
                        RETURNING id
                        """)
                .param("r", run).param("p", project).param("d", document).query(UUID.class).single();
        apiKey = jdbc.sql("""
                        INSERT INTO gata_api_keys (customer_id, scope, access_level, title, owner_contact, key_sha256,
                                                   key_prefix, created_by, expires_at)
                        VALUES (:c, 'CUSTOMER', 'READ', 'Resolver test', 'ops@example', repeat('b', 64),
                                'gak_resolver', 'config[0]', now() + interval '1 day')
                        RETURNING id
                        """)
                .param("c", customer).query(UUID.class).single();
    }

    @Test
    void everyQueryRunsAgainstTheSchemaAndAMissingRowIsEmpty() {
        for (ResourceType type : ResourceType.values()) {
            UUID missing = UUID.randomUUID();
            assertThatCode(() -> assertThat(resolver.owner(type, missing)).as(type.name()).isEmpty())
                    .as("the %s query must run against the current schema", type)
                    .doesNotThrowAnyException();
        }
    }

    @Test
    void theChainResolvesToItsProject() {
        Owner.OfProject owner = new Owner.OfProject(customer, project);
        assertThat(resolver.owner(ResourceType.CUSTOMER, customer)).contains(new Owner.OfCustomer(customer));
        assertThat(resolver.owner(ResourceType.PROJECT, project)).contains(owner);
        assertThat(resolver.owner(ResourceType.SOURCE, source)).contains(owner);
        assertThat(resolver.owner(ResourceType.DOCUMENT, document)).contains(owner);
        assertThat(resolver.owner(ResourceType.RUN, run)).contains(owner);
        assertThat(resolver.owner(ResourceType.CHUNK, chunk)).contains(owner);
        assertThat(resolver.owner(ResourceType.API_KEY, apiKey)).contains(new Owner.OfCustomer(customer));
    }

    @Test
    void aDisabledOwnerStillResolvesAndIsNamed() {
        Owner ofProject = new Owner.OfProject(customer, project);
        Owner ofCustomer = new Owner.OfCustomer(customer);
        assertThat(resolver.disabledBy(ofProject)).isEmpty();
        assertThat(resolver.disabledBy(ofCustomer)).isEmpty();

        jdbc.sql("UPDATE gata_projects SET disabled_at = now(), disabled_by = 'test' WHERE id = :p").param("p", project).update();
        assertThat(resolver.owner(ResourceType.RUN, run)).contains(ofProject);
        assertThat(resolver.disabledBy(ofProject)).contains(ResourceType.PROJECT);
        assertThat(resolver.disabledBy(ofCustomer)).isEmpty();

        jdbc.sql("UPDATE gata_customers SET disabled_at = now(), disabled_by = 'test' WHERE id = :c").param("c", customer).update();
        assertThat(resolver.disabledBy(ofProject)).as("the customer first").contains(ResourceType.CUSTOMER);
        assertThat(resolver.disabledBy(ofCustomer)).contains(ResourceType.CUSTOMER);
        assertThat(resolver.disabledBy(new Owner.Shared())).isEmpty();
    }

    @Test
    void aSoftDeletedProjectHidesEverythingBelowIt() {
        jdbc.sql("UPDATE gata_projects SET deleted_at = now() WHERE id = :p").param("p", project).update();

        assertThat(resolver.owner(ResourceType.PROJECT, project)).isEmpty();
        assertThat(resolver.owner(ResourceType.SOURCE, source)).isEmpty();
        assertThat(resolver.owner(ResourceType.DOCUMENT, document)).isEmpty();
        assertThat(resolver.owner(ResourceType.RUN, run)).isEmpty();
        assertThat(resolver.owner(ResourceType.CHUNK, chunk)).isEmpty();
        assertThat(resolver.owner(ResourceType.CUSTOMER, customer)).as("the customer is not deleted").isPresent();
    }

    @Test
    void aSoftDeletedCustomerHidesItsProjectsAndKeys() {
        jdbc.sql("UPDATE gata_customers SET deleted_at = now() WHERE id = :c").param("c", customer).update();

        assertThat(resolver.owner(ResourceType.CUSTOMER, customer)).isEmpty();
        assertThat(resolver.owner(ResourceType.PROJECT, project)).isEmpty();
        assertThat(resolver.owner(ResourceType.RUN, run)).isEmpty();
        assertThat(resolver.owner(ResourceType.API_KEY, apiKey)).isEmpty();
    }

    /** Built-in profiles are written at startup; without one there is nothing to resolve. */
    @Test
    void builtInProfilesAreSharedAndACustomersOwnFollowsItsCustomer() {
        Optional<UUID> builtin = jdbc.sql("SELECT id FROM gata_question_profiles WHERE customer_id IS NULL LIMIT 1")
                .query(UUID.class).optional();
        assumeThat(builtin).as("a built-in question profile").isPresent();
        assertThat(resolver.owner(ResourceType.QUESTION_PROFILE, builtin.get())).contains(new Owner.Shared());

        UUID own = jdbc.sql("""
                        INSERT INTO gata_question_profiles (customer_id, name, version, description, source, definition,
                                                            sha256, builtin)
                        SELECT :c, 'resolver-test', 1, description, source, definition, sha256, false
                        FROM gata_question_profiles WHERE id = :b
                        RETURNING id
                        """)
                .param("c", customer).param("b", builtin.get()).query(UUID.class).single();
        assertThat(resolver.owner(ResourceType.QUESTION_PROFILE, own)).contains(new Owner.OfCustomer(customer));

        jdbc.sql("UPDATE gata_customers SET deleted_at = now() WHERE id = :c").param("c", customer).update();
        assertThat(resolver.owner(ResourceType.QUESTION_PROFILE, own)).isEmpty();
        assertThat(resolver.owner(ResourceType.QUESTION_PROFILE, builtin.get())).as("built-ins stay").isPresent();

        jdbc.sql("SELECT id FROM gata_extraction_profiles WHERE customer_id IS NULL LIMIT 1")
                .query(UUID.class).optional()
                .ifPresent(e -> assertThat(resolver.owner(ResourceType.EXTRACTION_PROFILE, e)).contains(new Owner.Shared()));
    }

    private UUID id(String sql, String name, String objectName) {
        return jdbc.sql(sql).param("n", name).param("o", objectName).query(UUID.class).single();
    }
}
