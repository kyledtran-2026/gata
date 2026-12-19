package net.peaxy.gata.intake.ingestion.step;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StepTest {

    private static final String SEED = "db/migration/V1_10__seed_data.sql";

    @Test
    void constantsAreInIdOrder() {
        int[] ids = Arrays.stream(Step.values()).mapToInt(Step::id).toArray();
        assertThat(ids).isSorted().doesNotHaveDuplicates();
        assertThat(Step.first()).isEqualTo(Step.values()[0]);
        assertThat(Step.last()).isEqualTo(Step.values()[Step.values().length - 1]);
    }

    @Test
    void phaseIsTheHundredsDigit() {
        // The numbering convention the phases replace; a step put into the wrong phase shows here.
        Map<Integer, Phase> byHundreds = Map.of(1, Phase.INTAKE, 2, Phase.PARSING, 3, Phase.ENRICHMENT,
                4, Phase.CHUNKING, 5, Phase.POST_CHUNKING, 6, Phase.POST_CHUNKING, 7, Phase.INDEXING, 10, Phase.DONE);
        for (Step step : Step.values()) {
            assertThat(step.phase()).as(step.toString()).isEqualTo(byHundreds.get(step.id() / 100));
        }
    }

    @Test
    void lookupsRoundTrip() {
        for (Step step : Step.values()) {
            assertThat(Step.of(step.id())).isSameAs(step);
            assertThat(Step.find(step.id())).contains(step);
            assertThat(Step.ofCode(step.code())).isSameAs(step);
            assertThat(Step.parse(Integer.toString(step.id()))).isSameAs(step);
            assertThat(Step.parse(step.code())).isSameAs(step);
            assertThat(Step.parse(step.name())).isSameAs(step);
        }
    }

    @Test
    void parseTrimsAndIgnoresCase() {
        assertThat(Step.parse(" chunk ")).isSameAs(Step.CHUNK);
        assertThat(Step.parse("Parse_MinerU")).isSameAs(Step.PARSE_MINERU);
        assertThat(Step.parse("0400")).isSameAs(Step.CHUNK);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "999", "chop", "-400", "4OO", "400.0", "99999999999999"})
    void parseRefusesUnknownSteps(String text) {
        assertThatIllegalArgumentException().isThrownBy(() -> Step.parse(text)).withMessageContaining("400 (chunk)");
    }

    @Test
    void unknownIdAndCodeAreRefused() {
        assertThat(Step.find(450)).isEmpty();
        assertThatIllegalArgumentException().isThrownBy(() -> Step.of(450)).withMessageContaining("450");
        assertThatIllegalArgumentException().isThrownBy(() -> Step.ofCode("CHUNK"))
                .withMessageContaining("'CHUNK'");
    }

    @Test
    void namesTheStepByIdAndCode() {
        assertThat(Step.CHUNK).hasToString("400 (chunk)");
        assertThat(Step.CHUNK.isAfter(Step.EXTRACT_TABLES)).isTrue();
        assertThat(Step.CHUNK.isBefore(Step.CONTEXT_LINES)).isTrue();
        assertThat(Step.CHUNK.isBefore(Step.CHUNK)).isFalse();
    }

    @Test
    void servicesMatchWhatTheStepsCall() {
        assertThat(ModelService.MINERU.steps()).containsExactly(Step.PARSE_MINERU);
        assertThat(ModelService.VISION.steps()).containsExactly(Step.DESCRIBE_IMAGES, Step.REREAD_TABLE_PAGES);
        assertThat(ModelService.CHAT.steps()).containsExactly(Step.EXTRACT_TABLES, Step.CONTEXT_LINES, Step.QUESTIONS);
        assertThat(ModelService.EMBEDDING.steps()).containsExactly(Step.EMBED);
        assertThat(Step.CHUNK.service()).isNull();
    }

    @Test
    void attributesHoldIdPhaseAndService() {
        assertThat(Step.EMBED.attributes()).containsExactly(
                Map.entry("id", 700), Map.entry("phase", "INDEXING"), Map.entry("service", "EMBEDDING"));
        assertThat(Step.CHUNK.attributes()).containsEntry("service", null);
    }

    @Test
    void jsonWritesTheIdAndReadsIdOrCode() {
        JsonMapper json = JsonMapper.builder().build();
        assertThat(json.writeValueAsString(Step.CHUNK)).isEqualTo("400");
        assertThat(json.writeValueAsString(Map.of("currentStep", Step.QUESTIONS))).isEqualTo("{\"currentStep\":600}");
        assertThat(json.readValue("400", Step.class)).isSameAs(Step.CHUNK);
        assertThat(json.readValue("\"chunk\"", Step.class)).isSameAs(Step.CHUNK);
        assertThat(json.readValue("\"400\"", Step.class)).isSameAs(Step.CHUNK);
        assertThatThrownBy(() -> json.readValue("\"chop\"", Step.class)).hasMessageContaining("chop");
        assertThatThrownBy(() -> json.readValue("450", Step.class)).hasMessageContaining("450");
    }

    @Test
    void matchesTheSeededCatalog() throws IOException {
        Map<Integer, String> seeded = new LinkedHashMap<>();
        Matcher row = Pattern.compile("\\(\\s*(\\d+)\\s*,\\s*'([a-z_]+)'").matcher(insertBlock("gata_ingestion_steps"));
        while (row.find()) {
            seeded.put(Integer.parseInt(row.group(1)), row.group(2));
        }
        Map<Integer, String> declared = Arrays.stream(Step.values())
                .collect(Collectors.toMap(Step::id, Step::code, (a, b) -> a, LinkedHashMap::new));
        assertThat(seeded).containsExactlyEntriesOf(declared);
    }

    @Test
    void stepListsUseOnlyKnownSteps() throws IOException {
        // Arrays have no foreign key, so this is the build's check of the seeded step lists.
        Matcher list = Pattern.compile("'\\{([0-9,]+)}'").matcher(insertBlock("gata_map_ingestion_steps"));
        int lists = 0;
        while (list.find()) {
            lists++;
            List<Integer> ids = Arrays.stream(list.group(1).split(",")).map(Integer::parseInt).toList();
            for (int id : ids) {
                assertThat(Step.find(id)).as("step %d in a step list", id).isPresent();
            }
        }
        assertThat(lists).isPositive();
    }

    /** Steps keeps the numbers until every caller uses Step; until then the two must agree. */
    @Test
    void agreesWithSteps() {
        assertThat(Steps.UPLOAD).isEqualTo(Step.UPLOAD.id());
        assertThat(Steps.PARSE_MINERU).isEqualTo(Step.PARSE_MINERU.id());
        assertThat(Steps.PARSE_AUTHORED).isEqualTo(Step.PARSE_AUTHORED.id());
        assertThat(Steps.DESCRIBE_IMAGES).isEqualTo(Step.DESCRIBE_IMAGES.id());
        assertThat(Steps.REREAD_TABLE_PAGES).isEqualTo(Step.REREAD_TABLE_PAGES.id());
        assertThat(Steps.EXTRACT_TABLES).isEqualTo(Step.EXTRACT_TABLES.id());
        assertThat(Steps.CHUNK).isEqualTo(Step.CHUNK.id());
        assertThat(Steps.CONTEXT_LINES).isEqualTo(Step.CONTEXT_LINES.id());
        assertThat(Steps.QUESTIONS).isEqualTo(Step.QUESTIONS.id());
        assertThat(Steps.EMBED).isEqualTo(Step.EMBED.id());
        assertThat(Steps.COMPLETED).isEqualTo(Step.COMPLETED.id());
        assertThat(Steps.FIRST).isEqualTo(Step.first().id());
        assertThat(Steps.LAST).isEqualTo(Step.last().id());
    }

    /**
     * The statement inserting into {@code table}, up to the semicolon that ends it. Descriptions are
     * prose and may hold a semicolon themselves (step 400's does), so only one outside a string
     * literal counts. A quote written twice inside a literal ({@code 'it''s'}) toggles twice and
     * leaves the state as it was, so it needs no special case.
     */
    private static String insertBlock(String table) throws IOException {
        String sql;
        try (InputStream in = StepTest.class.getClassLoader().getResourceAsStream(SEED)) {
            assertThat(in).as(SEED + " on the classpath").isNotNull();
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        int start = sql.indexOf("INSERT INTO " + table + " ");
        assertThat(start).as("INSERT INTO " + table).isNotNegative();
        boolean inLiteral = false;
        for (int i = start; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\'') {
                inLiteral = !inLiteral;
            } else if (c == ';' && !inLiteral) {
                return sql.substring(start, i);
            }
        }
        throw new AssertionError("INSERT INTO " + table + " has no closing semicolon");
    }
}
