package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.structure.AcronymHarvester;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * gata_spacing_decisions and gata_run_terms as V1_23 creates them: the code checks hold the enums'
 * codes, readings may only remove spaces, the migration runs twice, and every column is commented.
 */
class SpacingDecisionMigrationTest {

    private static String migration() throws IOException {
        return SpacedClauseMigrationTest.read("/db/migration/V1_23__spacing_decisions_and_terms.sql");
    }

    private static List<String> codes(String sql, String constraint) {
        Matcher m = Pattern.compile(constraint + " CHECK \\(source IN \\(([^)]*)\\)\\)").matcher(sql);
        assertThat(m.find()).as(constraint).isTrue();
        return Arrays.stream(m.group(1).split(",")).map(s -> s.strip().replace("'", "")).toList();
    }

    @Test
    void theSourceChecksHoldTheEnumsCodes() throws IOException {
        String sql = migration();
        assertThat(codes(sql, "gata_spacing_decisions_source_ck")).containsExactly(
                Arrays.stream(SpacingDecisionSource.values()).map(SpacingDecisionSource::code).toArray(String[]::new));
        assertThat(codes(sql, "gata_run_terms_source_ck")).containsExactly(
                Arrays.stream(AcronymHarvester.Source.values()).map(AcronymHarvester.Source::code).toArray(String[]::new));
    }

    @Test
    void aReadingMayOnlyRemoveSpaces() throws IOException {
        assertThat(migration())
                .contains("CHECK (regexp_replace(reading, '\\s', '', 'g') = regexp_replace(clause_key, '\\s', '', 'g'))")
                .contains("CHECK (reading <> clause_key)");
    }

    @Test
    void itRunsTwiceAndEveryColumnIsCommented() throws IOException {
        String sql = migration();
        assertThat(sql).contains("CREATE TABLE IF NOT EXISTS gata_spacing_decisions")
                .contains("CREATE TABLE IF NOT EXISTS gata_run_terms")
                .contains("CREATE INDEX IF NOT EXISTS")
                .contains("CREATE OR REPLACE TRIGGER")
                .contains("DROP CONSTRAINT IF EXISTS gata_run_spaced_clauses_outcome_ck");
        for (String column : List.of("id", "project_id", "clause_key", "reading", "source", "model", "prompt_version",
                "created", "updated")) {
            assertThat(sql).contains("COMMENT ON COLUMN gata_spacing_decisions." + column + " IS");
        }
        for (String column : List.of("ingestion_run_id", "short_form", "long_form", "long_form_key", "source",
                "occurrences", "first_element_index", "created")) {
            assertThat(sql).contains("COMMENT ON COLUMN gata_run_terms." + column + " IS");
        }
        assertThat(sql).contains("COMMENT ON TABLE gata_spacing_decisions IS").contains("COMMENT ON TABLE gata_run_terms IS");
    }
}
