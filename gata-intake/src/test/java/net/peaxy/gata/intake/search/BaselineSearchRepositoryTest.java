package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.search.Ranked;
import net.peaxy.gata.intake.baseline.BaselineDraft;
import net.peaxy.gata.intake.baseline.BaselineLevel;
import net.peaxy.gata.intake.baseline.BaselineRecipe;
import net.peaxy.gata.intake.baseline.BaselineRepository;
import net.peaxy.gata.intake.baseline.BaselineRepository.NewBuild;
import net.peaxy.gata.intake.baseline.BaselineRun;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceService;
import net.peaxy.gata.intake.search.ChunkSearchRepository.ChunkDetail;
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
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static net.peaxy.gata.intake.baseline.BaselineLevel.SIMPLE;
import static net.peaxy.gata.intake.baseline.BaselineLevel.STRUCTURE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * {@link BaselineSearchRepository} against the real schema and pgvector. Every test runs in a
 * transaction that is rolled back. Needs an ACTIVE embedding space, for its dimension.
 */
@Tag("integration")
@SpringBootTest
@Transactional
class BaselineSearchRepositoryTest {

    @Autowired
    JdbcClient jdbc;
    @Autowired
    BaselineRepository builds;
    @Autowired
    BaselineSearchRepository repository;
    @Autowired
    EmbeddingSpaceService spaces;

    private EmbeddingSpace space;
    private UUID customer;
    private UUID project;
    private String tag;

    @BeforeEach
    void createProject() {
        Optional<EmbeddingSpace> active = spaces.activeSpace();
        assumeThat(active).as("an ACTIVE embedding space").isPresent();
        space = active.get();
        tag = HexFormat.of().toHexDigits(ThreadLocalRandom.current().nextInt());
        customer = id("INSERT INTO gata_customers (name, object_name) VALUES (:a, :a) RETURNING id",
                Map.of("a", "baseline-search-test-" + tag));
        project = project("manuals");
        BaselineRun run = run(project, "tm-1");
        store(run, SIMPLE, "Drain the air tanks daily.", "Replace seal MS51957-28 when it leaks.", "Wash the cab.");
        store(run, STRUCTURE, "Torque the drain plug to 35 lb-in.");
    }

    @Test
    void theClosestVectorsOfTheLevelComeFirst() {
        List<Ranked> found = repository.content(space, axis(1), List.of(project), SIMPLE, 2);

        assertThat(texts(found)).hasSize(2).first().isEqualTo("Replace seal MS51957-28 when it leaks.");
        assertThat(found.getFirst().score()).isLessThan(0.001);
        assertThat(texts(repository.content(space, axis(0), List.of(project), STRUCTURE, 10)))
                .containsExactly("Torque the drain plug to 35 lb-in.");
    }

    @Test
    void wordsMatchStemmedAndCodesByTheirText() {
        assertThat(texts(repository.keyword("draining tanks", List.of(), List.of(project), SIMPLE, 10)))
                .containsExactly("Drain the air tanks daily.");
        assertThat(texts(repository.keyword("What is ms51957-28?", List.of("ms51957-28"), List.of(project), SIMPLE, 10)))
                .containsExactly("Replace seal MS51957-28 when it leaks.");
        assertThat(repository.keyword("MS51957-28", List.of("MS51957-28"), List.of(project), STRUCTURE, 10)).isEmpty();
    }

    @Test
    void aWholeQuestionFindsPassagesWithoutAllItsWords() {
        assertThat(texts(repository.keyword("How often should a driver drain moisture from the air tanks?", List.of(),
                List.of(project), SIMPLE, 10))).containsExactly("Drain the air tanks daily.");
        assertThat(repository.keyword("How should they?", List.of(), List.of(project), SIMPLE, 10)).isEmpty();
    }

    @Test
    void aRareWordOutranksACommonOne() {
        UUID other = project("brakes");
        store(run(other, "tm-3"), SIMPLE, "Peterbilt brake pedal.", "Peterbilt brake lamp.", "Peterbilt brake hose.",
                "Caging the spring chamber.");

        List<String> found = texts(repository.keyword("caging a Peterbilt brake", List.of(), List.of(other), SIMPLE, 10));

        assertThat(found).hasSize(4).first().isEqualTo("Caging the spring chamber.");
    }

    @Test
    void aPhraseMustHoldAndAnExcludedWordMustNot() {
        assertThat(texts(repository.keyword("wash \"air tanks\"", List.of(), List.of(project), SIMPLE, 10)))
                .containsExactly("Drain the air tanks daily.");
        assertThat(repository.keyword("\"tanks air\"", List.of(), List.of(project), SIMPLE, 10)).isEmpty();
        assertThat(texts(repository.keyword("drain wash -tanks", List.of(), List.of(project), SIMPLE, 10)))
                .containsExactly("Wash the cab.");
    }

