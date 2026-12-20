package net.peaxy.gata.intake.learning.induction;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfile;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Heading candidates of small made-up document families, written as "T text" (title) or "P text" (paragraph). */
final class InductionFixtures {

    static final UUID DOC = UUID.nameUUIDFromBytes("doc".getBytes());

    private InductionFixtures() {
    }

    static List<HeadingCandidate> candidates(String... lines) {
        List<HeadingCandidate> out = new ArrayList<>();
        for (String line : lines) {
            ExtractionProfile.Source source = line.startsWith("P ") ? ExtractionProfile.Source.PARAGRAPH
                    : ExtractionProfile.Source.TITLE;
            String text = line.substring(2);
            out.add(new HeadingCandidate(DOC, text, source, out.size(), HeadingShape.of(text)));
        }
        return out;
    }

    /** A military-style manual: chapters, Roman sections, chapter-dash paragraphs, a lettered appendix. */
    static List<HeadingCandidate> chapterDashManual() {
        return candidates(
                "T CHAPTER 1 INTRODUCTION", "T SECTION I GENERAL", "P 1-1. SCOPE. This manual covers the pump.",
                "P 1-2. PURPOSE. It describes operation.", "P 1-2.1 Detail. Read the warnings first.",
                "P 1-3. SAFETY. Wear gloves.", "T WARNING", "T SECTION II DESCRIPTION", "T General Information",
                "T CHAPTER 2 OPERATION", "P 2-1. CONTROLS. The panel has six switches.",
                "P 2-2. INDICATORS. Lamps show the state.", "T APPENDIX A PARTS", "P A-1. LIST. Parts by figure.",
                "P A-2. INDEX. Parts by number.", "T Figure index", "T NOTE");
    }

    /** A commercial manual numbered 1, 2.1, 2.2 in title blocks. */
    static List<HeadingCandidate> decimalManual() {
        return candidates("T 1 Scope", "T 2 Wiring", "T 2.1 Cables", "T 2.2 Plugs", "T 3 Testing", "T 3.1 Bench",
                "T General");
    }

    /** mil-std's chunking settings, as an existing profile's YAML would give them. */
    static Map<String, Object> chunking() {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("targetTokens", 400);
        c.put("maxTokens", 800);
        c.put("overlapTokens", 0);
        c.put("exclude", List.of("NAVIGATION", "DECORATIVE_IMAGES"));
        c.put("tableInlineMaxRows", 30);
        return c;
    }
}
