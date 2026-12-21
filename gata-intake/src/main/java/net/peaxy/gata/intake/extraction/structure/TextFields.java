package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.intake.mineru.content.ElementRef;

import java.util.ArrayList;
import java.util.List;

/**
 * The text fields of a section tree that the text repairs read and change: section titles, prose,
 * admonitions, list items, table and figure captions and footnotes, figure text, and contents
 * entries. Table cells, code and equations are not among them: a cell is a value, and code and
 * LaTeX are literal.
 *
 * <p>{@link #map} gives each field and the element it came from to a function and rebuilds only
 * what changed, so a tree the function leaves alone comes back as the same object.
 */
final class TextFields {

    /** A text field and its element; -1 for a section title, which has none. */
    @FunctionalInterface
    interface Field {
        String apply(String text, int elementIndex);
    }

    private TextFields() {
    }

    static Section map(Section s, Field fn) {
        String title = fn.apply(s.title(), -1);
        List<Unit> units = new ArrayList<>(s.units().size());
        boolean changed = !title.equals(s.title());
        for (Unit u : s.units()) {
            Unit m = map(u, fn);
            changed |= m != u;
            units.add(m);
        }
        List<Section> children = new ArrayList<>(s.children().size());
        for (Section c : s.children()) {
            Section m = map(c, fn);
            changed |= m != c;
            children.add(m);
        }
        return changed ? new Section(s.kind(), s.number(), title, s.depth(), s.synthetic(), units, children) : s;
    }

    private static Unit map(Unit u, Field fn) {
        int e = first(u.refs());
        return switch (u) {
            case Unit.Prose p -> {
                String t = fn.apply(p.text(), e);
                yield t.equals(p.text()) ? p : new Unit.Prose(t, p.refs());
            }
            case Unit.Admonition a -> {
                String t = fn.apply(a.text(), e);
                yield t.equals(a.text()) ? a : new Unit.Admonition(a.kind(), t, a.refs());
            }
            case Unit.ListUnit l -> {
                List<String> items = l.items().stream().map(i -> fn.apply(i, e)).toList();
                yield items.equals(l.items()) ? l : new Unit.ListUnit(items, l.references(), l.ref());
            }
            case Unit.Table t -> {
                Caption caption = caption(t.caption(), fn, e);
                String foot = fn.apply(t.footnote(), e);
                yield caption == t.caption() && foot.equals(t.footnote()) ? t
                        : new Unit.Table(caption, foot, t.table(), t.parts());
            }
            case Unit.Figure f -> {
                Caption caption = caption(f.caption(), fn, e);
                String foot = fn.apply(f.footnote(), e);
                String text = fn.apply(f.text(), e);
                yield caption == f.caption() && foot.equals(f.footnote()) && text.equals(f.text()) ? f
                        : new Unit.Figure(f.kind(), caption, foot, f.imagePath(), text, f.decorativeCandidate(), f.ref());
            }
            case Unit.Navigation n -> {
                List<String> entries = n.entries().stream().map(x -> fn.apply(x, e)).toList();
                yield entries.equals(n.entries()) ? n : new Unit.Navigation(entries, n.ref());
            }
            case Unit.Code c -> c;
            case Unit.Equation q -> q;
        };
    }

    /** Parsed again only when changed; labels hold digits, which no repair touches, so kind and number stay. */
    private static Caption caption(Caption c, Field fn, int element) {
        String t = fn.apply(c.text(), element);
        return t.equals(c.text()) ? c : Caption.parse(t);
    }

    private static int first(List<ElementRef> refs) {
        return refs.isEmpty() ? -1 : refs.getFirst().elementIndex();
    }
}
