package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.intake.extraction.language.ProjectLanguage;
import net.peaxy.gata.intake.mineru.content.HtmlTable;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Leaves out of a section tree what is in another language than the project's, such as the French
 * half of a bilingual manual.
 *
 * <p>Left out:
 * <ul>
 * <li>prose, admonitions, lists and contents entries in another language. A list is judged as a
 *     whole first, because its items are often too short to judge alone, then item by item;</li>
 * <li>short texts nobody can judge alone ("Voir la figure 3.") in a section that lost text to this
 *     filter and has no longer text left, when together they are in another language;</li>
 * <li>tables whose caption, footnote and cells together are in another language, unless a column, or
 *     a quarter of the rows, reads as the project's: a bilingual table keeps both halves;</li>
 * <li>sections left empty by this. A section that was empty before stays.</li>
 * </ul>
 *
 * <p>Kept: figures, whose picture is described in the project's language, with their caption cut to
 * its label ("Figure 3") and other text removed when it is in another language; code and equations;
 * section titles; and everything the {@link Judge} is not sure about.
 *
 * <p>Element references are not changed, so stored images and tables still match their units.
 * Unchanged sections are returned as the same objects.
 */
public final class LanguageFilter {

    /** What the filter asks about a text. Null and false both mean "keep it". */
    public interface Judge {

        /** The text's language when it is not the project's and no part of it is. */
        @Nullable ProjectLanguage other(String text);

        /** The text's language when, as a whole, it is not the project's. */
        @Nullable ProjectLanguage otherOverall(String text);

        /** Whether the text is long enough to judge and in the project's language. */
        boolean inProject(String text);
    }

    /** Characters of a table, column or row that are judged; more would not change the answer. */
    static final int MAX_TABLE_CHARS = 5_000;
    /** Rows of a table that are judged one by one. */
    static final int MAX_TABLE_ROWS = 200;
    /** Share of the judged rows in the project's language that keeps a table. */
    static final double MIN_PROJECT_ROWS = 0.25;
    /** Sections named in {@link Summary#details()}. */
    static final int MAX_NAMED_SECTIONS = 20;

    private static final Judge KEEP_ALL = new Judge() {
        @Override
        public @Nullable ProjectLanguage other(String text) {
            return null;
        }

        @Override
        public @Nullable ProjectLanguage otherOverall(String text) {
            return null;
        }

        @Override
        public boolean inProject(String text) {
            return true;
        }
    };

    /** Leaves everything in: for previews and tests that build a structure without a run. */
    public static final LanguageFilter NONE = new LanguageFilter(ProjectLanguage.DEFAULT, KEEP_ALL);

    /** Texts and tables of one language left out, and the letters in them. */
    public record Dropped(int texts, int tables, long letters) {

        static final Dropped NOTHING = new Dropped(0, 0, 0);

        Dropped plus(int moreTexts, int moreTables, long moreLetters) {
            return new Dropped(texts + moreTexts, tables + moreTables, letters + moreLetters);
        }
    }

