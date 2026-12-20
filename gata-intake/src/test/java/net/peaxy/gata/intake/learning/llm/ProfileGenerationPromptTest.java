package net.peaxy.gata.intake.learning.llm;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfile;
import net.peaxy.gata.intake.learning.llm.ProfileGenerationPrompt.Context;
import net.peaxy.gata.intake.learning.llm.ProfileGenerationPrompt.Scored;
import net.peaxy.gata.intake.llm.JsonSchema;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProfileGenerationPromptTest {

    private static final UUID DOC = UUID.nameUUIDFromBytes("brakes".getBytes());
    private static final String BASELINE_YAML = """
            name: generic
            structure:
              headings: []
            """;

    private static StructureFeedback feedback() {
        return new StructureFeedback(DOC, "brakes.pdf", 0.412, 0.8, 40, 12, 3, 2, List.of("6 Click OK", "1 Select"),
                0.34, "CHAPTER 3 BRAKES > 3-4 AIR DRYER", Set.of());
    }

    private static Context context() {
        return new Context(3, "generic", BASELINE_YAML, List.of(feedback()),
                List.of(new HeadingSamples.Shape("N-N.", 2, 180, List.of("3-1. INTRODUCTION.", "3-2. AIR DRYER."))),
                List.of(new HeadingSamples.Sample("3-1. INTRODUCTION.\nThis chapter", ExtractionProfile.Source.PARAGRAPH,
                                "N-N.", "brakes.pdf", 12, false),
                        new HeadingSamples.Sample("CHAPTER 3 BRAKES", ExtractionProfile.Source.TITLE, "CHAPTER N",
                                "brakes.pdf", 11, true)));
    }

    @Test
    void theSystemPromptHoldsTheFormatReference() {
        String system = ProfileGenerationPrompt.system();

        assertTrue(system.startsWith("You write extraction profiles"), system);
        assertTrue(system.contains("# Extraction profile structure"), "the reference from the classpath");
        assertTrue(system.contains("depthOffset"));
    }

    @Test
    void theFirstMessageHoldsTheBaselineItsFeedbackTheShapesAndTheSamples() {
        String first = ProfileGenerationPrompt.first(context());

        assertTrue(first.startsWith("The documents: 3 training samples of one family."), first);
        assertTrue(first.contains("The current profile, generic:\n<<<\nname: generic\nstructure:\n  headings: []\n>>>"), first);
        assertTrue(first.contains("- brakes.pdf: score 0.412, outline agreement 0.800, 40 sections (12 numbered), "
                + "3 numbers out of sequence, 2 empty headings such as \"6 Click OK\", \"1 Select\"; the largest section "
                + "\"CHAPTER 3 BRAKES > 3-4 AIR DRYER\" holds 34% of the text"), first);
        assertTrue(first.contains("- N-N.: 2 titles, 180 paragraphs; e.g. \"3-1. INTRODUCTION.\" | \"3-2. AIR DRYER.\""), first);
        assertTrue(first.contains("[missed] PARAGRAPH brakes.pdf p.12 (N-N.): 3-1. INTRODUCTION. This chapter\n"
                + "[found] TITLE brakes.pdf p.11 (CHAPTER N): CHAPTER 3 BRAKES"), "one line per sample: " + first);
        assertTrue(first.endsWith("Write the structure of the profile."));
    }

    @Test
    void aRepairRepeatsTheFirstMessageWithTheAnswerAndItsProblems() {
        String repair = ProfileGenerationPrompt.repair(context(), "name: 'llm-x-g1'\n",
                List.of("structure.headings[2].pattern: needs a (?<rest>...) group when runIn is true"));

        assertTrue(repair.startsWith(ProfileGenerationPrompt.first(context())));
        assertTrue(repair.contains("Your previous answer:\n<<<\nname: 'llm-x-g1'\n>>>"), repair);
        assertTrue(repair.contains("- structure.headings[2].pattern: needs a (?<rest>...) group when runIn is true"));
        assertTrue(repair.endsWith("Correct these problems and write the whole structure again."));
    }

    @Test
    void aRoundGivesTheScoresSoFarTheFeedbackAndWhatWasMissed() {
        String round = ProfileGenerationPrompt.round(context(), "name: 'llm-x-g1'\n",
                List.of(new Scored("current profile generic", 0.412), new Scored("round 1", 0.5)), List.of(feedback()),
                List.of());

        assertTrue(round.contains("- current profile generic: 0.412\n- round 1: 0.500"), round);
        assertTrue(round.contains("Sample lines it did not make headings (some are body text and should stay so):\n(none)"));
        assertTrue(round.endsWith("Write the whole structure again."));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return (Map<String, Object>) o;
    }

    @Test
    void theSchemaListsTheAnswersFieldsInOrderWithTheirValues() {
        JsonSchema schema = ProfileGenerationPrompt.schema();

        Map<String, Object> properties = map(schema.schema().get("properties"));
        assertEquals(List.of("description", "headings", "bodyTitles", "unnumberedTitles", "prefixSequence", "pageLabels"),
                List.copyOf(properties.keySet()));
        assertEquals(List.copyOf(properties.keySet()), schema.schema().get("required"));
        Map<String, Object> rule = map(map(properties.get("headings")).get("items"));
        assertEquals(List.of("name", "why", "kind", "in", "pattern", "depth", "depthOffset", "runIn", "heading", "numberMap"),
                List.copyOf(map(rule.get("properties")).keySet()));
        assertEquals(List.of("CHAPTER", "APPENDIX", "SECTION", "NUMBERED", "TITLED"),
                map(map(rule.get("properties")).get("kind")).get("enum"));
        assertEquals(List.of("HEADING", "BODY"), map(properties.get("unnumberedTitles")).get("enum"));
        assertEquals(1, map(map(rule.get("properties")).get("depth")).get("minimum"));
        assertEquals(0, map(map(rule.get("properties")).get("depthOffset")).get("minimum"));
    }

    @Test
    void theVersionIsAStableFingerprint() {
        assertEquals(ProfileGenerationPrompt.version(), ProfileGenerationPrompt.version());
        assertTrue(ProfileGenerationPrompt.version().matches("[0-9a-f]{12}"));
    }
}