    @Test
    void onlyTheNamedProjectsAreRead() {
        UUID other = project("drawings");
        store(run(other, "tm-2"), SIMPLE, "Drain the oil.");

        assertThat(texts(repository.content(space, axis(0), List.of(other), SIMPLE, 10))).containsExactly("Drain the oil.");
        assertThat(texts(repository.keyword("drain", List.of(), List.of(project), SIMPLE, 10)))
                .containsExactly("Drain the air tanks daily.");
        assertThat(repository.content(space, axis(0), List.of(project, other), SIMPLE, 10)).hasSize(4);
    }

    @Test
    void aRunNoLongerActiveAndARetiredDocumentAreNotFound() {
        jdbc.sql("UPDATE gata_documents SET status = 'RETIRED', retired_at = now(), retired_reason = 'MANUAL' WHERE project_id = :p")
                .param("p", project).update();
        assertNothingFound();

        jdbc.sql("UPDATE gata_documents SET status = 'ACTIVE', retired_at = NULL, retired_reason = NULL, active_run_id = NULL WHERE project_id = :p")
                .param("p", project).update();
        assertNothingFound();
    }

    @Test
    void detailsCarryWhatGradingAndResultsNeed() {
        UUID chunk = repository.content(space, axis(0), List.of(project), SIMPLE, 1).getFirst().chunkId();

        ChunkDetail d = repository.details(List.of(chunk)).get(chunk);

        assertThat(d.document()).startsWith("tm-1.");
        assertThat(d.projectId()).isEqualTo(project);
        assertThat(d.kind()).isEqualTo("TEXT");
        assertThat(d.pageLabels()).containsExactly("4-6");
        assertThat(d.text()).isEqualTo("Drain the air tanks daily.");
        assertThat(repository.details(List.of())).isEmpty();
    }

    // ---------------------------------------------------------------- helpers

    private void assertNothingFound() {
        assertThat(repository.content(space, axis(0), List.of(project), SIMPLE, 10)).isEmpty();
        assertThat(repository.keyword("drain", List.of(), List.of(project), SIMPLE, 10)).isEmpty();
    }

    private List<String> texts(List<Ranked> found) {
        Map<UUID, ChunkDetail> details = repository.details(found.stream().map(Ranked::chunkId).toList());
        return found.stream().map(r -> details.get(r.chunkId()).text()).toList();
    }

    /** One chunk per text; the n-th has its vector along axis n. */
    private void store(BaselineRun run, BaselineLevel level, String... texts) {
        List<BaselineDraft> drafts = new ArrayList<>();
        Map<String, float[]> vectors = new LinkedHashMap<>();
        for (String text : texts) {
            BaselineDraft d = new BaselineDraft(drafts.size() + 1, "", "", text, 10, 0, 0, List.of("4-6"), List.of(1));
            vectors.put(d.embedSha256(), axis(drafts.size()));
            drafts.add(d);
        }
        builds.replace(new NewBuild(run, level, space.id(), new BaselineRecipe("test", Map.of()), drafts, vectors, 10));
    }

    private float[] axis(int n) {
        float[] v = new float[space.spec().dimension()];
        v[n] = 1;
        return v;
    }

    private UUID project(String name) {
        return id("INSERT INTO gata_projects (customer_id, name, object_name) VALUES (:c, :n, :o) RETURNING id",
                Map.of("c", customer, "n", name, "o", name + "-" + tag));
    }

    /** A document with a finished active run. */
    private BaselineRun run(UUID project, String name) {
        UUID source = id("INSERT INTO gata_sources (project_id, type, name) VALUES (:p, 'UPLOAD', 'Uploads') RETURNING id",
                Map.of("p", project));
        UUID document = id("""
                INSERT INTO gata_documents (project_id, source_id, external_id, original_filename, file_ext, object_name)
                SELECT :p, :s, :n || '.' || t.id, :n || '.' || t.id, t.id, :n FROM gata_doctypes t ORDER BY t.id LIMIT 1
                RETURNING id
                """, Map.of("p", project, "s", source, "n", name));
        UUID version = id("""
                INSERT INTO gata_document_versions (document_id, version_no, sha256, size_bytes, source_key, content_type)
                VALUES (:d, 1, repeat('a', 64), 1, 'baseline-search-test/source', 'application/pdf') RETURNING id
                """, Map.of("d", document));
        UUID run = id("""
                INSERT INTO gata_ingestion_runs (version_id, run_no, steps, current_step, step_status, object_prefix,
                                                 completed_at)
                VALUES (:v, 1, ARRAY[gata_first_step(), gata_last_step()], gata_last_step(), 'DONE',
                        'baseline-search-test/', now() - interval '1 hour')
                RETURNING id
                """, Map.of("v", version));
        jdbc.sql("UPDATE gata_documents SET active_run_id = :r WHERE id = :d").param("r", run).param("d", document).update();
        return builds.activeRuns(project).getFirst();
    }

    private UUID id(String sql, Map<String, Object> params) {
        return jdbc.sql(sql).params(params).query(UUID.class).single();
    }
}
