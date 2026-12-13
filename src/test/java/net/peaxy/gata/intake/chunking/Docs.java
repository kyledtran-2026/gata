package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.structure.AdmonitionKind;
import net.peaxy.gata.intake.extraction.structure.Section;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.structure.Unit;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.ElementRef;

import java.util.List;
import java.util.Map;

/** Builders for hand-made structured documents. Element indexes count up across a test. */
final class Docs {

    private int next;

    ElementRef ref(int page) {
        return new ElementRef(page, next++, BBox.NONE);
    }

    Unit.Prose prose(int page, String text) {
        return new Unit.Prose(text, List.of(ref(page)));
    }

    Unit.Admonition warning(int page, String text) {
        return new Unit.Admonition(AdmonitionKind.WARNING, text, List.of(ref(page)));
    }

    Unit.ListUnit list(int page, String... items) {
        return new Unit.ListUnit(List.of(items), false, ref(page));
    }

    static Section section(String number, String title, int depth, List<Unit> units, Section... children) {
        return new Section(SectionKind.NUMBERED, number, title, depth, false, units, List.of(children));
    }

    static Section chapter(String title, List<Unit> units, Section... children) {
        return new Section(SectionKind.CHAPTER, null, title, 1, false, units, List.of(children));
    }

    static StructuredDocument doc(List<Unit> rootUnits, Section... chapters) {
        Section root = new Section(SectionKind.ROOT, null, "", 0, false, rootUnits, List.of(chapters));
        return new StructuredDocument("Lift Manual", "TM-4410", "test", root, Map.of(4, "6-11"), List.of());
    }

    /** n sentences of about 60 characters each, numbered so tests can find them. */
    static String sentences(String prefix, int n) {
        StringBuilder out = new StringBuilder();
        for (int i = 1; i <= n; i++) {
            out.append(prefix).append(' ').append(i).append(" checks the hydraulic pump and the relief valve. ");
        }
        return out.toString().strip();
    }
}
