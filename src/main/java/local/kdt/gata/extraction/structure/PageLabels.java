package local.kdt.gata.extraction.structure;

import local.kdt.gata.mineru.content.Block;
import local.kdt.gata.mineru.content.ContentList;

import java.util.Comparator;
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
 */
public final class PageLabels {

    private static final Pattern FACING_BLANK = Pattern.compile("^(\\S+)\\s*/\\s*\\(.*?blank\\s*\\)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAGE_WORD = Pattern.compile("^(?i:page)\\s+(\\S+)(?:\\s+of\\s+\\d+)?$");
    private static final Pattern CROSS_REFERENCE = Pattern.compile("^(?i:page)\\s+\\S+$");
    private static final Pattern LABEL = Pattern.compile("^(?:[A-Z]{1,3}-\\d{1,4}|\\d{1,2}-\\d{1,4}|\\d{1,4}|[ivxlcdm]{1,7})$");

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
}
