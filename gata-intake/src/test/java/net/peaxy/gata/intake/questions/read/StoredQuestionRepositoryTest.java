package net.peaxy.gata.intake.questions.read;

import net.peaxy.gata.core.release.ChunkKind;
import net.peaxy.gata.core.util.Hashes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * {@link StoredQuestionRepository} against the real schema, after Flyway. Every test runs in a
 * transaction that is rolled back; the deferred key from a document to its active run is never
 * checked, because nothing commits.
 *
 * <p>The fixture, for customer Peterbilt Trucks:
 * <ul>
 * <li>{@code Peterbilt-579-Service.pdf}, two runs. Run 1 is not active: 2 TEXT chunks with 3
 *     questions each, which no read of the active questions may return. Run 2 is active: ordinal 1
 *     TEXT (no section path), 2 TABLE_DESCRIPTION, 3 FIGURE, 6 TEXT with 3 questions each; 4 TEXT
 *     with a FAILED set; 5 TABLE_ROWS with no set.</li>
 * <li>{@code Peterbilt-389-Parts.pdf}, one active run: 4 TEXT chunks with 2 questions each.</li>
 * </ul>
 * So the project has 20 active questions on 8 chunks.
 */
@Tag("integration")
@SpringBootTest
@Transactional
class StoredQuestionRepositoryTest {

    private static final int ACTIVE_QUESTIONS = 20;
    private static final int ACTIVE_CHUNKS_WITH_QUESTIONS = 8;
    private static final Set<ChunkKind> ALL_KINDS = Set.of();

    @Autowired
    JdbcClient jdbc;
    @Autowired
    StoredQuestionRepository repository;

    private UUID profile;
    private UUID project;
    private UUID service;
    private UUID parts;
    private UUID oldRun;
    private UUID serviceRun;
    private UUID partsRun;
    private final List<UUID> oldChunks = new ArrayList<>();
    private UUID failedChunk;
    private UUID unsetChunk;

