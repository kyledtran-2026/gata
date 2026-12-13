package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.common.util.Hashes;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfile;
import net.peaxy.gata.intake.extraction.structure.Section;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.table.LayoutText;
import net.peaxy.gata.intake.extraction.table.NormalizedTable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ChunkPiecesTest {

    @Test
    void embedTextMatchesTheDatabaseFunction() {
        assertEquals("H\n\nbody", ChunkText.embedText("H", "body"));
        assertEquals("body", ChunkText.embedText("", "body"));
        assertEquals(Hashes.sha256Hex("H\n\nbody"), ChunkText.embedSha256("H", "body"));
    }

    @Test
    void modelBudgetCapsTheProfile() {
        ExtractionProfile.Chunking profile = new ExtractionProfile.Chunking(400, 800, 80, 50,
                Set.of(ExtractionProfile.Exclusion.NAVIGATION), 30);
        ChunkSettings roomy = ChunkSettings.of(profile, 8191);
        assertEquals(800, roomy.maxTokens());
        assertEquals(400, roomy.targetTokens());
        ChunkSettings tight = ChunkSettings.of(profile, 300);
        assertEquals(300, tight.maxTokens());
        assertEquals(300, tight.targetTokens());
        assertEquals(80, tight.minTokens());
        assertEquals(50, tight.overlapTokens());
    }

    @Test
    void layoutTextKeepsEachRowsCellsOnce() {
        String text = LayoutText.render(
                List.of(List.of("DA FORM 2028", "DA FORM 2028", "")),
                List.of(new NormalizedTable.Row(1, List.of("1. PUBLICATION NUMBER", "2. VOL/PART", "2. VOL/PART"), 0),
                        new NormalizedTable.Row(2, List.of("1. PUBLICATION NUMBER", "2. VOL/PART"), 0),
                        new NormalizedTable.Row(3, List.of(" ", ""), 0)));
        assertEquals("DA FORM 2028\n1. PUBLICATION NUMBER | 2. VOL/PART", text);
    }

    @Test
    void gfmEscapesPipesAndNamesUnnamedColumns() {
        String gfm = TableText.gfm(List.of("A", ""), List.of(new NormalizedTable.Row(1, List.of("x|y", "z", "extra"), 1)));
        assertEquals("""
                | A | Column 2 | Column 3 |
                | --- | --- | --- |
                | x\\|y | z | extra |""", gfm);
    }

    @Test
    void documentLineUsesIdAndTitle() {
        assertEquals("TM-4410 Lift Manual", ChunkingStepHandler.documentLine(doc("Lift Manual", "TM-4410"), "x.pdf"));
        assertEquals("TM-4410 Lift Manual", ChunkingStepHandler.documentLine(doc("TM-4410 Lift Manual", "TM-4410"), "x.pdf"));
        assertEquals("Lift Manual", ChunkingStepHandler.documentLine(doc("Lift Manual", null), "x.pdf"));
        assertEquals("manual-v2", ChunkingStepHandler.documentLine(doc(null, null), "manual-v2.pdf"));
    }

    static StructuredDocument doc(String title, String id) {
        return new StructuredDocument(title, id, "t", new Section(SectionKind.ROOT, null, "", 0, false, List.of(), List.of()),
                Map.of(), List.of());
    }
}
