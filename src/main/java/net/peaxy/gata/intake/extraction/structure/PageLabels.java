package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.ContentList;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Printed page labels ("6-11", "FP-3", "iv", "57"), which is what a reader cites and searches for;
 * MinerU's {@code page_idx} is only the position in the PDF.
 *
 * <p>When a page has several page-number blocks (a vendor manual bound into an appendix prints its
 * own "Page 57 of 106" above the manual's "N-58"), the lowest one on the page is used: the binding
 * manual's number is printed last, at the bottom margin. Pages without a page-number block fall
 * back to a footer that looks like a label. "Page 2-302" without "of n" is skipped: it is the
 * page column of a list of warnings, which MinerU sometimes files as a page number.
 *
 * <p>Chapter-page labels that break a steady sequence are then corrected from their neighbours,
 * and short unlabelled gaps inside a chapter are numbered ({@link #repairSequence}).
 */
public final class PageLabels {

    private static final Pattern FACING_BLANK = Pattern.compile("^(\\S+)\\s*/\\s*\\(.*?blank\\s*\\)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAGE_WORD = Pattern.compile("^(?i:page)\\s+(\\S+)(?:\\s+of\\s+\\d+)?$");
    private static final Pattern CROSS_REFERENCE = Pattern.compile("^(?i:page)\\s+\\S+$");
    private static final Pattern LABEL = Pattern.compile("^(?:[A-Z]{1,3}-\\d{1,4}|\\d{1,2}-\\d{1,4}|\\d{1,4}|[ivxlcdm]{1,7})$");
    private static final Pattern CHAPTER_PAGE = Pattern.compile("^([A-Z]{1,3}|\\d{1,2})-(\\d{1,4})$");

    /** Pages on each side a label is checked against. */
    static final int REPAIR_WINDOW = 6;
    /** Neighbours that must agree on the sequence before a label is corrected. */
    static final int REPAIR_MIN_AGREEING = 3;
    /** Longest run of unlabelled pages that is numbered from the labels around it. */
    static final int MAX_FILLED_GAP = 2;

    private PageLabels() {
    }

    /** Label per page index; pages without a recognizable label are absent. */
    public static Map<Integer, String> extract(ContentList list) {
        Map<Integer, String> labels = new TreeMap<>();
        for (ContentList.Page page : list.pages()) {
            Optional<String> label = page.blocks().stream()
                    .filter(b -> b instanceof Block.PageFurniture f && f.kind() == Block.FurnitureKind.PAGE_NUMBER)
                    .map(b -> (Block.PageFurniture) b)
                    .sorted(Comparator.comparingInt((Block.PageFurniture f) -> f.ref().bbox().y0()).reversed())
                    .map(f -> f.text().plain().strip())
                    .filter(raw -> !CROSS_REFERENCE.matcher(raw).matches())
                    .map(PageLabels::normalize)
                    .filter(l -> !l.isEmpty())
                    .findFirst();
            if (label.isEmpty()) {
                label = page.blocks().stream()
                        .filter(b -> b instanceof Block.PageFurniture f && f.kind() == Block.FurnitureKind.FOOTER)
                        .map(b -> normalize(((Block.PageFurniture) b).text().plain()))
                        .filter(l -> LABEL.matcher(l).matches())
                        .findFirst();
            }
            label.ifPresent(l -> labels.put(page.pageIdx(), l));
        }
        repairSequence(labels);
        return labels;
    }

    /** "FP-3 / (FP-4 Blank)" becomes "FP-3", "Page 57 of 106" becomes "57". */
    static String normalize(String raw) {
        String s = raw.strip();
        Matcher blank = FACING_BLANK.matcher(s);
        if (blank.matches()) {
            s = blank.group(1);
        }
        Matcher page = PAGE_WORD.matcher(s);
        if (page.matches()) {
            s = page.group(1);
        }
        return s.length() > 20 ? "" : s;
    }

    /**
     * Corrects chapter-page labels ("1-214") that break an otherwise steady sequence. OCR of a page
     * number printed sideways on a landscape page drops digits, so pages 1-208 to 1-216 can come back
     * as "1-20", "1-20", "1-21", "1-21", "1-21", "1-21", "1-214", "1-21", "1-216".
     *
     * <p>Within a chapter the page number minus the PDF page index is constant, so each label is
     * checked against the pages around it ({@value #REPAIR_WINDOW} on each side, same chapter
     * prefix). It is replaced only when at least {@value #REPAIR_MIN_AGREEING} of them agree on one
     * offset, and pages with that offset sit on both sides. That leaves alone a real step in the
     * numbering, such as a blank facing page that is not in the PDF: the pages after the step agree
     * with each other, not with the pages before, so the step has the agreeing offset on one side
     * only.
     *
     * <p>A page with no label at all (MinerU found no page number on a landscape page) gets one only
     * when it sits in a gap of at most {@value #MAX_FILLED_GAP} pages whose labelled ends belong to
     * the same chapter and count exactly across the gap ("2-249", none, "2-251").
     */
    static void repairSequence(Map<Integer, String> labels) {
        Map<Integer, ChapterPage> parsed = new TreeMap<>();
        labels.forEach((idx, label) -> {
            Matcher m = CHAPTER_PAGE.matcher(label);
            if (m.matches()) {
                parsed.put(idx, new ChapterPage(m.group(1), Integer.parseInt(m.group(2)) - idx));
            }
        });
        Map<Integer, String> fixed = new TreeMap<>(); // applied after the pass, so a fix never votes
        parsed.forEach((idx, page) -> {
            Map<Integer, Integer> counts = new HashMap<>();
            for (int i = idx - REPAIR_WINDOW; i <= idx + REPAIR_WINDOW; i++) {
                ChapterPage other = parsed.get(i);
                if (i != idx && other != null && other.prefix().equals(page.prefix())) {
                    counts.merge(other.offset(), 1, Integer::sum);
                }
            }
            counts.entrySet().stream()
                    .max(Map.Entry.comparingByValue())
                    .filter(best -> best.getValue() >= REPAIR_MIN_AGREEING && best.getKey() != page.offset())
                    .filter(best -> hasOffset(parsed, page.prefix(), best.getKey(), idx - REPAIR_WINDOW, idx - 1)
                            && hasOffset(parsed, page.prefix(), best.getKey(), idx + 1, idx + REPAIR_WINDOW))
                    .ifPresent(best -> fixed.put(idx, page.prefix() + "-" + (idx + best.getKey())));
        });
        labels.putAll(fixed);
        fillGaps(labels);
    }

    private static void fillGaps(Map<Integer, String> labels) {
        Map<Integer, String> filled = new TreeMap<>();
        Integer previousIdx = null;
        for (Map.Entry<Integer, String> e : labels.entrySet()) {
            int idx = e.getKey();
            if (previousIdx != null && idx - previousIdx > 1 && idx - previousIdx - 1 <= MAX_FILLED_GAP) {
                Matcher a = CHAPTER_PAGE.matcher(labels.get(previousIdx));
                Matcher b = CHAPTER_PAGE.matcher(e.getValue());
                if (a.matches() && b.matches() && a.group(1).equals(b.group(1))
                        && Integer.parseInt(b.group(2)) - Integer.parseInt(a.group(2)) == idx - previousIdx) {
                    for (int gap = previousIdx + 1; gap < idx; gap++) {
                        filled.put(gap, a.group(1) + "-" + (Integer.parseInt(a.group(2)) + gap - previousIdx));
                    }
                }
            }
            previousIdx = idx;
        }
        labels.putAll(filled);
    }

    private static boolean hasOffset(Map<Integer, ChapterPage> parsed, String prefix, int offset, int from, int to) {
        for (int i = from; i <= to; i++) {
            ChapterPage p = parsed.get(i);
            if (p != null && p.prefix().equals(prefix) && p.offset() == offset) {
                return true;
            }
        }
        return false;
    }

    /** @param offset page number minus PDF page index; constant within a chapter */
    private record ChapterPage(String prefix, int offset) {
    }
}
