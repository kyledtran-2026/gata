package net.peaxy.gata.intake.chunking;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** gata_run_garbled_words as V1_24 creates it: it runs twice, holds its checks, and every column is commented. */
class GarbleMigrationTest {

    private static String migration() throws IOException {
        try (InputStream in = GarbleMigrationTest.class.getResourceAsStream("/db/migration/V1_24__run_garbled_words.sql")) {
            assertThat(in).as("V1_24 on the classpath").isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void itRunsTwiceHoldsItsChecksAndEveryColumnIsCommented() throws IOException {
        String sql = migration();
        assertThat(sql).contains("CREATE TABLE IF NOT EXISTS gata_run_garbled_words")
                .contains("CHECK (in_document <@ suggestions)")
                .contains("CHECK (suggested OR cardinality(suggestions) = 0)")
                .contains("COMMENT ON TABLE gata_run_garbled_words IS");
        for (String column : List.of("ingestion_run_id", "word", "occurrences", "element_indexes", "suggestions",
                "in_document", "suggested", "created")) {
            assertThat(sql).contains("COMMENT ON COLUMN gata_run_garbled_words." + column + " IS");
        }
    }
}
