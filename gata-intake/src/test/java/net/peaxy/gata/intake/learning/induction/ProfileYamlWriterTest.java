package net.peaxy.gata.intake.learning.induction;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfile;
import net.peaxy.gata.intake.extraction.profile.PatternConventions;
import net.peaxy.gata.intake.extraction.profile.ProfileParser;
import net.peaxy.gata.intake.extraction.structure.LineRole;
import net.peaxy.gata.intake.learning.induction.ProfileDraft.DraftRule;
import net.peaxy.gata.intake.learning.induction.RuleInducer.Induction;
import org.junit.jupiter.api.Test;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A written profile reads back to the draft's tree, which ProfileParser accepts: what a person
 * reviews is what was scored.
 */
class ProfileYamlWriterTest {

    private static final YAMLMapper YAML = new YAMLMapper();

    private static ProfileDraft fullDraft() {
        Induction induction = RuleInducer.induce(InductionFixtures.chapterDashManual(), 0.02, 0.8);
        ProfileDraft draft = ProfileDraft.start("induced-0193c0de-g1",
                "Induced from 3 training samples; the family's manuals", InductionFixtures.chunking());
        for (RuleOption o : induction.rules()) {
            draft = draft.withRule(new DraftRule(o, o.paragraphs(), o.depth()));
        }
        Induction steps = RuleInducer.induce(InductionFixtures.candidates("T 6 Click OK", "T 1 Select", "T 6 Click OK",
                "T 2 Enter", "T 1.1 Setup", "T 1.2 Login"), 0.02, 0);
        return draft.withBodyTitles(steps.bodyTitles()).withPrefixSequence(true).withPageLabels(induction.pageLabels());
    }

    private static Object read(String yaml) {
        return YAML.readValue(yaml, Object.class);
    }

    @Test
    void theWrittenProfileReadsBackToTheDraftsTree() {
        ProfileDraft draft = fullDraft();

        String yaml = ProfileYamlWriter.write(draft, List.of("Induced by learning session 0193c0de, group 1",
                "Generator induction-1"));

        assertEquals(draft.tree(), read(yaml), yaml);
    }

    @Test
    void theWrittenProfileIsValidAndReadsHeadingsAsMeant() {
        String yaml = ProfileYamlWriter.write(fullDraft(), List.of());
        ExtractionProfile profile = ProfileParser.parse(read(yaml));
        PatternConventions c = new PatternConventions(profile);

        assertEquals("induced-0193c0de-g1", profile.name());
        assertEquals(5, profile.structure().headings().size());
        assertTrue(profile.structure().prefixSequence());
        LineRole.Heading h = assertInstanceOf(LineRole.Heading.class,
                c.classifyParagraph("6-4.1 General. The following procedures apply."));
        assertEquals("6-4.1", h.number());
        assertEquals(4, h.depth());
        assertInstanceOf(LineRole.Body.class, c.classifyTitle("6 Click OK"), "a bare number title is body text");
        assertEquals("6", c.chapterKeyOfPageLabel("6-11"));
    }

    @Test
    void eachRuleHasItsEvidenceAboveIt() {
        String yaml = ProfileYamlWriter.write(fullDraft(), List.of("Induced by learning session 0193c0de, group 1"));

        assertTrue(yaml.startsWith("# Induced by learning session 0193c0de, group 1\n\nname: 'induced-0193c0de-g1'\n"), yaml);
        assertTrue(yaml.contains("    # paragraph: 6 candidates (35%), 100% counting up, 100% in paragraphs\n"
                + "    # e.g. \"1-1. SCOPE. This manual covers the pump.\" | \"1-2. PURPOSE. It describes operation.\" |"), yaml);
        assertTrue(yaml.contains("  # Titles that are only a number and text, and do not count up: 4 seen, 33% counting up;"), yaml);
        assertTrue(yaml.contains("    - name: 'chapter'\n      kind: 'CHAPTER'\n      in: ['TITLE']\n"), yaml);
        assertTrue(yaml.contains("'^CHAPTER\\s+(?<number>\\d{1,2}\\b)"), "patterns are written as they are, in single quotes");
        assertTrue(yaml.contains("description: 'Induced from 3 training samples; the family''s manuals'"),
                "a quote is doubled");
    }

