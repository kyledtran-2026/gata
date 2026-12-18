package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.profile.BuiltinProfiles;
import net.peaxy.gata.intake.extraction.profile.PatternConventions;
import net.peaxy.gata.intake.extraction.structure.DocumentConventions;
import net.peaxy.gata.intake.extraction.structure.StructureBuilder;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.mineru.content.ContentList;
import org.junit.jupiter.api.Test;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.Map;

import static net.peaxy.gata.intake.mineru.content.Fixtures.authoredContentList;
import static net.peaxy.gata.intake.mineru.content.Fixtures.contentList;
import static net.peaxy.gata.intake.mineru.content.Fixtures.html;
import static net.peaxy.gata.intake.mineru.content.Fixtures.page;
import static net.peaxy.gata.intake.mineru.content.Fixtures.table;
import static org.assertj.core.api.Assertions.assertThat;

/** Authored tables (step 210) are data tables whose first row is the header. */
class AuthoredTablesTest {

    private static final DocumentConventions GENERIC = new PatternConventions(
            BuiltinProfiles.load(new YAMLMapper()).get(BuiltinProfiles.FALLBACK).profile());

    /** A drawing register: title-block words as column names, few rows. */
    private static final String REGISTER = html(
            new String[]{"DWG NO", "SHEET", "SCALE", "DRAWN", "CHECKED"},
            new String[]{"D-1001", "1", "1:10", "JK", "LM"},
            new String[]{"D-1002", "2", "1:5", "JK", "LM"});

    /** Small values under a header with an empty cell: the normalizer's header guess takes them in. */
    private static final String TORQUES = html(
            new String[]{"SIZE", "TORQUE", ""},
            new String[]{"", "IN-LB", "N·M"},
            new String[]{"M6", "80", "9"},
            new String[]{"M8", "190", "21"});

    private static TableCandidate classified(ContentList list) {
        StructuredDocument doc = StructureBuilder.build(list, GENERIC);
        return TableClassifier.classify(list, doc, Map.of(), true).tables().getFirst();
    }

    private static NormalizedTable normalized(ContentList list, int headerRows) {
        StructuredDocument doc = StructureBuilder.build(list, GENERIC);
        TableCandidate c = TableClassifier.classify(list, doc, Map.of(), true).tables().getFirst();
        return ExtractedParts.build(c, TableExtractionStepHandler.tablesByElement(doc).get(c.elementIndex()),
                Map.of(), Map.of(), headerRows).grid();
    }

    @Test
    void aDrawingRegisterIsDataWhenAuthored() {
        assertThat(classified(contentList(page(table("", REGISTER, 100, 300)))).category())
                .isEqualTo(TableCategory.DRAWING);
        assertThat(classified(authoredContentList(page(table("", REGISTER, 100, 300)))).category())
                .isEqualTo(TableCategory.REAL_COMPLETE);
    }

    @Test
    void anAuthoredTableHasNoPages() {
        assertThat(classified(authoredContentList(page(table("", REGISTER, 100, 300)))).pages()).isEmpty();
    }

    @Test
    void theFirstRowIsTheHeaderWhenTheCountIsGiven() {
        ContentList list = authoredContentList(page(table("", TORQUES, 100, 300)));

        NormalizedTable found = normalized(list, ExtractedParts.FIND_HEADER);
        NormalizedTable given = normalized(list, 1);

        assertThat(found.rows()).hasSize(1); // "IN-LB / N·M" and "M6 / 80 / 9" taken as header rows
        assertThat(given.rows()).hasSize(3);
        assertThat(given.columns().getFirst()).isEqualTo("SIZE");
    }
}
