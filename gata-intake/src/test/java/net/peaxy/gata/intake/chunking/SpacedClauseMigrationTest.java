package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.structure.SpacedClause;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * gata_run_spaced_clauses as V1_20 creates it: the outcome check holds the enum's codes, and every
 * column has a comment. CodedValueVerifier checks the codes against the database at startup; this
 * catches a mismatch in the build.
 */
class SpacedClauseMigrationTest {

    private static String migration() throws IOException {
        try (InputStream in = SpacedClauseMigrationTest.class
                .getResourceAsStream("/db/migration/V1_20__run_spaced_clauses.sql")) {
            assertThat(in).as("V1_20 on the classpath").isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void theOutcomeCheckHoldsTheEnumsCodes() throws IOException {
        Matcher m = Pattern.compile("outcome IN \\(([^)]*)\\)").matcher(migration());
        assertThat(m.find()).isTrue();
        List<String> codes = Arrays.stream(m.group(1).split(",")).map(s -> s.strip().replace("'", "")).toList();

        assertThat(codes).containsExactly(Arrays.stream(SpacedClause.Outcome.values())
                .map(SpacedClause.Outcome::code).toArray(String[]::new));
    }

    @Test
    void everyColumnIsCommented() throws IOException {
        String sql = migration();
        for (String column : List.of("ingestion_run_id", "clause_no", "element_index", "outcome", "original",
                "repaired", "spans", "fragments", "created")) {
            assertThat(sql).contains("COMMENT ON COLUMN gata_run_spaced_clauses." + column + " IS");
        }
        assertThat(sql).contains("COMMENT ON TABLE gata_run_spaced_clauses IS");
        assertThat(sql).contains("CREATE TABLE IF NOT EXISTS").contains("CREATE INDEX IF NOT EXISTS");
    }
}
