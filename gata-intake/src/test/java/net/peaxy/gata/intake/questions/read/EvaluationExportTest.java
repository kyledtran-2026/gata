package net.peaxy.gata.intake.questions.read;

import net.peaxy.gata.core.release.ChunkKind;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** What an exported set holds; EvaluationExportRoundTripTest posts it through the evaluation parser. */
class EvaluationExportTest {

    private static final UUID PROJECT = UUID.fromString("0195f0c2-7a1e-7c3d-9b2a-5e8f1d2c4a6b");
    private static final UUID DOCUMENT = UUID.fromString("0195f0c2-7a1e-7c3d-9b2a-5e8f1d2c4a6c");
    private static final UUID RUN = UUID.fromString("0195f0c2-7a1e-7c3d-9b2a-5e8f1d2c4a6d");
    private static final YAMLMapper YAML = new YAMLMapper();

    @Test
    void anExpectationIsPagesThenTheSectionThenTheDocumentAlone() {
        StoredQuestion paged = question(UUID.randomUUID(), 1, ChunkKind.TEXT, "CHAPTER 6 > 6-4", List.of("6-11", "6-12"));
        StoredQuestion sectioned = question(UUID.randomUUID(), 1, ChunkKind.TEXT, "2.1 Mounting", List.of());
        StoredQuestion image = question(UUID.randomUUID(), 1, ChunkKind.FIGURE, null, List.of());

        assertThat(EvaluationExport.expect(paged)).as("pages only: the section would accept the whole section")
                .containsExactly(Map.entry("pages", List.of("6-11", "6-12")),
                        Map.entry("documents", List.of("Peterbilt-579-Service.pdf")));
        assertThat(EvaluationExport.expect(sectioned))
                .containsExactly(Map.entry("sections", List.of("2.1 Mounting")),
                        Map.entry("documents", List.of("Peterbilt-579-Service.pdf")));
        assertThat(EvaluationExport.expect(image))
                .containsExactly(Map.entry("documents", List.of("Peterbilt-579-Service.pdf")));
    }

    @Test
    void eachQuestionIsIdentifiedByItsChunkAndNumberAndGroupedByKind() {
        UUID chunk = UUID.fromString("0195f3a1-2b4c-7d8e-9f01-23456789abcd");
        Map<String, Object> q = EvaluationExport.question(question(chunk, 2, ChunkKind.TABLE_DESCRIPTION, "6-4", List.of("6-11")));

        assertThat(q).containsEntry("id", "0195f3a1-2b4c-7d8e-9f01-23456789abcd:2")
                .containsEntry("group", "TABLE_DESCRIPTION")
                .containsEntry("question", "What torque is applied to the drain plug on the Peterbilt 579 rear axle?");
        assertThat(q.keySet()).containsExactly("id", "group", "question", "expect");
    }

    @Test
    void aSampleSaysHowToDrawItAgainAndHoldsOnlyWhatIsSet() {
        QuestionSample sample = new QuestionSample(PROJECT, 42, 50, 3, true, List.of(ChunkKind.TEXT, ChunkKind.FIGURE),
                List.of(), 2, List.of(question(UUID.randomUUID(), 1, ChunkKind.TEXT, "6-4", List.of("6-11")),
                question(UUID.randomUUID(), 3, ChunkKind.FIGURE, null, List.of())));

        String yaml = EvaluationExport.sample(sample);

        List<String> comments = yaml.lines().takeWhile(l -> l.startsWith("#")).toList();
        assertThat(comments).hasSize(2);
        assertThat(comments.getFirst()).contains("project " + PROJECT, "seed 42", "n 50 (returned 2)",
                "maxQuestionNo 3", "one question per chunk", "kinds TEXT,FIGURE", "documents all");
        assertThat(comments.get(1)).startsWith("# excludeOwnQuestion:");

        Map<String, Object> set = read(yaml);
        assertThat(set.keySet()).containsExactly("projects", "excludeOwnQuestion", "questions");
        assertThat(set.get("excludeOwnQuestion")).as("generated questions are held out by default").isEqualTo(true);
        assertThat(set.get("projects")).isEqualTo(List.of(PROJECT.toString()));
        assertThat(set.get("questions")).asInstanceOf(InstanceOfAssertFactories.LIST).hasSize(2);
        assertThat(yaml).doesNotContain("null");
    }

    @Test
    void aPageNamesItsRunAndTheNextCursor() {
        QuestionPage page = new QuestionPage(DOCUMENT, PROJECT, RUN, false,
                List.of(question(UUID.randomUUID(), 1, ChunkKind.TEXT, "6-4", List.of("6-11"))), "djE6abc");

        String yaml = EvaluationExport.page(page);

        assertThat(yaml).startsWith("# GATA questions of document " + DOCUMENT + ", run " + RUN + " (not the active run)");
        assertThat(yaml.lines().toList().get(1)).isEqualTo("# next page: after=djE6abc");

        QuestionPage last = new QuestionPage(DOCUMENT, PROJECT, RUN, true, List.of(), null);
        String lastYaml = EvaluationExport.page(last);
        assertThat(lastYaml).contains("(active): no questions", "# last page");
        assertThat(read(lastYaml).get("questions")).isEqualTo(List.of());
    }

    @Test
    void aNewlineInAValueCannotEndAComment() {
        // A file name is free text from an upload; written into a comment it must not start a YAML line.
        String yaml = EvaluationExport.write(List.of("first\nprojects: [x]"), PROJECT, List.of());

        assertThat(yaml.lines().findFirst()).hasValue("# first projects: [x]");
        assertThat(read(yaml).get("projects")).isEqualTo(List.of(PROJECT.toString()));
    }

    @Test
    void textThatLooksLikeYamlStaysText() {
        StoredQuestion tricky = new StoredQuestion(UUID.randomUUID(), DOCUMENT, "Parts: list #2.pdf", 1, ChunkKind.TEXT,
                null, List.of("A-1"), 1, "Is torque: 35 lb-in, or \"40\"? - see #4", "m", "v");

        Map<String, Object> set = read(EvaluationExport.write(List.of("c"), PROJECT, List.of(tricky)));

        @SuppressWarnings("unchecked")
        Map<String, Object> q = (Map<String, Object>) ((List<?>) set.get("questions")).getFirst();
        assertThat(q).containsEntry("question", "Is torque: 35 lb-in, or \"40\"? - see #4");
        assertThat(q.get("expect")).isEqualTo(Map.of("pages", List.of("A-1"), "documents", List.of("Parts: list #2.pdf")));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> read(String yaml) {
        return YAML.readValue(yaml, Map.class);
    }

    private static StoredQuestion question(UUID chunk, int no, ChunkKind kind, String section, List<String> pages) {
        return new StoredQuestion(chunk, DOCUMENT, "Peterbilt-579-Service.pdf", 7, kind, section, pages, no,
                "What torque is applied to the drain plug on the Peterbilt 579 rear axle?", "gemma-test", "v-test");
    }
}