    @BeforeEach
    void createRows() {
        Optional<UUID> builtin = jdbc.sql("SELECT id FROM gata_question_profiles WHERE customer_id IS NULL LIMIT 1")
                .query(UUID.class).optional();
        assumeThat(builtin).as("a built-in question profile").isPresent();
        profile = builtin.get();

        String tag = HexFormat.of().toHexDigits(ThreadLocalRandom.current().nextInt());
        UUID customer = jdbc.sql("INSERT INTO gata_customers (name, object_name) VALUES (:n, :o) RETURNING id")
                .param("n", "Peterbilt Trucks " + tag).param("o", "peterbilt-" + tag)
                .query(UUID.class).single();
        project = jdbc.sql("INSERT INTO gata_projects (customer_id, name, object_name) VALUES (:c, 'Service Manuals', :o) RETURNING id")
                .param("c", customer).param("o", "service-" + tag)
                .query(UUID.class).single();
        UUID source = jdbc.sql("INSERT INTO gata_sources (project_id, type, name) VALUES (:p, 'UPLOAD', 'Uploads') RETURNING id")
                .param("p", project).query(UUID.class).single();

        service = document(source, "Peterbilt-579-Service.pdf", "peterbilt-579-service");
        UUID serviceVersion = version(service);
        oldRun = run(serviceVersion, 1);
        serviceRun = run(serviceVersion, 2);
        activate(service, serviceRun);

        parts = document(source, "Peterbilt-389-Parts.pdf", "peterbilt-389-parts");
        partsRun = run(version(parts), 1);
        activate(parts, partsRun);

        // Written while run 2 is active, so the chunk trigger marks these inactive.
        for (int ordinal = 1; ordinal <= 2; ordinal++) {
            UUID c = chunk(oldRun, ordinal, ChunkKind.TEXT, "CHAPTER 1", "{\"1-" + ordinal + "\"}");
            done(c, oldRun, "old", 3);
            oldChunks.add(c);
        }

        done(chunk(serviceRun, 1, ChunkKind.TEXT, "", "{\"i\"}"), serviceRun, "579", 3);
        done(chunk(serviceRun, 2, ChunkKind.TABLE_DESCRIPTION, "CHAPTER 6 > 6-4", "{\"6-11\"}"), serviceRun, "579", 3);
        done(chunk(serviceRun, 3, ChunkKind.FIGURE, "CHAPTER 6 > 6-4", "{\"6-12\",\"6-13\"}"), serviceRun, "579", 3);
        failedChunk = chunk(serviceRun, 4, ChunkKind.TEXT, "CHAPTER 6 > 6-5", "{\"6-14\"}");
        failed(failedChunk, serviceRun);
        unsetChunk = chunk(serviceRun, 5, ChunkKind.TABLE_ROWS, "CHAPTER 6 > 6-5", "{\"6-14\"}");
        done(chunk(serviceRun, 6, ChunkKind.TEXT, "CHAPTER 7", "{\"7-1\"}"), serviceRun, "579", 3);

        for (int ordinal = 1; ordinal <= 4; ordinal++) {
            done(chunk(partsRun, ordinal, ChunkKind.TEXT, "PARTS LIST", "{\"" + ordinal + "\"}"), partsRun, "389", 2);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Sample
    // ---------------------------------------------------------------------------------------------

    @Test
    void theSameSeedGivesTheSameSampleInTheSameOrder() {
        List<StoredQuestion> first = repository.sample(project, query(7, 100, false));
        List<StoredQuestion> again = repository.sample(project, query(7, 100, false));
        List<StoredQuestion> other = repository.sample(project, query(8, 100, false));

        assertThat(first).hasSize(ACTIVE_QUESTIONS).isEqualTo(again);
        assertThat(other).as("another seed draws the same questions").containsExactlyInAnyOrderElementsOf(first);
        assertThat(other).as("in another order").isNotEqualTo(first);
    }

    @Test
    void aSmallerSampleIsTheStartOfALargerOne() {
        // n only cuts the ordered draw, so a fixture of 5 grows into one of 10 without changing.
        List<StoredQuestion> all = repository.sample(project, query(42, 100, true));
        assertThat(repository.sample(project, query(42, 5, true))).isEqualTo(all.subList(0, 5));
    }

    @Test
    void distinctChunksGivesOneQuestionPerChunk() {
        List<StoredQuestion> sample = repository.sample(project, query(7, 100, true));

        assertThat(sample).hasSize(ACTIVE_CHUNKS_WITH_QUESTIONS);
        assertThat(sample).extracting(StoredQuestion::chunkId).doesNotHaveDuplicates();
    }

    @Test
    void filtersNarrowTheDraw() {
        assertThat(repository.sample(project, new SampleQuery(7, 100, ALL_KINDS, 1, false, List.of())))
                .hasSize(ACTIVE_CHUNKS_WITH_QUESTIONS)
                .allSatisfy(q -> assertThat(q.questionNo()).isEqualTo(1));

        assertThat(repository.sample(project, new SampleQuery(7, 100, Set.of(ChunkKind.FIGURE), 20, false, List.of())))
                .hasSize(3)
                .allSatisfy(q -> assertThat(q.kind()).isEqualTo(ChunkKind.FIGURE));

        assertThat(repository.sample(project, new SampleQuery(7, 100, ALL_KINDS, 20, false, List.of(parts))))
                .hasSize(8)
                .allSatisfy(q -> assertThat(q.fileName()).isEqualTo("Peterbilt-389-Parts.pdf"));
    }

    @Test
    void inactiveChunksAndChunksWithoutQuestionsNeverAppear() {
        List<StoredQuestion> sample = repository.sample(project, query(7, 100, false));

        assertThat(sample).extracting(StoredQuestion::chunkId)
                .doesNotContainAnyElementsOf(oldChunks)
                .doesNotContain(failedChunk, unsetChunk);
    }

    @Test
    void rowsCarryWhatATestSetNeeds() {
        StoredQuestion figure = repository.sample(project,
                new SampleQuery(7, 1, Set.of(ChunkKind.FIGURE), 1, true, List.of())).getFirst();

        assertThat(figure.fileName()).isEqualTo("Peterbilt-579-Service.pdf");
        assertThat(figure.documentId()).isEqualTo(service);
        assertThat(figure.ordinal()).isEqualTo(3);
        assertThat(figure.sectionPath()).isEqualTo("CHAPTER 6 > 6-4");
        assertThat(figure.pageLabels()).containsExactly("6-12", "6-13");
        assertThat(figure.question()).isEqualTo("579 chunk 3 question 1?");
        assertThat(figure.model()).isEqualTo("gemma-test");
        assertThat(figure.promptVersion()).isEqualTo("v-test");

        StoredQuestion first = repository.page(serviceRun, QuestionPosition.START, 1).questions().getFirst();
        assertThat(first.sectionPath()).as("stored as an empty string").isNull();
    }

    // ---------------------------------------------------------------------------------------------
    // Pages
    // ---------------------------------------------------------------------------------------------

    @Test
    void pagingReturnsEveryQuestionOnceInDocumentOrder() {
        List<StoredQuestion> paged = new ArrayList<>();
        QuestionPosition after = QuestionPosition.START;
        int pages = 0;
        StoredQuestionRepository.PageRows page;
        do {
            page = repository.page(serviceRun, after, 5);
            paged.addAll(page.questions());
            if (!page.questions().isEmpty()) {
                after = page.questions().getLast().position();
            }
            pages++;
        } while (page.more());

        assertThat(pages).isEqualTo(3);
        assertThat(paged).hasSize(12).isEqualTo(repository.page(serviceRun, QuestionPosition.START, 100).questions());
        assertThat(paged).extracting(q -> q.ordinal() * 100 + q.questionNo()).isSorted().doesNotHaveDuplicates();
        assertThat(paged).extracting(StoredQuestion::ordinal).containsOnly(1, 2, 3, 6);
    }

    @Test
    void aPageStartsRightAfterItsPositionAndTheLastSaysSo() {
        StoredQuestionRepository.PageRows page = repository.page(serviceRun, new QuestionPosition(2, 2), 100);

        assertThat(page.questions().getFirst().position()).isEqualTo(new QuestionPosition(2, 3));
        assertThat(page.questions()).hasSize(7);
        assertThat(page.more()).isFalse();

        StoredQuestionRepository.PageRows exact = repository.page(serviceRun, QuestionPosition.START, 12);
        assertThat(exact.questions()).hasSize(12);
        assertThat(exact.more()).as("a full last page has nothing after it").isFalse();
    }

    @Test
    void anOlderRunCanBeReadByItsId() {
        assertThat(repository.page(oldRun, QuestionPosition.START, 100).questions())
                .hasSize(6)
                .extracting(StoredQuestion::chunkId).containsOnlyElementsOf(oldChunks);
    }

    // ---------------------------------------------------------------------------------------------
    // Summary and lookups
    // ---------------------------------------------------------------------------------------------

    @Test
    void theSummaryCountsTheRun() {
        QuestionSummary s = repository.summary(service, serviceRun, true);

        assertThat(s.chunks()).isEqualTo(6);
        assertThat(s.chunksWithQuestions()).isEqualTo(4);
        assertThat(s.questions()).isEqualTo(12);
        assertThat(s.failedSets()).isEqualTo(1);
        assertThat(s.byKind()).containsExactly(
                Map.entry(ChunkKind.TEXT, new QuestionSummary.KindCount(3, 2, 6, 1)),
                Map.entry(ChunkKind.TABLE_DESCRIPTION, new QuestionSummary.KindCount(1, 1, 3, 0)),
                Map.entry(ChunkKind.TABLE_ROWS, new QuestionSummary.KindCount(1, 0, 0, 0)),
                Map.entry(ChunkKind.FIGURE, new QuestionSummary.KindCount(1, 1, 3, 0)));
        assertThat(s.byQuestionNo()).containsExactly(Map.entry(1, 4), Map.entry(2, 4), Map.entry(3, 4));
        assertThat(s.models()).containsExactly(new QuestionSummary.ModelCount("gemma-test", "v-test", 4));
    }

    @Test
    void lookupsFollowTheDocumentAndItsRuns() {
        assertThat(repository.document(service)).get()
                .extracting(StoredQuestionRepository.DocumentRef::activeRunId).isEqualTo(serviceRun);
        assertThat(repository.runOfDocument(oldRun, service)).isTrue();
        assertThat(repository.runOfDocument(partsRun, service)).isFalse();
        assertThat(repository.projectActive(project)).isTrue();

        UUID stranger = UUID.randomUUID();
        assertThat(repository.notInProject(project, List.of(parts, stranger, service))).containsExactly(stranger);
        assertThat(repository.notInProject(project, List.of())).isEmpty();
    }

    // ---------------------------------------------------------------------------------------------
    // Fixture
    // ---------------------------------------------------------------------------------------------

    private static SampleQuery query(long seed, int n, boolean distinctChunks) {
        return new SampleQuery(seed, n, ALL_KINDS, 20, distinctChunks, List.of());
    }

    private UUID document(UUID source, String fileName, String objectName) {
        return jdbc.sql("""
                        INSERT INTO gata_documents (project_id, source_id, external_id, original_filename, file_ext,
                                                    object_name)
                        VALUES (:p, :s, :e, :f, 'pdf', :o)
                        RETURNING id
                        """)
                .param("p", project).param("s", source).param("e", fileName.toLowerCase()).param("f", fileName)
                .param("o", objectName)
                .query(UUID.class).single();
    }

    private UUID version(UUID document) {
        return jdbc.sql("""
                        INSERT INTO gata_document_versions (document_id, version_no, sha256, size_bytes, source_key)
                        VALUES (:d, 1, repeat('a', 64), 1, 'question-read-test/source')
                        RETURNING id
                        """)
                .param("d", document).query(UUID.class).single();
    }

    /**
     * A completed run: standing DONE on the last step, with completed_at set, as
     * gata_ingestion_runs_completed_ck requires of one and not the other. Completed because only a
     * completed run is made a document's active run.
     */
    private UUID run(UUID version, int runNo) {
        return jdbc.sql("""
                        INSERT INTO gata_ingestion_runs (version_id, run_no, steps, current_step, step_status, object_prefix,
                                                         completed_at)
                        VALUES (:v, :n, ARRAY[gata_first_step(), gata_last_step()], gata_last_step(), 'DONE',
                                'question-read-test/', now())
                        RETURNING id
                        """)
                .param("v", version).param("n", runNo).query(UUID.class).single();
    }

    private void activate(UUID document, UUID run) {
        jdbc.sql("UPDATE gata_documents SET active_run_id = :r WHERE id = :d").param("r", run).param("d", document).update();
    }

    private UUID chunk(UUID run, int ordinal, ChunkKind kind, String sectionPath, String pageLabels) {
        String text = "Chunk " + ordinal + " of run " + run;
        return jdbc.sql("""
                        INSERT INTO gata_chunks (ingestion_run_id, project_id, document_id, ordinal, kind, section_no,
                                                 section_path, text, token_count, tokenizer_sha256, first_page_idx,
                                                 last_page_idx, page_labels, embed_sha256, chunker_version)
                        VALUES (:r, :p, :p, :o, :k, 0, :sp, :t, 1, repeat('a', 64), 0, 0, CAST(:labels AS text[]),
                                encode(sha256(convert_to(gata_chunk_embed_text('', :t), 'UTF8')), 'hex'), 'test')
                        RETURNING id
                        """)
                // project_id and document_id are overwritten by the chunk trigger from the run.
                .param("r", run).param("p", project).param("o", ordinal).param("k", kind.code())
                .param("sp", sectionPath).param("t", text).param("labels", pageLabels)
                .query(UUID.class).single();
    }

    /** A DONE set of {@code count} questions, "<label> chunk <ordinal> question <no>?". */
    private void done(UUID chunk, UUID run, String label, int count) {
        jdbc.sql("""
                        INSERT INTO gata_chunk_question_sets (chunk_id, ingestion_run_id, status, question_profile_id,
                                                              requested, generated, model, prompt_version)
                        VALUES (:c, :r, 'DONE', :profile, :n, :n, 'gemma-test', 'v-test')
                        """)
                .param("c", chunk).param("r", run).param("profile", profile).param("n", count).update();
        int ordinal = jdbc.sql("SELECT ordinal FROM gata_chunks WHERE id = :c").param("c", chunk)
                .query(Integer.class).single();
        for (int no = 1; no <= count; no++) {
            String question = label + " chunk " + ordinal + " question " + no + "?";
            jdbc.sql("""
                            INSERT INTO gata_chunk_questions (chunk_id, question_no, question, question_sha256)
                            VALUES (:c, :no, :q, :sha)
                            """)
                    .param("c", chunk).param("no", no).param("q", question).param("sha", Hashes.sha256Hex(question))
                    .update();
        }
    }

    private void failed(UUID chunk, UUID run) {
        jdbc.sql("""
                        INSERT INTO gata_chunk_question_sets (chunk_id, ingestion_run_id, status, question_profile_id,
                                                              requested, generated, model, prompt_version, error)
                        VALUES (:c, :r, 'FAILED', :profile, 3, 0, 'gemma-test', 'v-test', 'no usable answer')
                        """)
                .param("c", chunk).param("r", run).param("profile", profile).update();
    }
}
