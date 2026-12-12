package local.kdt.gata.extraction.structure;

import local.kdt.gata.extraction.profile.BuiltinProfiles;
import local.kdt.gata.extraction.profile.PatternConventions;
import org.junit.jupiter.api.Test;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.List;
import java.util.Map;

import static local.kdt.gata.mineru.content.Fixtures.authoredContentList;
import static local.kdt.gata.mineru.content.Fixtures.contentList;
import static local.kdt.gata.mineru.content.Fixtures.page;
import static local.kdt.gata.mineru.content.Fixtures.paragraph;
import static local.kdt.gata.mineru.content.Fixtures.title;
import static org.assertj.core.api.Assertions.assertThat;

/** MinerU documents have pages; authored ones (step 21) do not, so they have no page labels. */
class StructuredDocumentPaginationTest {

    private static final DocumentConventions GENERIC = new PatternConventions(
            BuiltinProfiles.load(new YAMLMapper()).get(BuiltinProfiles.FALLBACK).profile());

    private static final Section ROOT = new Section(SectionKind.ROOT, null, "", 0, false, List.of(), List.of());

    @Test
    void minerUOutputIsPaginated() {
        StructuredDocument doc = StructureBuilder.build(contentList(page(title("Overview"), paragraph("Text."))), GENERIC);

        assertThat(doc.paginated()).isTrue();
        assertThat(doc.pageLabel(0)).isEqualTo("1");
    }

    @Test
    void authoredOutputHasNoPages() {
        StructuredDocument doc = StructureBuilder.build(
                authoredContentList(page(title("Overview"), paragraph("Text."))), GENERIC);

        assertThat(doc.paginated()).isFalse();
        assertThat(doc.pageLabel(0)).isEmpty();
    }

    @Test
    void aPrintedLabelIsUsedOnlyWhenTheDocumentHasPages() {
        Map<Integer, String> labels = Map.of(4, "2-3");

        assertThat(new StructuredDocument(null, null, "generic", ROOT, labels, List.of()).pageLabel(4)).isEqualTo("2-3");
        assertThat(new StructuredDocument(null, null, "generic", ROOT, labels, List.of()).pageLabel(5)).isEqualTo("6");
        assertThat(new StructuredDocument(null, null, "generic", ROOT, labels, List.of(), false).pageLabel(4)).isEmpty();
    }
}
