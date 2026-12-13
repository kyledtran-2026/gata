package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.table.TableCategory;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** How chunks name a table, with and without pages. */
class StoredTableNameTest {

    private static ChunkSources.StoredTable table(@Nullable String caption, @Nullable String label,
                                                  @Nullable String sectionPath, List<String> pages) {
        return new ChunkSources.StoredTable(UUID.randomUUID(), 4, List.of(4), TableCategory.REAL_COMPLETE, label,
                caption, sectionPath, 0, 0, pages, null, List.of("Part"), List.of(), List.of(), List.of(), false,
                null, null);
    }

    @Test
    void captionAndLabelAsBefore() {
        assertThat(table("Platform Parts", "Table 7-8", null, List.of("7-12")).name()).isEqualTo("Table 7-8 Platform Parts");
        assertThat(table(null, "Table 7-8", null, List.of("7-12")).name()).isEqualTo("Table 7-8");
        assertThat(table(null, null, "Chapter 7", List.of("7-12")).name()).isEqualTo("Table on page 7-12");
    }

    @Test
    void anUncaptionedTableWithoutPagesIsNamedBySection() {
        assertThat(table(null, null, "Pump P-101 > Torque values", List.of()).name()).isEqualTo("Table in Torque values");
        assertThat(table(null, null, null, List.of()).name()).isEqualTo("Table");
    }
}
