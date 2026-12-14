package net.peaxy.gata.intake.source;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GlobsTest {

    private static Predicate<String> select(List<String> include, List<String> exclude) {
        return Globs.selector(include, exclude, "test");
    }

    @Test
    void noIncludeSelectsEverything() {
        Predicate<String> all = select(List.of(), List.of());
        assertTrue(all.test("a.pdf"));
        assertTrue(all.test("deep/er/b.docx"));
    }

    @Test
    void singleStarStaysInOneSegmentDoubleStarCrossesThem() {
        Predicate<String> top = select(List.of("*.pdf"), List.of());
        assertTrue(top.test("a.pdf"));
        assertFalse(top.test("vol1/a.pdf"));

        Predicate<String> any = select(List.of("**.pdf"), List.of());
        assertTrue(any.test("a.pdf"));
        assertTrue(any.test("vol1/sub/a.pdf"));
        assertFalse(any.test("a.pdfx"));
    }

    @Test
    void doubleStarSlashMatchesZeroOrMoreSegments() {
        Predicate<String> p = select(List.of("**/index.html"), List.of());
        assertTrue(p.test("index.html"));
        assertTrue(p.test("site/docs/index.html"));
        assertFalse(p.test("site/docs/myindex.html"));
    }

    @Test
    void excludeWinsAndSpecialCharactersAreLiteral() {
        Predicate<String> p = select(List.of("**"), List.of("drafts/**", "?.tmp"));
        assertTrue(p.test("final/a.pdf"));
        assertFalse(p.test("drafts/a.pdf"));
        assertFalse(p.test("x.tmp"));
        assertTrue(p.test("xy.tmp"));

        Predicate<String> literal = select(List.of("Manual (Rev B)+[1].pdf"), List.of());
        assertTrue(literal.test("Manual (Rev B)+[1].pdf"));
        assertFalse(literal.test("Manual Rev B 1.pdf"));
        // Characters a Windows Path rejects are fine in a key.
        assertTrue(select(List.of("**.pdf"), List.of()).test("a:b?c.pdf"));
    }

    @Test
    void anEmptyPatternIsAMisconfiguration() {
        assertThrows(SourceException.Misconfigured.class, () -> select(List.of(" "), List.of()));
    }
}
