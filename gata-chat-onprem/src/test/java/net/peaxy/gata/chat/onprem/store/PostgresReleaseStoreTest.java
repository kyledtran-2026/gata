package net.peaxy.gata.chat.onprem.store;

import net.peaxy.gata.chat.core.error.ChatException;
import net.peaxy.gata.chat.core.store.ReleaseStore;
import net.peaxy.gata.chat.core.store.ReleaseStoreContract;
import net.peaxy.gata.chat.core.store.SampleRelease;
import net.peaxy.gata.core.embedding.Vectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The store contract on the development Postgres, and what is particular to Postgres. Uses a database
 * of its own, so it never touches the releases loaded for development.
 */
@Tag("integration")
@SpringBootTest(properties = {"gata.chat.dev-setup=true", "gata.chat.database.name=gata-chat-test",
        "gata.chat.models.startup-check.mode=OFF"})
class PostgresReleaseStoreTest extends ReleaseStoreContract {

    @Autowired
    PostgresReleaseStore store;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    JdbcTemplate template;
    @Autowired
    PlatformTransactionManager transactions;

    @Override
    protected ReleaseStore store() {
        return store;
    }

    @AfterEach
    void removeProject() {
        schemas().forEach(schema -> jdbc.sql("DROP SCHEMA IF EXISTS " + new SchemaName(schema) + " CASCADE").update());
        jdbc.sql("UPDATE catalog.projects SET active_release_id = NULL, previous_release_id = NULL WHERE id = :id")
                .param("id", project).update();
        jdbc.sql("DELETE FROM catalog.releases WHERE project_id = :id").param("id", project).update();
        jdbc.sql("DELETE FROM catalog.projects WHERE id = :id").param("id", project).update();
    }

    /** Schemas of this test's project, from the database itself rather than the catalog. */
    private List<String> schemas() {
        return jdbc.sql("SELECT nspname FROM pg_namespace WHERE nspname LIKE :name")
                .param("name", "rel\\_manuals\\_" + project.toString().substring(28) + "\\_r%")
                .query(String.class).list();
    }

    @Test
    void removalAndFailureDropTheSchema() throws IOException {
        SampleRelease sample = SampleRelease.small(project, 1);
        load(sample);
        assertThat(schemas()).hasSize(1);
        store.remove(sample.id);
        assertThat(schemas()).isEmpty();
        sample.contentVectors.removeLast();
        assertThatThrownBy(() -> load(sample));
        assertThat(schemas()).isEmpty();
    }

    @Test
    void everyTableAndColumnOfAReleaseHasAComment() throws IOException {
        load(SampleRelease.small(project, 1));
        assertThat(jdbc.sql("""
                SELECT c.relname || coalesce('.' || a.attname, '')
                FROM pg_class c
                LEFT JOIN LATERAL (
                    SELECT 0::int2 AS attnum, NULL::name AS attname
                    UNION ALL
                    SELECT attnum, attname FROM pg_attribute
                    WHERE attrelid = c.oid AND attnum > 0 AND NOT attisdropped) a ON TRUE
                WHERE c.relnamespace = CAST(:schema AS regnamespace) AND c.relkind = 'r'
                  AND col_description(c.oid, a.attnum) IS NULL
                  AND (a.attnum > 0 OR obj_description(c.oid, 'pg_class') IS NULL)
                """).param("schema", schemas().getFirst()).query(String.class).list()).isEmpty();
    }

    /** A load inserts its catalog row first and commits minutes later. */
    @Test
    void aRunningLoadBlocksAnotherLoadButNotASwitch() throws IOException {
        SampleRelease first = SampleRelease.small(project, 1);
        load(first);
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            jdbc.sql("SELECT pg_try_advisory_xact_lock(hashtextextended('gata-chat load ' || :project, 0))")
                    .param("project", project.toString()).query(Boolean.class).single();
            jdbc.sql("""
                            INSERT INTO catalog.releases (id, project_id, sequence, schema_name, layout_version, manifest, project)
                            VALUES (uuidv7(), :project, 99, 'rel_running_load', 1, '{}', '{}')
                            """)
                    .param("project", project).update();
            CompletableFuture<Void> others = CompletableFuture.runAsync(() -> {
                assertThatThrownBy(() -> load(SampleRelease.small(project, 2)))
                        .isInstanceOf(ChatException.Conflict.class).hasMessageContaining("is being loaded");
                store.activate(first.id);
            });
            assertThat(others).succeedsWithin(Duration.ofSeconds(20));
            status.setRollbackOnly();
        });
        assertThat(store.active(project)).isPresent();
    }

    @Test
    void aReleaseOfAnotherLayoutIsRefusedButCanBeRemoved() throws IOException {
        SampleRelease sample = SampleRelease.small(project, 1);
        load(sample);
        jdbc.sql("UPDATE catalog.releases SET layout_version = 0 WHERE id = :id").param("id", sample.id).update();
        // A second store stands for the application after an upgrade: it has nothing in memory.
        var upgraded = new PostgresReleaseStore(template, transactions, new StoreProperties(100, 5, "64MB", 0));
        assertThatThrownBy(() -> upgraded.activate(sample.id)).isInstanceOf(ChatException.Conflict.class)
                .hasMessageContaining("load its package again");
        upgraded.remove(sample.id);
        assertThat(schemas()).isEmpty();
    }

    /** At a size where Postgres has a choice, it must choose the indexes. */
    @Test
    void searchesUseTheirIndexes() throws IOException {
        SampleRelease sample = SampleRelease.generated(project, 2000, 2, 1024, 7);
        load(sample);
        PostgresReleaseIndex index = (PostgresReleaseIndex) store.index(sample.id);
        float[] query = SampleRelease.near(sample.contentVectors.get(1234), new Random(1));
        UUID wanted = sample.chunks.get(1234).id();

        assertThat(index.content(query, 30)).hasSize(30).first().satisfies(r -> assertThat(r.chunkId()).isEqualTo(wanted));
        assertThat(index.questions(query, 1, 30)).hasSize(30).first().satisfies(h -> assertThat(h.chunkId()).isEqualTo(wanted));
        assertThat(index.keywords("zzz", List.of("PN-101234"), 30)).singleElement()
                .satisfies(r -> assertThat(r.chunkId()).isEqualTo(wanted));

        String vector = Vectors.literal(query);
        assertThat(plan(jdbc.sql("EXPLAIN " + index.contentSql).param("query", vector).param("limit", 30)))
                .contains("chunk_vectors_hnsw_ix");
        assertThat(plan(jdbc.sql("EXPLAIN " + index.questionSql).param("query", vector).param("maxQuestions", 2)
                .param("rows", 150).param("limit", 30))).contains("question_vectors_hnsw_ix");
    }

    private static String plan(JdbcClient.StatementSpec explain) {
        return String.join("\n", explain.query(String.class).list());
    }
}
