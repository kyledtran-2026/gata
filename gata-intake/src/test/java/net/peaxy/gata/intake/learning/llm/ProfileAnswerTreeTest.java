package net.peaxy.gata.intake.learning.llm;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfile;
import net.peaxy.gata.intake.extraction.profile.ProfileParser;
import net.peaxy.gata.intake.learning.induction.ProfileYamlWriter;
import org.junit.jupiter.api.Test;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProfileAnswerTreeTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object o) {
        return (List<Object>) o;
    }

    @Test
    void aFullAnswerBecomesTheProfileTree() {
        ProfileAnswerTree t = ProfileAnswerTree.of(LlmFixtures.full(), "llm-0193c0de-g1", LlmFixtures.chunking());

        assertEquals(List.of("name", "description", "structure", "chunking"), List.copyOf(t.tree().keySet()));
        assertEquals("llm-0193c0de-g1", t.tree().get("name"));
        assertEquals("Peterbilt Trucks service manuals with chapter-paragraph numbering.", t.tree().get("description"));
        assertEquals(LlmFixtures.chunking(), t.tree().get("chunking"));

        Map<String, Object> structure = map(t.tree().get("structure"));
        assertEquals(List.of("headings", "bodyTitles", "unnumberedTitles", "numbering", "pageLabels"),
                List.copyOf(structure.keySet()));
        List<Object> headings = list(structure.get("headings"));
        assertEquals(3, headings.size());
        assertEquals(List.of("name", "kind", "in", "pattern", "depth", "heading"), List.copyOf(map(headings.get(0)).keySet()));
        assertEquals(Map.of("0", "O"), map(headings.get(1)).get("numberMap"));
        Map<String, Object> paragraph = map(headings.get(2));
        assertEquals(List.of("name", "kind", "in", "pattern", "depthOffset", "runIn"), List.copyOf(paragraph.keySet()));
        assertEquals(2, paragraph.get("depthOffset"));
        assertEquals(List.of("TITLE", "PARAGRAPH"), paragraph.get("in"));
        assertEquals(List.of("^\\d{1,2}\\.?\\s+\\S"), structure.get("bodyTitles"));
        assertEquals(Map.of("prefixSequence", true), structure.get("numbering"));
        assertEquals("CHAPTER {key}", map(structure.get("pageLabels")).get("chapterHeading"));
    }

    @Test
    void fieldsThatCarryNothingAreLeftOut() {
        ProfileAnswerTree t = ProfileAnswerTree.of(LlmFixtures.minimal(), "llm-x-g2", LlmFixtures.chunking());

        Map<String, Object> structure = map(t.tree().get("structure"));
        assertEquals(List.of("headings", "unnumberedTitles"), List.copyOf(structure.keySet()));
        assertEquals("BODY", structure.get("unnumberedTitles"));
        Map<String, Object> decimal = map(list(structure.get("headings")).getFirst());
        assertFalse(decimal.containsKey("heading"), "a blank heading template is left out");
        assertFalse(decimal.containsKey("depth"));
        assertFalse(decimal.containsKey("runIn"));
        assertFalse(decimal.containsKey("numberMap"));
        assertEquals(0, decimal.get("depthOffset"), "an offset of 0 is a value, not nothing");
        assertTrue(t.bodyTitleReasons().isEmpty());
    }

    @Test
    void theReasonsAreKeptPerRuleAndPerBodyTitle() {
        ProfileAnswerTree t = ProfileAnswerTree.of(LlmFixtures.full(), "llm-x-g1", LlmFixtures.chunking());

        assertEquals(3, t.ruleReasons().size());
        assertEquals("Chapters such as \"CHAPTER 3 BRAKES\".", t.ruleReasons().getFirst());
        assertEquals(List.of("Steps of the bound-in Bendix manual, \"6 Click OK\"."), t.bodyTitleReasons());
    }

    @Test
    void theTreeIsAProfileTheParserAccepts() {
        ExtractionProfile p = ProfileParser.parse(ProfileAnswerTree.of(LlmFixtures.full(), "llm-x-g1",
                LlmFixtures.chunking()).tree());

        assertEquals("llm-x-g1", p.name());
        assertEquals(3, p.structure().headings().size());
        assertTrue(p.structure().prefixSequence());
        assertEquals(1, p.structure().bodyTitles().size());
        assertTrue(p.structure().headings().get(2).runIn());
    }

    @Test
    void theWrittenYamlReadsBackToTheTreeWithTheReasonsAsComments() {
        ProfileAnswerTree t = ProfileAnswerTree.of(LlmFixtures.full(), "llm-x-g1", LlmFixtures.chunking());

        String yaml = ProfileYamlWriter.writeTree(t.tree(), List.of("Written by the chat model"),
                t.ruleReasons().stream().map(List::of).toList(), t.bodyTitleReasons());

        assertEquals(t.tree(), new YAMLMapper().readValue(yaml, Object.class), yaml);
        assertTrue(yaml.contains("    # Chapters such as \"CHAPTER 3 BRAKES\".\n    - name: 'chapter'\n"), yaml);
        assertTrue(yaml.contains("  # Steps of the bound-in Bendix manual, \"6 Click OK\".\n  bodyTitles:"), yaml);
    }

    @Test
    void noPageLabelsIsNoPageLabelsBlock() {
        ProfileAnswerTree t = ProfileAnswerTree.of(LlmFixtures.minimal(), "llm-x-g2", LlmFixtures.chunking());

        assertNull(map(t.tree().get("structure")).get("pageLabels"));
    }
}