    /**
     * What was left out.
     *
     * @param dropped          per language, most letters first
     * @param sections         headings of the sections left out whole, in document order
     * @param captionsCut      figure captions cut to their label or removed
     * @param keptLetters      letters of the texts and tables that stayed
     * @param projectTextFound some text that stayed reads as the project's language
     */
    public record Summary(ProjectLanguage project, Map<ProjectLanguage, Dropped> dropped, List<String> sections,
                          int captionsCut, long keptLetters, boolean projectTextFound) {

        public static final Summary NONE = new Summary(ProjectLanguage.DEFAULT, Map.of(), List.of(), 0, 0, true);

        public Summary {
            dropped = Collections.unmodifiableMap(new LinkedHashMap<>(dropped));
            sections = List.copyOf(sections);
        }

        /**
         * The document's language when it has nothing in the project's: text was left out, none that
         * stayed reads as the project's language, and what stayed (part numbers, short labels) is
         * less than what went. Null for any other document.
         */
        public @Nullable ProjectLanguage documentInOtherLanguage() {
            long letters = dropped.values().stream().mapToLong(Dropped::letters).sum();
            return dropped.isEmpty() || projectTextFound || keptLetters >= letters ? null
                    : dropped.keySet().iterator().next();
        }

        /** For step details: codes, counts, and the first sections left out. */
        public Map<String, Object> details() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("project", project.code());
            Map<String, Object> languages = new LinkedHashMap<>();
            dropped.forEach((language, d) -> languages.put(language.code(),
                    Map.of("texts", d.texts(), "tables", d.tables(), "letters", d.letters())));
            out.put("dropped", languages);
            out.put("captionsCut", captionsCut);
            out.put("sectionsDropped", sections.size());
            out.put("sections", sections.stream().limit(MAX_NAMED_SECTIONS).toList());
            return out;
        }
    }

    public record Result(Section root, Summary summary) {
    }

    private final ProjectLanguage project;
    private final Judge judge;

    public LanguageFilter(ProjectLanguage project, Judge judge) {
        this.project = project;
        this.judge = judge;
    }

    /** The language that stays. */
    public ProjectLanguage project() {
        return project;
    }

    /** Safe to call from several threads: the counts belong to the call. */
    public Result apply(Section root) {
        if (judge == KEEP_ALL) {
            return new Result(root, Summary.NONE);
        }
        Pass pass = new Pass();
        Section filtered = pass.section(root);
        // The root is never left out: a document in another language has an empty one.
        Section kept = filtered != null ? filtered
                : new Section(root.kind(), root.number(), root.title(), root.depth(), root.synthetic(), List.of(), List.of());
        return new Result(kept, pass.summary());
    }

    /** One walk through a tree. */
    private final class Pass {

        private final Map<ProjectLanguage, Dropped> dropped = new EnumMap<>(ProjectLanguage.class);
        private final List<String> sections = new ArrayList<>();
        private int captionsCut;
        private long keptLetters;
        private boolean projectTextFound;

        /** The section without its other-language content; null when that leaves nothing. */
        @Nullable Section section(Section s) {
            int before = sections.size();
            List<Unit> units = new ArrayList<>(s.units().size());
            boolean changed = false;
            boolean lostText = false;
            for (Unit u : s.units()) {
                Unit f = unit(u);
                changed |= f != u;
                lostText |= f != u && !(u instanceof Unit.Figure);
                if (f != null) {
                    units.add(f);
                }
            }
            if (lostText) {
                dropShortRest(units);
            }
            units.forEach(this::countKept);
            List<Section> children = new ArrayList<>(s.children().size());
            for (Section c : s.children()) {
                Section f = section(c);
                changed |= f != c;
                if (f != null) {
                    children.add(f);
                }
            }
            if (!changed) {
                return s;
            }
            if (units.isEmpty() && children.isEmpty()) {
                // One name for a section left out with everything below it, not one per subsection.
                sections.subList(before, sections.size()).clear();
                if (s.kind() != SectionKind.ROOT) {
                    sections.add(s.heading());
                }
                return null;
            }
            return new Section(s.kind(), s.number(), s.title(), s.depth(), s.synthetic(), units, children);
        }

        private @Nullable Unit unit(Unit u) {
            return switch (u) {
                case Unit.Prose p -> left(p.text()) ? null : p;
                case Unit.Admonition a -> left(a.text()) ? null : a;
                case Unit.ListUnit l -> {
                    List<String> items = lines(l.items());
                    yield items == l.items() ? l : items.isEmpty() ? null
                            : new Unit.ListUnit(items, l.references(), l.ref());
                }
                case Unit.Navigation n -> {
                    List<String> entries = lines(n.entries());
                    yield entries == n.entries() ? n : entries.isEmpty() ? null : new Unit.Navigation(entries, n.ref());
                }
                case Unit.Table t -> table(t) ? null : t;
                case Unit.Figure f -> figure(f);
                case Unit.Code c -> c;
                case Unit.Equation e -> e;
            };
        }

        /** Whether the text is in another language; counts it when it is. */
        private boolean left(String text) {
            ProjectLanguage other = judge.other(text);
            if (other == null) {
                return false;
            }
            count(other, 1, 0, letters(text));
            return true;
        }

        /** The lines that stay: the same list when all do. */
        private List<String> lines(List<String> lines) {
            String all = String.join("\n", lines);
            ProjectLanguage other = judge.other(all);
            if (other != null) {
                count(other, lines.size(), 0, letters(all));
                return List.of();
            }
            List<String> kept = lines.stream().filter(line -> !left(line)).toList();
            return kept.size() == lines.size() ? lines : kept;
        }

        /**
         * Texts that stayed only because each is too short to judge, judged together. Nothing is
         * done when a longer text stayed: then the section has content of its own, and the short
         * ones may belong to it.
         */
        private void dropShortRest(List<Unit> units) {
            List<Unit> rest = units.stream().filter(u -> !text(u).isEmpty()).toList();
            if (rest.isEmpty() || rest.stream().anyMatch(u -> u instanceof Unit.Table || judge.inProject(text(u)))) {
                return;
            }
            String together = rest.stream().map(LanguageFilter::text).collect(Collectors.joining("\n"));
            ProjectLanguage other = judge.other(together);
            if (other != null) {
                count(other, rest.size(), 0, letters(together));
                units.removeAll(rest);
            }
        }

        private boolean table(Unit.Table t) {
            ProjectLanguage other = judge.otherOverall(cut(text(t)));
            if (other == null || judge.inProject(t.caption().text()) || partlyInProject(t.table())) {
                return false;
            }
            count(other, 0, 1, letters(text(t)));
            return true;
        }

        /** A French column beside an English one, or French and English rows in turn. */
        private boolean partlyInProject(HtmlTable table) {
            List<List<String>> rows = table.rows().stream().limit(MAX_TABLE_ROWS).toList();
            boolean column = IntStream.range(0, table.columnCount())
                    .mapToObj(c -> rows.stream().map(r -> r.get(c)).collect(Collectors.joining(" ")))
                    .anyMatch(text -> judge.inProject(cut(text)));
            if (column) {
                return true;
            }
            int in = 0;
            int out = 0;
            for (List<String> row : rows) {
                String text = cut(String.join(" ", row));
                if (judge.inProject(text)) {
                    in++;
                } else if (judge.otherOverall(text) != null) {
                    out++;
                }
            }
            return in > 0 && in >= MIN_PROJECT_ROWS * (in + out);
        }

        private Unit figure(Unit.Figure f) {
            Caption caption = f.caption();
            if (judge.other(caption.text()) != null) {
                caption = label(caption);
                captionsCut++;
            }
            String footnote = judge.other(f.footnote()) == null ? f.footnote() : "";
            String text = judge.other(f.text()) == null ? f.text() : "";
            return caption == f.caption() && footnote.equals(f.footnote()) && text.equals(f.text()) ? f
                    : new Unit.Figure(f.kind(), caption, footnote, f.imagePath(), text, f.decorativeCandidate(), f.ref());
        }

        private void countKept(Unit u) {
            String text = text(u);
            keptLetters += letters(text);
            // One such text is enough, and every question costs a detection.
            projectTextFound = projectTextFound || (!text.isEmpty() && judge.inProject(cut(text)));
        }

        private void count(ProjectLanguage language, int texts, int tables, long letters) {
            dropped.merge(language, Dropped.NOTHING.plus(texts, tables, letters),
                    (a, b) -> a.plus(b.texts(), b.tables(), b.letters()));
        }

        Summary summary() {
            Map<ProjectLanguage, Dropped> sorted = new LinkedHashMap<>();
            dropped.entrySet().stream()
                    .sorted(Map.Entry.comparingByValue((a, b) -> Long.compare(b.letters(), a.letters())))
                    .forEach(e -> sorted.put(e.getKey(), e.getValue()));
            return new Summary(project, sorted, sections, captionsCut, keptLetters, projectTextFound);
        }
    }

    /** "Figure 3 (Sheet 1 of 2)" of a caption, so references to it still resolve; nothing without a label. */
    private static Caption label(Caption c) {
        if (c.kind() == null || c.number() == null) {
            return Caption.NONE;
        }
        String label = (c.kind() == Caption.Kind.TABLE ? "Table " : "Figure ") + c.number();
        return Caption.parse(c.sheet() == null ? label : label + " (Sheet " + c.sheet() + " of " + c.sheets() + ")");
    }

    /** The words of a unit, for judging and counting; empty for figures, code and equations. */
    private static String text(Unit u) {
        return switch (u) {
            case Unit.Prose p -> p.text();
            case Unit.Admonition a -> a.text();
            case Unit.ListUnit l -> String.join("\n", l.items());
            case Unit.Navigation n -> String.join("\n", n.entries());
            case Unit.Table t -> (t.caption().text() + " " + t.table().rows().stream().flatMap(List::stream)
                    .collect(Collectors.joining(" ")) + " " + t.footnote()).strip();
            case Unit.Figure f -> "";
            case Unit.Code c -> "";
            case Unit.Equation e -> "";
        };
    }

    private static String cut(String text) {
        return text.length() <= MAX_TABLE_CHARS ? text : text.substring(0, MAX_TABLE_CHARS);
    }

    private static long letters(String text) {
        return text.codePoints().filter(Character::isLetter).count();
    }
}
