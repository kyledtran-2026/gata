package net.peaxy.gata.intake.baseline;

import net.peaxy.gata.intake.baseline.BaselineRepository.NewBuild;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static net.peaxy.gata.intake.baseline.BaselineFixtures.draft;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * {@link BaselineRepository} and {@link BaselineLock} against the real schema. Every test runs in a
 * transaction that is rolled back. Needs an ACTIVE embedding space, for its dimension.
 */
@Tag("integration")
@SpringBootTest
@Transactional
class BaselineRepositoryTest {

    private static final BaselineRecipe RECIPE = BaselineRecipe.simple(new SimpleChunker.Settings(400, 60));

    @Autowired
    JdbcClient jdbc;
    @Autowired
    BaselineRepository repository;
    @Autowired
    BaselineLock lock;
    @Autowired
    EmbeddingSpaceService spaces;

    private UUID project;
    private EmbeddingSpace space;
    private BaselineRun run;

    @BeforeEach
    void createRun() {
        Optional<EmbeddingSpace> active = spaces.activeSpace();
        assumeThat(active).as("an ACTIVE embedding space").isPresent();
        space = active.get();
        String tag = HexFormat.of().toHexDigits(ThreadLocalRandom.current().nextInt());
        UUID customer = id("INSERT INTO gata_customers (name, object_name) VALUES (:a, :a) RETURNING id",
                Map.of("a", "baseline-test-" + tag));
        project = id("INSERT INTO gata_projects (customer_id, name, object_name) VALUES (:c, 'manuals', :o) RETURNING id",
                Map.of("c", customer, "o", "manuals-" + tag));
        UUID source = id("INSERT INTO gata_sources (project_id, type, name) VALUES (:p, 'UPLOAD', 'Uploads') RETURNING id",
                Map.of("p", project));
        UUID document = id("""
                INSERT INTO gata_documents (project_id, source_id, external_id, original_filename, file_ext, object_name)
                SELECT :p, :s, 'tm.' || t.id, 'tm.' || t.id, t.id, 'tm' FROM gata_doctypes t ORDER BY t.id LIMIT 1
                RETURNING id
                """, Map.of("p", project, "s", source));
        UUID version = id("""
                INSERT INTO gata_document_versions (document_id, version_no, sha256, size_bytes, source_key, content_type)
                VALUES (:d, 1, repeat('a', 64), 1, 'baseline-test/source', 'application/pdf') RETURNING id
                """, Map.of("d", document));
        UUID runId = id("""
                INSERT INTO gata_ingestion_runs (version_id, run_no, steps, current_step, step_status, object_prefix,
                                                 completed_at)
                VALUES (:v, 1, ARRAY[gata_first_step(), gata_last_step()], gata_last_step(), 'DONE', 'baseline-test/',
                        now() - interval '1 hour')
                RETURNING id
                """, Map.of("v", version));
        jdbc.sql("UPDATE gata_documents SET active_run_id = :r WHERE id = :d").param("r", runId).param("d", document).update();
        run = repository.activeRuns(project).getFirst();
        assertThat(run.runId()).isEqualTo(runId);
        assertThat(run.notBuildable()).isNull();
    }

    @Test
    void aBuildIsStoredReadBackAndCurrent() {
        BaselineBuild built = store(BaselineLevel.SIMPLE, List.of("a", "b", "a"), Set.of("a", "b"));

        assertThat(built.chunks()).isEqualTo(3);
        assertThat(built.embedded()).isEqualTo(2);
        assertThat(built.reused()).as("the repeated text").isEqualTo(1);
        assertThat(repository.builds(project)).containsExactly(built);
        assertThat(built.staleReason(space.id(), RECIPE, run.completedAt())).isNull();
        assertThat(count("gata_baseline_embeddings e JOIN gata_baseline_chunks c ON c.id = e.chunk_id")).isEqualTo(3);
        assertThat(jdbc.sql("SELECT DISTINCT page_labels[1] FROM gata_baseline_chunks WHERE project_id = :p")
                .param("p", project).query(String.class).list()).containsExactly("4-6");
    }

