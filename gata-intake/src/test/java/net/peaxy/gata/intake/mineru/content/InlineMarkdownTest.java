package net.peaxy.gata.intake.mineru.content;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Inline Markdown exactly as MinerU 4.4.5 writes it in structured_content.json. */
class InlineMarkdownTest {

    @Test
    void escapedCharactersAreLiteralAndEmphasisIsDropped() {
        // A Word paragraph with a bold run and literal * _ ` ~ $ characters.
        RichText t = InlineMarkdown.parse(
                "Use **MIL-PRF-83282** fluid at \\$4.50/qt, part\\_no 7A\\_205 & AT&T; 5 \\* 3 = 15 \\`code\\` \\~approx\\~.");
        assertEquals("Use MIL-PRF-83282 fluid at $4.50/qt, part_no 7A_205 & AT&T; 5 * 3 = 15 `code` ~approx~.", t.plain());
    }

    @Test
    void aBoldWordHeadingLosesItsMarkers() {
        assertEquals("HP-200 Hydraulic Pump", InlineMarkdown.parse("**HP-200 Hydraulic Pump**").plain());
        assertEquals("Torque *values* & limits", InlineMarkdown.parse("**Torque \\*values\\* & limits**").plain());
    }

    @Test
    void anEscapedLeadingMarkerIsText() {
        assertEquals("- leading dash is text, not a list", InlineMarkdown.parse("\\- leading dash is text, not a list").plain());
        assertEquals("# not a heading", InlineMarkdown.parse("\\# not a heading").plain());
    }

    @Test
    void inlineFormulasAreKeptApart() {
        RichText t = InlineMarkdown.parse("Torque of $35 \\mathrm{lb\\text{-}in}$ max");
        assertEquals(List.of(new Span.Text("Torque of "), new Span.InlineMath("35 \\mathrm{lb\\text{-}in}"),
                new Span.Text(" max")), t.spans());
        assertEquals("Torque of $35 \\mathrm{lb\\text{-}in}$ max", t.markdown());
        // An unpaired dollar sign is text.
        assertEquals("costs $5", InlineMarkdown.parse("costs $5").plain());
    }

    @Test
    void linksKeepTheirTextAndInlineImagesAreDropped() {
        RichText t = InlineMarkdown.parse(
                "See [TM 1-1520 \\[rev\\] (C)](https://example.com/tm?x=1) and *italic* text ![logo](images/l.png)here.");
        assertEquals("See TM 1-1520 [rev] (C) and italic text here.", t.plain());
    }

    @Test
    void inlineCodeIsKeptLiterally() {
        assertEquals("run ls -l *.pdf now", InlineMarkdown.parse("run `ls -l *.pdf` now").plain());
    }

    @Test
    void aProtectedEntityIsRestored() {
        assertEquals("write &nbsp; for a space", InlineMarkdown.parse("write &amp;nbsp; for a space").plain());
        assertEquals("Pump & motor", InlineMarkdown.parse("Pump & motor").plain());
    }

    @Test
    void emptyIsEmpty() {
        assertEquals(RichText.EMPTY, InlineMarkdown.parse(""));
        assertEquals(RichText.EMPTY, InlineMarkdown.parse("**"));
    }
}
