package net.peaxy.gata.intake.ingestion.step;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Keeps {@link Steps} and the migrations in step. The step ids are written three times: in
 * Steps, in the catalog rows of V1_10__seed_data.sql, and in gata_first_step()/gata_last_step()
 * of V1_01__extensions_and_functions.sql. Nothing at run time would notice if they drifted apart until
 * a run stopped on an unknown step, so this test reads the migrations from the classpath and
 * compares.
 *
 * <p>The constant's name is the step code in upper case (PARSE_MINERU is parse_mineru), which is
 * what lets the test pair them without a second table.
 */
class StepsTest {

    private static final String MIGRATIONS = "/db/migration/";
    private static final String FUNCTIONS = "V1_01__extensions_and_functions.sql";
    private static final String SEED = "V1_10__seed_data.sql";
    private static final String VIEWS = "R__views.sql";
    /** A step id written into a view's select list: {@code SELECT ingestion_run_id AS run_id, 300 AS step}. */
    private static final Pattern VIEW_STEP = Pattern.compile("SELECT ingestion_run_id(?: AS run_id)?, (\\d+)");
    /** A catalog row: {@code (200,  'parse_mineru', ...}. */
    private static final Pattern CATALOG_ROW = Pattern.compile("^\\s*\\((\\d+),\\s*'([a-z_]+)'", Pattern.MULTILINE);
    private static final Pattern STATEMENT_END = Pattern.compile("\\)\\s*;\\s*$", Pattern.MULTILINE);
    private static final Pattern STEP_FUNCTION = Pattern.compile(
            "CREATE FUNCTION (gata_(?:first|last)_step)\\(\\).*?SELECT (\\d+)", Pattern.DOTALL);

    @Test
    void catalogRowsMatchTheConstants() throws IOException {
        String seed = migration(SEED);
        int start = seed.indexOf("INSERT INTO gata_ingestion_steps");
        assertThat(start).as("step catalog insert in " + SEED).isNotNegative();
        // Descriptions may hold a semicolon, so the statement ends at the ");" closing a line.
        Matcher close = STATEMENT_END.matcher(seed);
        assertThat(close.find(start)).as("end of the step catalog insert").isTrue();
        int end = close.end();

        Map<String, Integer> catalog = new TreeMap<>();
        Matcher row = CATALOG_ROW.matcher(seed.substring(start, end));
        while (row.find()) {
            catalog.put(row.group(2), Integer.parseInt(row.group(1)));
        }

        assertThat(stepConstants()).isEqualTo(catalog);
    }

    @Test
    void sqlFirstAndLastStepMatchTheConstants() throws IOException {
        Map<String, Integer> functions = new TreeMap<>();
        Matcher fn = STEP_FUNCTION.matcher(migration(FUNCTIONS));
        while (fn.find()) {
            functions.put(fn.group(1), Integer.parseInt(fn.group(2)));
        }

        assertThat(functions).containsExactlyInAnyOrderEntriesOf(Map.of(
                "gata_first_step", Steps.FIRST,
                "gata_last_step", Steps.LAST));
    }

    /**
     * gata_item_facts names each item table's step by its number, because SQL has no constants; a
     * number that is not a step would drop the rows in its join to the catalog without an error.
     */
    @Test
    void stepIdsWrittenInViewsAreCatalogSteps() throws IOException {
        Set<Integer> ids = Set.copyOf(stepConstants().values());
        Matcher m = VIEW_STEP.matcher(migration(VIEWS));
        int found = 0;
        while (m.find()) {
            assertThat(ids).as("step id in %s", m.group()).contains(Integer.parseInt(m.group(1)));
            found++;
        }
        assertThat(found).as("step ids found in " + VIEWS).isPositive();
    }

    @Test
    void textFormIsTheNumber() {
        assertThat(Steps.DESCRIBE_IMAGES_TEXT).isEqualTo(Integer.toString(Steps.DESCRIBE_IMAGES));
    }

    /** Step code to id, from every int constant except the FIRST/LAST aliases. */
    private static Map<String, Integer> stepConstants() {
        return Arrays.stream(Steps.class.getDeclaredFields())
                .filter(f -> Modifier.isStatic(f.getModifiers()) && f.getType() == int.class)
                .filter(f -> !f.getName().equals("FIRST") && !f.getName().equals("LAST"))
                .collect(Collectors.toMap(f -> f.getName().toLowerCase(Locale.ROOT), StepsTest::value,
                        (a, b) -> a, TreeMap::new));
    }

    private static int value(Field field) {
        try {
            return field.getInt(null);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String migration(String name) throws IOException {
        try (InputStream in = StepsTest.class.getResourceAsStream(MIGRATIONS + name)) {
            assertThat(in).as(MIGRATIONS + name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
