package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.extraction.structure.MarkdownRenderer;
import net.peaxy.gata.intake.extraction.structure.Section;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.structure.Unit;

import java.util.List;

/**
 * How well a profile structured one document, from the result alone: no reference outline is
 * needed, so any profile can be scored against any sample.
 *
 * <p>A good structure puts the text into numbered sections of moderate size, and its headings
 * hold content. Each measure catches one way a wrong profile fails:
 *
 * <ul>
 * <li>{@code numberedShare}: share of the text inside a numbered section or below one. A profile
 *     that misses the document's numbering leaves the text under chapters or unnumbered titles.</li>
 * <li>{@code sequenceShare}: share of numbered headings that continue their previous sibling
 *     ("4.2" after "4.1"). Real numbering counts up; text that only looks numbered ("6 Click OK",
 *     "1 Click OK") jumps and repeats. It scales {@code numberedShare}, so false numbering earns
 *     nothing.</li>
 * <li>{@code largestShare}: share of the text in the largest single section. Missed headings
 *     leave one section holding much of the document.</li>
 * <li>{@code emptyShare}: share of headings with nothing under them. Text taken for headings
 *     ("6 Click OK") opens sections that hold nothing.</li>
 * <li>{@code issuesPer100Pages}: numbering that did not fit the open chapter.</li>
 * </ul>
 *
 * @param textChars characters of rendered content, so documents can be weighted by size
 */
public record ProfileScore(int sections, int numberedSections, int emptySections, long textChars,
                           double numberedShare, double sequenceShare, double largestShare, double emptyShare,
                           double issuesPer100Pages, double score) {

    static final double NUMBERED_WEIGHT = 0.5;
    static final double LARGEST_WEIGHT = 0.25;
    static final double EMPTY_WEIGHT = 0.25;
    static final double ISSUE_PENALTY_PER_100_PAGES = 0.02;
    static final double MAX_ISSUE_PENALTY = 0.2;

    public static ProfileScore of(StructuredDocument doc, int pageCount, long numberingIssues) {
        List<StructuredDocument.SectionPath> paths = doc.sections();
        long total = 0;
        long numbered = 0;
        long largest = 0;
        int sections = 0;
        int numberedSections = 0;
        int empty = 0;
        for (StructuredDocument.SectionPath path : paths) {
            Section s = path.section();
            long chars = s.units().stream().mapToLong(u -> chars(doc, u)).sum();
            total += chars;
            largest = Math.max(largest, chars);
            boolean underNumber = s.kind() == SectionKind.NUMBERED
                    || path.ancestors().stream().anyMatch(a -> a.kind() == SectionKind.NUMBERED);
            if (underNumber) {
                numbered += chars;
            }
            if (s.kind() != SectionKind.ROOT) {
                sections++;
                numberedSections += s.kind() == SectionKind.NUMBERED ? 1 : 0;
                empty += s.units().isEmpty() && s.children().isEmpty() ? 1 : 0;
            }
        }
        double numberedShare = total == 0 ? 0 : (double) numbered / total;
        double largestShare = total == 0 ? 1 : (double) largest / total;
        double emptyShare = sections == 0 ? 0 : (double) empty / sections;
        double issues = pageCount == 0 ? 0 : numberingIssues * 100.0 / pageCount;
        double sequenceShare = sequenceShare(paths);
        double score = NUMBERED_WEIGHT * numberedShare * sequenceShare
                + LARGEST_WEIGHT * (1 - largestShare)
                + EMPTY_WEIGHT * (1 - emptyShare)
                - Math.min(MAX_ISSUE_PENALTY, issues * ISSUE_PENALTY_PER_100_PAGES);
        return new ProfileScore(sections, numberedSections, empty, total, numberedShare, sequenceShare, largestShare,
                emptyShare, issues, Math.max(0, score));
    }

    /** Share of consecutive numbered siblings whose numbers continue each other; 0 without pairs. */
    private static double sequenceShare(List<StructuredDocument.SectionPath> paths) {
        int pairs = 0;
        int continued = 0;
        for (StructuredDocument.SectionPath path : paths) {
            int[] previous = null;
            for (Section child : path.section().children()) {
                if (child.kind() != SectionKind.NUMBERED || child.number() == null) {
                    continue;
                }
                int[] parts = parts(child.number());
                if (previous != null && parts != null) {
                    pairs++;
                    continued += follows(previous, parts) ? 1 : 0;
                }
                previous = parts;
            }
        }
        return pairs == 0 ? 0 : (double) continued / pairs;
    }

    /** "6-4.2" becomes [6, 4, 2]; letter prefixes become their letter value; null if not numeric. */
    private static int @org.jspecify.annotations.Nullable [] parts(String number) {
        String[] tokens = number.split("[-.]");
        int[] out = new int[tokens.length];
        for (int i = 0; i < tokens.length; i++) {
            String t = tokens[i];
            if (t.matches("\\d{1,6}")) {
                out[i] = Integer.parseInt(t);
            } else if (t.matches("[A-Z]{1,2}")) {
                out[i] = -t.hashCode(); // a stable value, only compared for equality
            } else {
                return null;
            }
        }
        return out;
    }

    /** Same length and prefix, last part one higher: "4.2" follows "4.1", "5-5.57" follows "5-5.56". */
    private static boolean follows(int[] previous, int[] next) {
        if (previous.length != next.length) {
            return false;
        }
        for (int i = 0; i < next.length - 1; i++) {
            if (previous[i] != next[i]) {
                return false;
            }
        }
        return next[next.length - 1] == previous[previous.length - 1] + 1;
    }

    /** Contents pages repeat headings and decorative images say nothing, so they do not count. */
    private static long chars(StructuredDocument doc, Unit unit) {
        return unit instanceof Unit.Navigation ? 0 : MarkdownRenderer.render(doc, unit).length();
    }
}
