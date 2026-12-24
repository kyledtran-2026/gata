package net.peaxy.gata.intake.baseline;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** The baseline tables as V1_29 creates them: the level checks hold the enum's codes, and every column is commented. */
class BaselineMigrationTest {

    private static String migration() throws IOException {
        try (InputStream in = BaselineMigrationTest.class.getResourceAsStream("/db/migration/V1_29__baseline_index.sql")) {
            assertThat(in).as("V1_29 on the classpath").isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void bothLevelChecksHoldTheEnumsCodes() throws IOException {
        Matcher m = Pattern.compile("CHECK \\(level IN \\(([^)]*)\\)\\)").matcher(migration());
        int checks = 0;
        while (m.find()) {
            checks++;
            assertThat(Arrays.stream(m.group(1).split(",")).map(s -> s.strip().replace("'", "")).toList())
                    .containsExactly(Arrays.stream(BaselineLevel.values()).map(BaselineLevel::code).toArray(String[]::new));
        }
        assertThat(checks).isEqualTo(2);
    }

    @Test
    void itRunsTwiceAndEveryColumnIsCommented() throws IOException {
        String sql = migration();
        assertThat(sql).doesNotContainPattern("CREATE (TABLE|INDEX) (?!IF NOT EXISTS)")
                .doesNotContainPattern("CREATE (FUNCTION|TRIGGER)");
        Map<String, List<String>> tables = Map.of(
                "gata_baseline_chunks", List.of("id", "ingestion_run_id", "level", "project_id", "document_id", "ordinal",
                        "section_path", "header", "text", "token_count", "first_page_idx", "last_page_idx", "page_labels",
                        "element_indexes", "embed_sha256", "tsv", "created"),
                "gata_baseline_embeddings", List.of("space_id", "chunk_id", "embedding", "created"),
                "gata_baseline_builds", List.of("ingestion_run_id", "level", "space_id", "builder_version", "settings",
                        "chunks", "embedded", "reused", "input_tokens", "built_at"));
        tables.forEach((table, columns) -> {
            assertThat(sql).contains("COMMENT ON TABLE " + table + " IS");
            columns.forEach(c -> assertThat(sql).contains("COMMENT ON COLUMN " + table + "." + c + " IS"));
        });
    }
}
