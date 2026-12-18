package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.intake.extraction.profile.BuiltinProfiles;
import net.peaxy.gata.intake.extraction.profile.PatternConventions;
import net.peaxy.gata.intake.extraction.profile.ProfileParser;
import org.junit.jupiter.api.Test;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.List;

import static net.peaxy.gata.intake.mineru.content.Fixtures.authoredContentList;
import static net.peaxy.gata.intake.mineru.content.Fixtures.contentList;
import static net.peaxy.gata.intake.mineru.content.Fixtures.heading;
import static net.peaxy.gata.intake.mineru.content.Fixtures.page;
import static net.peaxy.gata.intake.mineru.content.Fixtures.paragraph;
import static net.peaxy.gata.intake.mineru.content.Fixtures.text;
import static org.assertj.core.api.Assertions.assertThat;

/** The structure rules for authored content lists (step 210): headings by level, paragraphs kept apart. */
class AuthoredStructureTest {

    private static final YAMLMapper YAML = new YAMLMapper();

    private static final DocumentConventions GENERIC = new PatternConventions(
            BuiltinProfiles.load(YAML).get(BuiltinProfiles.FALLBACK).profile());

    /** A profile whose numbered headings may also be paragraphs, as in plain-text standards. */
    private static final DocumentConventions NUMBERED_PARAGRAPHS = new PatternConventions(ProfileParser.parseYaml("""
            name: numbered-paragraphs
            structure:
              headings:
                - name: decimal
                  kind: NUMBERED
                  in: [TITLE, PARAGRAPH]
                  pattern: '^(?<number>(?<parts>\\d{1,2}(?:\\.\\d{1,3}){0,5}))\\.?\\s+(?=\\p{Lu})(?<title>.+)$'
                  depthOffset: 0
            """, YAML));

    private static List<String> titles(List<Section> sections) {
        return sections.stream().map(Section::title).toList();
    }

    private static List<Unit> units(StructuredDocument doc, String title) {
        return doc.sections().stream().map(StructuredDocument.SectionPath::section)
                .filter(s -> s.title().equals(title)).findFirst().orElseThrow().units();
    }

    @Test
    void headingsNestByTheirLevel() {
        StructuredDocument doc = StructureBuilder.build(authoredContentList(page(
                heading("Pump P-101", 1),
                heading("Installation", 2),
                text("Mount the pump."),
                heading("Wiring", 3),
                text("Connect the motor."),
                heading("Service", 2),
                text("Replace the seals yearly."))), GENERIC);

        Section pump = doc.root().children().getFirst();
        assertThat(titles(doc.root().children())).containsExactly("Pump P-101");
        assertThat(titles(pump.children())).containsExactly("Installation", "Service");
        assertThat(titles(pump.children().getFirst().children())).containsExactly("Wiring");
    }

    @Test
    void aNumberedHeadingKeepsItsNumberAtTheAuthorsDepth() {
        StructuredDocument doc = StructureBuilder.build(authoredContentList(page(
                heading("Guide", 1),
                heading("2.3 Wiring", 3), // the number alone would say depth 2
                text("Connect the motor."))), GENERIC);

        Section wiring = doc.root().children().getFirst().children().getFirst();
        assertThat(wiring.number()).isEqualTo("2.3");
        assertThat(wiring.depth()).isEqualTo(3);
    }

    @Test
    void aParagraphThatLooksNumberedStaysTextWhenTheFileHasHeadings() {
        StructuredDocument doc = StructureBuilder.build(authoredContentList(page(
                heading("Guide", 1),
                text("2.3 Wiring is covered in the next guide."))), NUMBERED_PARAGRAPHS);

        Section guide = doc.root().children().getFirst();
        assertThat(guide.children()).isEmpty();
        assertThat(guide.units()).singleElement().isInstanceOf(Unit.Prose.class);
    }

    @Test
    void withoutHeadingsParagraphsGoToTheProfile() {
        // Plain text: step 210 writes no titles, so numbered paragraphs open sections as in a PDF.
        StructuredDocument doc = StructureBuilder.build(authoredContentList(page(
                text("This guide covers the pump."),
                text("2.3 Wiring"),
                text("Connect the motor."))), NUMBERED_PARAGRAPHS);

        assertThat(doc.root().children()).singleElement().satisfies(s -> assertThat(s.number()).isEqualTo("2.3"));
    }

    @Test
    void authoredParagraphsAreNeverJoined() {
        // MinerU: a paragraph without an end mark followed by one in lower case is one paragraph cut
        // by a page break. In an authored file the blank line between them is the author's.
        StructuredDocument mineru = StructureBuilder.build(contentList(page(
                paragraph("Socket wrench"), paragraph("torque wrench set."))), GENERIC);
        StructuredDocument authored = StructureBuilder.build(authoredContentList(page(
                heading("Tools", 1), text("Socket wrench"), text("torque wrench set."))), GENERIC);

        assertThat(mineru.root().units()).hasSize(1);
        assertThat(units(authored, "Tools")).hasSize(2);
    }

    @Test
    void anAdmonitionHeadingTakesTheParagraphAfterIt() {
        StructuredDocument doc = StructureBuilder.build(authoredContentList(page(
                heading("Service", 1),
                heading("WARNING", 3),
                text("Let the pump cool before opening it."),
                text("Remove the cover."))), GENERIC);

        assertThat(units(doc, "Service")).satisfiesExactly(
                u -> assertThat(u).isInstanceOfSatisfying(Unit.Admonition.class,
                        a -> assertThat(a.text()).isEqualTo("Let the pump cool before opening it.")),
                u -> assertThat(u).isInstanceOf(Unit.Prose.class));
    }
}
