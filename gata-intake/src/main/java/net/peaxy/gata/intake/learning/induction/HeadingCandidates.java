package net.peaxy.gata.intake.learning.induction;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfile;
import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.ContentList;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The heading candidates of a document (claude/extraction-learning-plan.md, section 5, step 1):
 * every title block, and every paragraph whose start looks numbered, in document order.
 *
 * <p>Paragraphs are filtered because a run-in heading ("6-4.1 General. The following ...") is a
 * paragraph to MinerU, while most paragraphs are body text whose shapes would only drown the
 * numbering. A paragraph is kept when its shape has a number or a keyword.
 */
public final class HeadingCandidates {

    /** Enough of a block to read its number and title; the rest of a run-in paragraph is body text. */
    static final int MAX_CHARS = 120;

    /** A cheap first test before shaping a paragraph: a digit, a capital and a dash, an opening parenthesis, or a keyword. */
    private static final Pattern NUMBERED_START = Pattern.compile(
            "^(?:\\d|[A-Z]{1,2}-\\d|\\(|(?i:chapter|section|appendix|part|article)\\s)");

    private HeadingCandidates() {
    }

    public static List<HeadingCandidate> of(UUID documentId, ContentList list) {
        List<HeadingCandidate> out = new ArrayList<>();
        list.blocks().forEach(block -> {
            switch (block) {
                case Block.Title t -> add(out, documentId, t.text().plain(), ExtractionProfile.Source.TITLE,
                        t.ref().pageIdx(), false);
                case Block.Paragraph p -> add(out, documentId, p.text().plain(), ExtractionProfile.Source.PARAGRAPH,
                        p.ref().pageIdx(), true);
                default -> {
                    // Lists, tables, images and the rest never open a section.
                }
            }
        });
        return out;
    }

    private static void add(List<HeadingCandidate> out, UUID documentId, String plain, ExtractionProfile.Source source,
                            int pageIdx, boolean numberedOnly) {
        String text = plain.strip();
        if (text.isEmpty()) {
            return;
        }
        if (text.length() > MAX_CHARS) {
            text = text.substring(0, MAX_CHARS);
        }
        if (numberedOnly && !NUMBERED_START.matcher(text).find()) {
            return;
        }
        HeadingShape shape = HeadingShape.of(text);
        if (numberedOnly && shape == null) {
            return;
        }
        out.add(new HeadingCandidate(documentId, text, source, pageIdx, shape));
    }
}
