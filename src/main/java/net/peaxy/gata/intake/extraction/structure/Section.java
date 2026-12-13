package net.peaxy.gata.intake.extraction.structure;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * A node of the section tree.
 *
 * @param kind      what opened the section
 * @param number    the printed number ("6-4.1", "II", "B"), if any
 * @param title     heading text without the number
 * @param depth     0 for the root, 1 for chapters and appendices, deeper below
 * @param synthetic opened from a change of page label because MinerU did not recognize the heading
 * @param units     content before the first child section
 * @param children  subsections in document order
 */
public record Section(SectionKind kind, @Nullable String number, String title, int depth, boolean synthetic,
                      List<Unit> units, List<Section> children) {

    public Section {
        units = List.copyOf(units);
        children = List.copyOf(children);
    }

    /**
     * The heading as a reader would quote it: "6-4.1 General Information", "SECTION II REPAIR".
     * Chapter, appendix, and section titles already include their label.
     */
    public String heading() {
        return switch (kind) {
            case NUMBERED -> title.isEmpty() ? number : number + " " + title;
            default -> title;
        };
    }
}
