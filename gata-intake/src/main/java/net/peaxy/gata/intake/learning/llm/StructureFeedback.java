package net.peaxy.gata.intake.learning.llm;

import net.peaxy.gata.intake.extraction.profile.ProfileEvaluation;
import net.peaxy.gata.intake.extraction.profile.ProfileScore;
import net.peaxy.gata.intake.extraction.structure.Diagnostic;
import net.peaxy.gata.intake.extraction.structure.MarkdownRenderer;
import net.peaxy.gata.intake.extraction.structure.Section;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.structure.Unit;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * What one document built with a profile shows about the profile, for the model: how many
 * sections and how many numbered, numbers out of sequence, headings with nothing under them (text
 * taken for a heading), and the largest section (headings missed around it). And which heading
 * candidates the structure made headings, so the sample can mark the ones still missed.
 *
 * <p>A candidate is found when its text starts with a section's heading, both compared on letters
 * and digits only: a run-in heading "6-1. INTRODUCTION. This chapter ..." is the section "6-1
 * INTRODUCTION" whatever its punctuation. A heading of fewer than {@link #MIN_KEY} letters and
 * digits ("a", "12") must match the whole candidate, or every candidate starting with that letter
 * would count as found.
 *
 * @param score           the document's score under the profile
 * @param agreement       its outline agreement; null when it has neither measure
 * @param outOfSequence   numbers that did not fit the open chapter
 * @param emptyHeadings   examples of headings with nothing under them, at most {@link #EXAMPLES}
 * @param largestShare    share of the text in the largest section
 * @param largestHeading  that section's heading; null when the largest is the document root
 */
public record StructureFeedback(UUID documentId, String filename, double score, @Nullable Double agreement,
                                int sections, int numberedSections, int outOfSequence, int emptySections,
                                List<String> emptyHeadings, double largestShare, @Nullable String largestHeading,
                                Set<String> headingKeys) {

    static final int EXAMPLES = 5;
    static final int MIN_KEY = 3;

    public StructureFeedback {
        emptyHeadings = List.copyOf(emptyHeadings);
        headingKeys = Set.copyOf(headingKeys);
    }

    public static StructureFeedback of(UUID documentId, String filename, ProfileEvaluation evaluation) {
        StructuredDocument doc = evaluation.document();
        ProfileScore score = evaluation.score();
        List<String> empty = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        long largest = -1;
        String largestHeading = null;
        for (StructuredDocument.SectionPath path : doc.sections()) {
            Section s = path.section();
            long chars = s.units().stream().mapToLong(u -> chars(doc, u)).sum();
            if (chars > largest) {
                largest = chars;
                largestHeading = s.kind() == SectionKind.ROOT ? null : path.breadcrumb();
            }
            if (s.kind() == SectionKind.ROOT) {
                continue;
            }
            keys.add(key(s.heading()));
            if (s.units().isEmpty() && s.children().isEmpty() && empty.size() < EXAMPLES) {
                empty.add(s.heading());
            }
        }
        int outOfSequence = (int) doc.diagnostics().stream()
                .filter(d -> d.code() == Diagnostic.Code.NUMBERING_OUT_OF_SEQUENCE)
                .count();
        return new StructureFeedback(documentId, filename, score.score(), evaluation.agreement().overall(),
                score.sections(), score.numberedSections(), outOfSequence, score.emptySections(), empty,
                score.largestShare(), largestHeading, keys);
    }

    /** Whether the structure made this candidate text a heading. */
    public boolean found(String candidate) {
        String text = key(candidate);
        if (headingKeys.contains(text)) {
            return true;
        }
        for (int end = MIN_KEY; end < text.length(); end++) {
            if (headingKeys.contains(text.substring(0, end))) {
                return true;
            }
        }
        return false;
    }

    /** Letters and digits only, lower case. */
    static String key(String text) {
        StringBuilder b = new StringBuilder(text.length());
        text.codePoints().filter(Character::isLetterOrDigit).forEach(b::appendCodePoint);
        return b.toString().toLowerCase(Locale.ROOT);
    }

    /** As ProfileScore counts text: contents pages and decorative images do not count. */
    private static long chars(StructuredDocument doc, Unit unit) {
        return unit instanceof Unit.Navigation ? 0 : MarkdownRenderer.render(doc, unit).length();
    }
}
