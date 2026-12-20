package net.peaxy.gata.intake.learning.induction;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfile;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.RichText;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class HeadingCandidatesTest {

    private static final UUID DOC = UUID.nameUUIDFromBytes("doc".getBytes());

    @Test
    void titlesAlwaysAndParagraphsOnlyWhenNumbered() {
        ContentList list = new ContentList(List.of(
                new ContentList.Page(0, List.of(
                        new Block.Title(new ElementRef(0, 0, BBox.NONE), RichText.of("CHAPTER 6 MAINTENANCE"), 1),
                        new Block.Paragraph(new ElementRef(0, 1, BBox.NONE), RichText.of("6-1. INTRODUCTION. This chapter covers...")),
                        new Block.Paragraph(new ElementRef(0, 2, BBox.NONE), RichText.of("The pump is mounted on the frame.")),
                        new Block.Title(new ElementRef(0, 3, BBox.NONE), RichText.of("General Information"), 1))),
                new ContentList.Page(1, List.of(
                        new Block.Paragraph(new ElementRef(1, 4, BBox.NONE), RichText.of("1990 was the year the design changed.")),
                        new Block.Paragraph(new ElementRef(1, 5, BBox.NONE), RichText.of("(a) Remove the cover."))))));

        List<HeadingCandidate> c = HeadingCandidates.of(DOC, list);

        assertEquals(List.of("CHAPTER 6 MAINTENANCE", "6-1. INTRODUCTION. This chapter covers...", "General Information",
                "(a) Remove the cover."), c.stream().map(HeadingCandidate::text).toList());
        assertEquals(List.of(ExtractionProfile.Source.TITLE, ExtractionProfile.Source.PARAGRAPH,
                ExtractionProfile.Source.TITLE, ExtractionProfile.Source.PARAGRAPH),
                c.stream().map(HeadingCandidate::source).toList());
        assertNull(c.get(2).shape(), "an unnumbered title is a candidate without a shape");
        assertEquals(1, c.get(3).pageIdx());
    }

    @Test
    void longBlocksAreCut() {
        String text = "6-4.1 General. " + "x".repeat(500);
        ContentList list = new ContentList(List.of(new ContentList.Page(0, List.of(
                new Block.Paragraph(new ElementRef(0, 0, BBox.NONE), RichText.of(text))))));

        assertEquals(HeadingCandidates.MAX_CHARS, HeadingCandidates.of(DOC, list).getFirst().text().length());
    }
}
