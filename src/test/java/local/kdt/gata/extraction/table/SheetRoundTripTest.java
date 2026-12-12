package local.kdt.gata.extraction.table;

import local.kdt.gata.authored.sheet.CsvCells;
import local.kdt.gata.authored.sheet.SheetCell;
import local.kdt.gata.authored.sheet.SheetContentList;
import local.kdt.gata.authored.sheet.SheetGrid;
import local.kdt.gata.extraction.profile.BuiltinProfiles;
import local.kdt.gata.extraction.profile.PatternConventions;
import local.kdt.gata.extraction.structure.DocumentConventions;
import local.kdt.gata.extraction.structure.StructureBuilder;
import local.kdt.gata.extraction.structure.StructuredDocument;
import local.kdt.gata.mineru.content.ContentList;
import local.kdt.gata.mineru.content.ContentListReader;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.ByteArrayInputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A sheet goes the whole way as step 27 takes it: step 21's blocks written as JSON, read back
 * AUTHORED, structured, classified, and normalized with one header row. Its column names are the
 * checked header, word for word, and every data row survives.
 */
class SheetRoundTripTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final DocumentConventions GENERIC = new PatternConventions(
            BuiltinProfiles.load(new YAMLMapper()).get(BuiltinProfiles.FALLBACK).profile());

    private static List<SheetCell> row(String... cells) {
        return Arrays.stream(cells).map(CsvCells::of).toList();
    }

    @Test
    void columnsAreTheCheckedHeader() {
        SheetGrid grid = new SheetGrid("Torques", List.of(
                row("Bolt torques – Rev C"),
                row("Size", "Torque", ""),
                row("", "in-lb", "N·m"),
                row("M6", "80", "9"),
                row("M8", "190", "21"),
                row("M10", "380", "43")));
        byte[] bytes = JSON.writeValueAsBytes(List.of(SheetContentList.blocks(List.of(grid), "torques").blocks()));
        ContentList list = ContentListReader.read(new ByteArrayInputStream(bytes), JSON, ContentList.Origin.AUTHORED);

        StructuredDocument doc = StructureBuilder.build(list, GENERIC);
        TableCandidate c = TableClassifier.classify(list, doc, Map.of(), true).tables().getFirst();
        NormalizedTable t = ExtractedParts.build(c, TableExtractionStepHandler.tablesByElement(doc).get(c.elementIndex()),
                Map.of(), Map.of(), 1).grid();

        assertThat(c.category()).isEqualTo(TableCategory.REAL_COMPLETE);
        assertThat(c.caption()).isEqualTo("Bolt torques – Rev C");
        assertThat(c.sectionPath()).isEqualTo("Torques");
        assertThat(c.pages()).isEmpty();
        assertThat(t.columns()).containsExactly("Size", "Torque / in-lb", "Torque / N·m");
        assertThat(t.rows()).extracting(NormalizedTable.Row::cells)
                .containsExactly(List.of("M6", "80", "9"), List.of("M8", "190", "21"), List.of("M10", "380", "43"));
    }
}