    @Test
    void aDraftWithoutRulesIsValidToo() {
        ProfileDraft start = ProfileDraft.start("induced-empty", "nothing yet", InductionFixtures.chunking());

        String yaml = ProfileYamlWriter.write(start, List.of());

        assertTrue(yaml.contains("  headings: []\n"), yaml);
        assertEquals(start.tree(), read(yaml));
        assertTrue(ProfileParser.parse(read(yaml)).structure().headings().isEmpty());
    }

    @Test
    void rulesKeepTheProfileOrderAndAnOptionIsChosenOnce() {
        Induction induction = RuleInducer.induce(InductionFixtures.chapterDashManual(), 0.02, 0);
        List<RuleOption> options = induction.rules();
        ProfileDraft draft = ProfileDraft.start("x", "y", InductionFixtures.chunking());
        for (RuleOption o : options.reversed()) {
            draft = draft.withRule(new DraftRule(o, o.paragraphs(), o.depth()));
        }
        draft = draft.withRule(new DraftRule(options.get(3), false, 1));

        assertEquals(options, draft.rules().stream().map(DraftRule::option).toList());
        assertEquals(new DraftRule(options.get(3), false, 1), draft.rules().get(3));
    }

    @Test
    void scalarsAreQuotedSoYamlReadsThemAsWritten() {
        assertEquals("'it''s'", ProfileYamlWriter.scalar("it's"));
        assertEquals("'0'", ProfileYamlWriter.scalar("0"));
        assertEquals("'yes'", ProfileYamlWriter.scalar("yes"));
        assertEquals("true", ProfileYamlWriter.scalar(true));
        assertEquals("400", ProfileYamlWriter.scalar(400));
    }

    @Test
    void anyTreeIsWrittenWithItsCommentsAndReadsBack() {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("name", "titled");
        rule.put("kind", "TITLED");
        rule.put("pattern", "^(?<title>Torque .+)$");
        Map<String, Object> structure = new LinkedHashMap<>();
        structure.put("headings", List.of(rule));
        structure.put("bodyTitles", List.of("^\\d{1,2}\\s+\\S"));
        structure.put("unnumberedTitles", "BODY");
        Map<String, Object> tree = new LinkedHashMap<>();
        tree.put("name", "llm-0193c0de-g1");
        tree.put("description", "Peterbilt Trucks torque tables");
        tree.put("structure", structure);
        tree.put("chunking", InductionFixtures.chunking());

        String yaml = ProfileYamlWriter.writeTree(tree, List.of("Written by the chat model"),
                List.of(List.of("Torque tables such as \"Torque Values\".")), List.of("Procedure steps.", "Second line."));

        assertEquals(tree, read(yaml), yaml);
        assertTrue(yaml.startsWith("# Written by the chat model\n\nname: 'llm-0193c0de-g1'\n"), yaml);
        assertTrue(yaml.contains("\n    # Torque tables such as \"Torque Values\".\n    - name: 'titled'\n"), yaml);
        assertTrue(yaml.contains("\n  # Procedure steps.\n  # Second line.\n  bodyTitles:"), yaml);
    }

    @Test
    void aStringWithALineBreakIsDoubleQuotedAndReadsBack() {
        assertEquals("\"two\\nlines \\\"quoted\\\" \\\\d\"", ProfileYamlWriter.scalar("two\nlines \"quoted\" \\d"));
        assertEquals("two\nlines \\d", YAML.readValue("v: " + ProfileYamlWriter.scalar("two\nlines \\d"), Map.class).get("v"));
    }
}