    @Test
    void theOtherLevelAndARebuildCopyVectors() {
        store(BaselineLevel.SIMPLE, List.of("a", "b"), Set.of("a", "b"));
        assertThat(repository.embeddedHashes(run.documentId(), space.id()))
                .containsExactlyInAnyOrder(draft(1, "a").embedSha256(), draft(1, "b").embedSha256());

        BaselineBuild structure = store(BaselineLevel.STRUCTURE, List.of("a", "c"), Set.of("c"));
        assertThat(structure.embedded()).isEqualTo(1);
        assertThat(structure.reused()).isEqualTo(1);

        BaselineBuild again = store(BaselineLevel.SIMPLE, List.of("b"), Set.of());
        assertThat(again.reused()).as("copied from the rows being replaced").isEqualTo(1);
        assertThat(repository.builds(project)).hasSize(2);
        assertThat(count("gata_baseline_chunks c")).as("1 SIMPLE, 2 STRUCTURE").isEqualTo(3);
    }

    @Test
    void aRunRefreshedDuringTheBuildIsNotStored() {
        jdbc.sql("UPDATE gata_ingestion_runs SET completed_at = now() WHERE id = :r").param("r", run.runId()).update();

        assertThatThrownBy(() -> store(BaselineLevel.SIMPLE, List.of("a"), Set.of("a")))
                .isInstanceOf(BaselineRepository.BuildOutdated.class).hasMessageContaining("refreshed or deleted");
        assertThat(count("gata_baseline_chunks c")).isZero();
    }

    @Test
    void aDocumentWithoutTextHasABuildWithoutChunks() {
        assertThat(store(BaselineLevel.SIMPLE, List.of(), Set.of()).chunks()).isZero();
        assertThat(repository.builds(project)).hasSize(1);
    }

    @Test
    void deletingALevelLeavesTheOther() {
        store(BaselineLevel.SIMPLE, List.of("a"), Set.of("a"));
        store(BaselineLevel.STRUCTURE, List.of("a"), Set.of());

        repository.delete(project, Set.of(BaselineLevel.SIMPLE));

        assertThat(repository.builds(project)).extracting(BaselineBuild::level).containsExactly(BaselineLevel.STRUCTURE);
        assertThat(count("gata_baseline_chunks c")).isEqualTo(1);
    }

    @Test
    void theLockIsHeldByOneBuildPerProject() {
        try (BaselineLock.Held held = lock.tryAcquire(project).orElseThrow()) {
            assertThat(lock.isHeld(project)).isTrue();
            assertThat(lock.tryAcquire(project)).isEmpty();
            assertThat(lock.isHeld(UUID.randomUUID())).isFalse();
        }
        assertThat(lock.isHeld(project)).isFalse();
    }

    private BaselineBuild store(BaselineLevel level, List<String> texts, Set<String> embedded) {
        List<BaselineDraft> drafts = new ArrayList<>();
        texts.forEach(t -> drafts.add(draft(drafts.size() + 1, t)));
        Map<String, float[]> vectors = new LinkedHashMap<>();
        for (BaselineDraft d : drafts) {
            if (embedded.contains(d.text())) {
                float[] v = new float[space.spec().dimension()];
                v[0] = 1;
                vectors.put(d.embedSha256(), v);
            }
        }
        return repository.replace(new NewBuild(run, level, space.id(), RECIPE, drafts, vectors, 10));
    }

    private long count(String from) {
        return jdbc.sql("SELECT count(*) FROM " + from + " WHERE c.project_id = :p").param("p", project)
                .query(Long.class).single();
    }

    private UUID id(String sql, Map<String, Object> params) {
        return jdbc.sql(sql).params(params).query(UUID.class).single();
    }
}
