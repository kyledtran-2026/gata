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
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StepTest {

    private static final String SEED = "db/migration/V1_10__seed_data.sql";
    /** Steps added after the frozen baseline, each with its INSERT INTO gata_ingestion_steps. */
    private static final List<String> STEP_MIGRATIONS = List.of("db/migration/V1_19__reread_text_step.sql");
    private static final String FUNCTIONS = "db/migration/V1_01__extensions_and_functions.sql";
    private static final String VIEWS = "db/migration/R__views.sql";
    private static final Pattern STEP_FUNCTION = Pattern.compile(
            "CREATE FUNCTION (gata_(?:first|last)_step)\\(\\).*?SELECT (\\d+)", Pattern.DOTALL);
    /** A step id written into a view's select list: {@code SELECT ingestion_run_id AS run_id, 300 AS step}. */
    private static final Pattern VIEW_STEP = Pattern.compile("SELECT ingestion_run_id(?: AS run_id)?, (\\d+)");
    private static final Pattern CATALOG_ROW = Pattern.compile("\\(\\s*(\\d+)\\s*,\\s*'([a-z_]+)'");
    private static final Pattern STEP_LIST = Pattern.compile("'\\{([0-9,]+)}'");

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
        assertThat(Step.parse("parse-mineru")).isSameAs(Step.PARSE_MINERU);
        assertThat(Step.parse("0400")).isSameAs(Step.CHUNK);
        assertThat(Step.parse("reread-text")).isSameAs(Step.REREAD_TEXT);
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
        // Before the last parsing step, so a run held at parse_authored has its text read again.
        assertThat(Step.REREAD_TEXT.isAfter(Step.PARSE_MINERU)).isTrue();
        assertThat(Step.REREAD_TEXT.isBefore(Step.PARSE_AUTHORED)).isTrue();
    }

    @Test
    void servicesMatchWhatTheStepsCall() {
        assertThat(ModelService.MINERU.steps()).containsExactly(Step.PARSE_MINERU);
        assertThat(ModelService.VISION.steps()).containsExactly(Step.DESCRIBE_IMAGES, Step.REREAD_TABLE_PAGES);
        assertThat(ModelService.CHAT.steps()).containsExactly(Step.EXTRACT_TABLES, Step.CONTEXT_LINES, Step.QUESTIONS);
        assertThat(ModelService.EMBEDDING.steps()).containsExactly(Step.EMBED);
        assertThat(Step.CHUNK.service()).isNull();
        assertThat(Step.REREAD_TEXT.service()).isNull();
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

    /** The baseline seed and every later step migration together hold exactly the enum's ids and codes. */
    @Test
    void matchesTheSeededCatalog() throws IOException {
        Map<Integer, String> seeded = new TreeMap<>();
        for (String migration : catalogMigrations()) {
            Matcher row = CATALOG_ROW.matcher(insertBlock(migration, "gata_ingestion_steps"));
            while (row.find()) {
                seeded.put(Integer.parseInt(row.group(1)), row.group(2));
            }
        }
        Map<Integer, String> declared = Arrays.stream(Step.values())
                .collect(Collectors.toMap(Step::id, Step::code, (a, b) -> a, LinkedHashMap::new));
        assertThat(seeded).containsExactlyEntriesOf(declared);
    }

    @Test
    void stepListsUseOnlyKnownSteps() throws IOException {
        // Arrays have no foreign key, so this is the build's check of the seeded and updated step lists.
        int lists = 0;
        for (String text : List.of(insertBlock(SEED, "gata_map_ingestion_steps"), resource(STEP_MIGRATIONS.getFirst()))) {
            Matcher list = STEP_LIST.matcher(text);
            while (list.find()) {
                lists++;
                List<Integer> ids = Arrays.stream(list.group(1).split(",")).map(Integer::parseInt).toList();
                for (int id : ids) {
                    assertThat(Step.find(id)).as("step %d in a step list", id).isPresent();
                }
            }
        }
        assertThat(lists).isPositive();
    }

    @Test
    void theTextReReadIsAnOptionalStepOfPdfsOnly() throws IOException {
        String update = resource(STEP_MIGRATIONS.getFirst());
        assertThat(update).contains("WHERE ext = 'pdf'")
                .contains("steps          = '{100,200,205,300,310,320,400,500,600,700,1000}'")
                .contains("optional_steps = '{205,300,310,320,500,600}'");
    }

    @Test
    void sqlFirstAndLastStepMatchTheEnum() throws IOException {
        Map<String, Integer> functions = new LinkedHashMap<>();
        Matcher fn = STEP_FUNCTION.matcher(resource(FUNCTIONS));
        while (fn.find()) {
            functions.put(fn.group(1), Integer.parseInt(fn.group(2)));
        }
        assertThat(functions).containsExactlyInAnyOrderEntriesOf(Map.of(
                "gata_first_step", Step.first().id(),
                "gata_last_step", Step.last().id()));
    }

    /**
     * gata_item_facts names each item table's step by its number, because SQL has no constants; a
     * number that is not a step would drop the rows in its join to the catalog without an error.
     */
    @Test
    void stepIdsWrittenInViewsAreSteps() throws IOException {
        Matcher m = VIEW_STEP.matcher(resource(VIEWS));
        int found = 0;
        while (m.find()) {
            assertThat(Step.find(Integer.parseInt(m.group(1)))).as("step id in %s", m.group()).isPresent();
            found++;
        }
        assertThat(found).as("step ids found in " + VIEWS).isPositive();
    }

    private static List<String> catalogMigrations() {
        return java.util.stream.Stream.concat(java.util.stream.Stream.of(SEED), STEP_MIGRATIONS.stream()).toList();
    }

    /**
     * The statement inserting into {@code table}, up to the semicolon that ends it. Descriptions are
     * prose and may hold a semicolon themselves (step 400's does), so only one outside a string
     * literal counts. A quote written twice inside a literal ({@code 'it''s'}) toggles twice and
     * leaves the state as it was, so it needs no special case.
     */
    private static String insertBlock(String migration, String table) throws IOException {
        String sql = resource(migration);
        int start = sql.indexOf("INSERT INTO " + table + " ");
        assertThat(start).as("INSERT INTO " + table + " in " + migration).isNotNegative();
        boolean inLiteral = false;
        for (int i = start; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\'') {
                inLiteral = !inLiteral;
            } else if (c == ';' && !inLiteral) {
                return sql.substring(start, i);
            }
        }
        throw new AssertionError("INSERT INTO " + table + " in " + migration + " has no closing semicolon");
    }

    /** A migration from the classpath, as Flyway reads it. */
    private static String resource(String path) throws IOException {
        try (InputStream in = StepTest.class.getClassLoader().getResourceAsStream(path)) {
            assertThat(in).as(path + " on the classpath").isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
