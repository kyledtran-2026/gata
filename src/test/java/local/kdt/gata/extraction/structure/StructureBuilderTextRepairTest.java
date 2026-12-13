package local.kdt.gata.extraction.structure;

import local.kdt.gata.extraction.profile.BuiltinProfiles;
import local.kdt.gata.extraction.profile.PatternConventions;
import org.junit.jupiter.api.Test;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.List;

import static local.kdt.gata.mineru.content.Fixtures.authoredContentList;
import static local.kdt.gata.mineru.content.Fixtures.contentList;
import static local.kdt.gata.mineru.content.Fixtures.page;
import static local.kdt.gata.mineru.content.Fixtures.paragraph;
import static local.kdt.gata.mineru.content.Fixtures.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Line-break hyphens are repaired only where the source had line breaks. */
class StructureBuilderTextRepairTest {

    private static final DocumentConventions GENERIC = new PatternConventions(
            BuiltinProfiles.load(new YAMLMapper()).get(BuiltinProfiles.FALLBACK).profile());

    private static List<String> texts(StructuredDocument doc) {
        return doc.root().units().stream().map(u -> ((Unit.Prose) u).text()).toList();
    }

    @Test
    void aPdfsBrokenWordIsRejoinedAndReported() {
        StructuredDocument doc = StructureBuilder.build(contentList(page(
                paragraph("Remove the STA-TOR.", 100, 100),
                paragraph("Inspect the STATOR windings.", 100, 140))), GENERIC);

        assertEquals(List.of("Remove the STATOR.", "Inspect the STATOR windings."), texts(doc));
        assertEquals(1, doc.splitWords().size());
        assertEquals(SplitWord.Decision.JOIN, doc.splitWords().getFirst().decision());
    }

    @Test
    void wordHtmlAndAuthoredFilesKeepTheirHyphens() {
        // MinerU's native reading of a Word file: blocks without boxes. Step 21: authored.
        StructuredDocument word = StructureBuilder.build(contentList(page(
                text("Remove the STA-TOR."), text("Inspect the STATOR windings."))), GENERIC);
        StructuredDocument authored = StructureBuilder.build(authoredContentList(page(
                text("Remove the STA-TOR."), text("Inspect the STATOR windings."))), GENERIC);

        assertEquals("Remove the STA-TOR.", texts(word).getFirst());
        assertTrue(word.splitWords().isEmpty());
        assertEquals("Remove the STA-TOR.", texts(authored).getFirst());
        assertTrue(authored.splitWords().isEmpty());
    }
}
