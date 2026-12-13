package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.embedding.token.EstimatingTokenCounter;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TextSplitterTest {

    static final EstimatingTokenCounter TOKENS = EstimatingTokenCounter.INSTANCE;

    @Test
    void shortTextIsOnePart() {
        assertEquals(List.of("Short text."), TextSplitter.split("  Short text. ", 50, 0, TOKENS));
    }

    @Test
    void listSplitsBetweenItems() {
        String list = String.join("\n", "- item one is here", "- item two is here", "- item three is here", "- item four is here");
        List<String> parts = TextSplitter.split(list, 16, 0, TOKENS);
        assertTrue(parts.size() > 1);
        parts.forEach(p -> assertTrue(p.lines().allMatch(l -> l.startsWith("- ")), "whole items only: " + p));
        assertEquals(list, String.join("\n", parts));
    }

    @Test
    void everyPartFitsEvenWithoutSpaces() {
        String blob = "A".repeat(500);
        List<String> parts = TextSplitter.split(blob, 20, 0, TOKENS);
        parts.forEach(p -> assertTrue(TOKENS.count(p) <= 20));
        assertEquals(blob, String.join("", parts));
    }

    @Test
    void overlapRepeatsWholeSentences() {
        String text = Docs.sentences("S", 12);
        List<String> parts = TextSplitter.split(text, 60, 30, TOKENS);
        for (int i = 1; i < parts.size(); i++) {
            String prev = parts.get(i - 1);
            String lastSentence = prev.substring(prev.lastIndexOf("S "));
            assertTrue(parts.get(i).startsWith(lastSentence), "part " + i + " repeats: " + lastSentence);
            assertTrue(TOKENS.count(parts.get(i)) <= 60);
        }
    }
}
