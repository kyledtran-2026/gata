package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.extraction.profile.OutlineAgreement.Measure;
import net.peaxy.gata.intake.extraction.structure.Section;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.structure.Unit;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The two top-level checks, on structures built by hand so each rule is seen on its own. */
class OutlineAgreementTest {

    // ---------------------------------------------------------------- page labels

    @Test
    void everyLabelledPageInItsChapterAgrees() {
        StructuredDocument doc = doc(Map.of(0, "6-1", 1, "6-2", 2, "7-1", 3, "7-2"),
                chapter("6", 0, 1), chapter("7", 2, 3));

        assertThat(OutlineAgreement.of(doc).pageLabels()).isEqualTo(new Measure(4, 4));
    }

    @Test
    void aPageLeftInTheWrongChapterDisagrees() {
        // Chapter 7's heading was missed, so its first page stays in chapter 6.
        StructuredDocument doc = doc(Map.of(0, "6-1", 1, "6-2", 2, "7-1", 3, "7-2"),
                chapter("6", 0, 1, 2), chapter("7", 3));

        assertThat(OutlineAgreement.of(doc).pageLabels()).isEqualTo(new Measure(4, 3));
    }

    @Test
    void aPageInsideASubsectionCountsForItsChapter() {
        Section sub = section(SectionKind.NUMBERED, "6-4", "General", 2, units(1, 2));
        StructuredDocument doc = doc(Map.of(0, "6-1", 1, "6-2", 2, "6-3"),
                section(SectionKind.CHAPTER, "6", "CHAPTER 6 MAINTENANCE", 1, units(0), sub));

        assertThat(OutlineAgreement.of(doc).pageLabels()).isEqualTo(new Measure(3, 3));
    }

    @Test
    void anAppendixIsKnownByItsTitleAndFoldoutLabelsAreNotChapterPages() {
        Section appendix = section(SectionKind.APPENDIX, null, "APPENDIX B WIRING DIAGRAMS", 1, units(0, 1, 2, 3));
        StructuredDocument doc = doc(Map.of(0, "B-1", 1, "B-2", 2, "B-3", 3, "FP-3"), appendix);

        assertThat(OutlineAgreement.of(doc).pageLabels()).isEqualTo(new Measure(3, 3));
    }

    @Test
    void aDocumentWithoutChapterPageLabelsHasNoPageLabelMeasure() {
        StructuredDocument doc = doc(Map.of(0, "1", 1, "2", 2, "3"), chapter("6", 0, 1, 2));

        assertThat(OutlineAgreement.of(doc).pageLabels()).isNull();
    }

    // ---------------------------------------------------------------- contents

    @Test
    void contentsEntriesAreFoundOrMissedByNumber() {
        Section contents = navigation(0, "CHAPTER 6 MAINTENANCE ........ 6-1", "6-4 General ...... 6-3",
                "6-4.3 PME Installation ..... 6-12", "Figure 6-1. Hinge ..... 6-2");
        Section sub = section(SectionKind.NUMBERED, "6-4", "General", 2, units(2)); // 6-4.3 was not found
        StructuredDocument doc = doc(Map.of(),
                contents, section(SectionKind.CHAPTER, "6", "CHAPTER 6 MAINTENANCE", 1, units(1), sub));

        assertThat(OutlineAgreement.of(doc).contents()).isEqualTo(new Measure(3, 2));
    }

    @Test
    void aKeywordEntryIsFoundOnlyAtTheTopLevel() {
        Section contents = navigation(0, "CHAPTER 6", "CHAPTER 7", "CHAPTER 8");
        Section nestedSeven = section(SectionKind.NUMBERED, "7", "Seven", 2, units(2)); // chapter 7 built too deep
        StructuredDocument doc = doc(Map.of(), contents,
                section(SectionKind.CHAPTER, "6", "CHAPTER 6", 1, units(1), nestedSeven),
                section(SectionKind.CHAPTER, "8", "CHAPTER 8", 1, units(3)));

        assertThat(OutlineAgreement.of(doc).contents()).isEqualTo(new Measure(3, 2));
    }

    @Test
    void aRepeatedEntryCountsOnceAndAShortContentsHasNoMeasure() {
        Section contents = navigation(0, "6-1 Scope", "6-1 Scope", "6-2 Safety");
        StructuredDocument doc = doc(Map.of(), contents, chapter("6", 1));

        assertThat(OutlineAgreement.of(doc).contents()).isNull();
    }

    @Test
    void contentsLinesYieldTheirNumber() {
        assertThat(OutlineAgreement.parse("6-4.3 PME Installation ...... 6-12")).containsExactly("6-4.3");
        assertThat(OutlineAgreement.parse("4.2. Tools")).containsExactly("4.2");
        assertThat(OutlineAgreement.parse("APPENDIX k Wiring")).containsExactly("K (top)");
        assertThat(OutlineAgreement.parse("SECTION II REPAIR")).containsExactly("II (top)");
        assertThat(OutlineAgreement.parse("Figure 6-1. Hinge")).isEmpty();
        assertThat(OutlineAgreement.parse("1990 Edition")).isEmpty();
    }

    // ---------------------------------------------------------------- overall

    @Test
    void overallIsTheMeanOfTheMeasuresPresent() {
        assertThat(new OutlineAgreement(new Measure(4, 4), new Measure(4, 2)).overall()).isEqualTo(0.75);
        assertThat(new OutlineAgreement(null, new Measure(4, 2)).overall()).isEqualTo(0.5);
        assertThat(OutlineAgreement.NONE.overall()).isNull();
    }

    @Test
    void sectionsAreKnownByTheirNumber() {
        assertThat(OutlineAgreement.numberOf(section(SectionKind.NUMBERED, "6-4.1.", "General", 3, List.of())))
                .isEqualTo("6-4.1");
        assertThat(OutlineAgreement.numberOf(section(SectionKind.CHAPTER, null, "Chapter 12 Lubrication", 1, List.of())))
                .isEqualTo("12");
        assertThat(OutlineAgreement.numberOf(section(SectionKind.TITLED, null, "Safety Summary", 1, List.of()))).isNull();
    }

    // ---------------------------------------------------------------- helpers

    private static StructuredDocument doc(Map<Integer, String> labels, Section... top) {
        Section root = new Section(SectionKind.ROOT, null, "", 0, false, List.of(), List.of(top));
        return new StructuredDocument("Manual", null, "test", root, labels, List.of());
    }

    private static Section chapter(String number, int... pages) {
        return section(SectionKind.CHAPTER, number, "CHAPTER " + number, 1, units(pages));
    }

    private static Section section(SectionKind kind, @Nullable String number, String title, int depth, List<Unit> units,
                                   Section... children) {
        return new Section(kind, number, title, depth, false, units, List.of(children));
    }

    private static Section navigation(int page, String... entries) {
        Unit nav = new Unit.Navigation(List.of(entries), ref(page));
        return section(SectionKind.NAVIGATION, null, "CONTENTS", 1, List.of(nav));
    }

    private static List<Unit> units(int... pages) {
        List<Unit> out = new ArrayList<>();
        for (int page : pages) {
            out.add(new Unit.Prose("Text on page " + page + ".", List.of(ref(page))));
        }
        return out;
    }

    private static ElementRef ref(int page) {
        return new ElementRef(page, page * 10, BBox.NONE);
    }
}
