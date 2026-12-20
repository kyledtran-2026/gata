package net.peaxy.gata.intake.learning.llm;

import net.peaxy.gata.intake.learning.llm.ProfileAnswer.BodyTitle;
import net.peaxy.gata.intake.learning.llm.ProfileAnswer.NumberMapping;
import net.peaxy.gata.intake.learning.llm.ProfileAnswer.PageLabels;
import net.peaxy.gata.intake.learning.llm.ProfileAnswer.Rule;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Answers and settings shared by the chat-model generator's tests: Peterbilt Trucks service manuals. */
final class LlmFixtures {

    private LlmFixtures() {
    }

    /** generic's chunking, as a baseline's would be read from its YAML. */
    static Map<String, Object> chunking() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("targetTokens", 400);
        m.put("maxTokens", 800);
        m.put("overlapTokens", 0);
        m.put("exclude", List.of("NAVIGATION", "DECORATIVE_IMAGES"));
        m.put("tableInlineMaxRows", 30);
        return m;
    }

    /** A chapter rule, a run-in paragraph rule with a depth offset, body titles and page labels. */
    static ProfileAnswer full() {
        return new ProfileAnswer(" Peterbilt Trucks service manuals with chapter-paragraph numbering. ",
                List.of(
                        new Rule("chapter", "Chapters such as \"CHAPTER 3 BRAKES\".", "CHAPTER", List.of("TITLE"),
                                "^CHAPTER\\s+(?<number>\\d{1,2})\\b[\\s.:\\-–]*(?<title>.*)$", 1, null, false,
                                "CHAPTER {number} {title}", List.of()),
                        new Rule("appendix", "Appendices such as \"APPENDIX B WIRING\"; OCR reads O as 0.", "APPENDIX",
                                List.of("TITLE"), "^APPENDIX\\s+(?<number>[A-Z0-9])\\b[\\s.:\\-–]*(?<title>.*)$", 1, null,
                                false, "APPENDIX {number} {title}", List.of(new NumberMapping("0", "O"))),
                        new Rule("paragraph", "Run-in paragraphs such as \"3-4.1 Air dryer. Drain the ...\".", "NUMBERED",
                                List.of("TITLE", "PARAGRAPH"),
                                "^(?<number>\\d{1,2}-(?<parts>\\d{1,3}(?:\\.\\d{1,3}){0,6}))\\.?\\s+(?=[A-Z(\\[])(?<rest>.+)$",
                                null, 2, true, "", List.of())),
                List.of(new BodyTitle("Steps of the bound-in Bendix manual, \"6 Click OK\".", "^\\d{1,2}\\.?\\s+\\S")),
                "HEADING", true,
                new PageLabels("^(?<key>\\d{1,2}|[A-Z])-\\d{1,4}$", "CHAPTER {key}", "APPENDIX {key}"));
    }

    /** One decimal rule and nothing else. */
    static ProfileAnswer minimal() {
        return new ProfileAnswer("Peterbilt Trucks operator manuals.",
                List.of(new Rule("decimal", "Numbered titles such as \"2.3 Mirrors\".", "NUMBERED", List.of("TITLE"),
                        "^(?<number>(?<parts>\\d{1,2}(?:\\.\\d{1,3}){0,5}))\\.?\\s+(?=\\p{Lu})(?<title>.+)$", null, 0,
                        false, "  ", List.of())),
                List.of(), "BODY", false, null);
    }
}
