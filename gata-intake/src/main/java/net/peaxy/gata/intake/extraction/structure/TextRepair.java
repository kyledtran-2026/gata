package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.intake.extraction.structure.SplitWord.Decision;
import net.peaxy.gata.intake.extraction.structure.SplitWord.Rule;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.HtmlTable;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rejoins words that a PDF's line breaks split with a hyphen ("STA-TOR", "POSI- TION"), using the
 * document's own vocabulary as evidence.
 *
 * <p>MinerU joins the lines of a paragraph but keeps the hyphen of a word broken at a line end. The
 * tokenizer then sees two fragments that look like no word, so neither the vector nor the keyword
 * index of the chunk matches "stator". The hyphen cannot be told from a real one by its position,
 * because the line breaks are gone, so the decision is made per word form from the whole document:
 *
 * <ol>
 * <li>Only a single hyphen between two runs of at least two letters is a candidate. A part with a
 *     digit is a part number or code ("MS51957-28"), a one-letter part is a real compound
 *     ("O-RING", "T-BOLT"), and a chain ("point-to-point") is a compound; none are touched.</li>
 * <li>A first part that is a prefix ("re", "pre", "non", ...) is UNDECIDED: "re-move" is "remove",
 *     but "re-cover" is not "recover", and the vocabulary cannot tell them apart.</li>
 * <li>When the joined word appears in the document at least as often as the hyphenated form, the
 *     form is a broken word and is JOINed.</li>
 * <li>When the joined word appears but less often, the hyphen is the author's spelling (KEEP).</li>
 * <li>When the joined word never appears, but the word test (spelling dictionary and project words)
 *     knows it and does not know both parts, the form is a broken word and is JOINed (SPELLED):
 *     "POSI-TION" printed once is "POSITION". When both parts are words ("pull-down", "in-to"),
 *     the hyphen may be the author's, and the rules below decide.</li>
 * <li>When the joined word never appears and the hyphenated form recurs
 *     {@value #MIN_RECURRING_COMPOUND} or more times, it is a compound ("TIE-DOWN", KEEP).</li>
 * <li>Otherwise it is UNDECIDED and left as printed.</li>
 * </ol>
 *
 * <p>A decision the project already holds for a form (the chat model's or a reviewer's, see
 * {@code SplitWordDecisionService}) is applied before these rules, so every document of a project
 * treats a form alike and a reviewer can overturn a vocabulary decision.
 *
 * <p>Every decision is per form, so all occurrences of a form are treated alike, and every form
 * found is reported, kept and undecided ones included, so a reviewer sees what was and was not
 * changed. The repair only removes a hyphen and the space after it; it never changes a letter.
 *
 * <p>Text repaired: prose, admonitions, list items, table and figure captions and footnotes, figure
 * text, contents entries, and section titles. Table cells are evidence for the vocabulary but are
 * not repaired: tables are stored by step 320 from their cells, and a cell is a value, not running
 * text. Code and equations are neither read nor repaired.
 *
 * <p>Only documents laid out on pages by MinerU from a PDF or an image have line breaks to repair;
 * the caller decides that ({@link StructureBuilder}).
 */
public final class TextRepair {

    /** Hyphenated forms that never join below this count are compounds once they recur this often. */
    static final int MIN_RECURRING_COMPOUND = 3;

    /**
     * Prefixes that form real hyphenated words whose joined spelling is another word ("re-cover",
     * "re-sign", "co-op", "un-ionized"), so a vocabulary match proves nothing.
     */
    static final Set<String> PREFIXES = Set.of("re", "pre", "non", "co", "de", "un", "anti", "sub", "self", "semi",
            "multi", "inter", "over", "under", "counter", "cross", "post", "pro", "mid", "out", "up", "down");

    /**
     * Two letter runs joined by one hyphen, with at most one space after it (MinerU joins a line
     * break with a space). Not preceded or followed by a letter, digit, underscore, or hyphen, so
     * part numbers and hyphen chains are not candidates.
     */
    static final Pattern CANDIDATE = Pattern.compile(
            "(?<![\\p{L}\\p{N}_-])(\\p{L}{2,})-[ ]?(\\p{L}{2,})(?![\\p{L}\\p{N}_-])");
    private static final Pattern WORD = Pattern.compile("\\p{L}+");

    /** The repaired section tree and every hyphenated form found, most frequent first. */
    public record Result(Section root, List<SplitWord> splitWords) {

        public Result {
            splitWords = List.copyOf(splitWords);
        }

        public long count(Decision decision) {
            return splitWords.stream().filter(w -> w.decision() == decision).count();
        }
    }

    /** A text field and the element it came from; -1 for a section title. */
    @FunctionalInterface
    private interface TextFunction {
        String apply(String text, int elementIndex);
    }

    private final Map<String, Integer> words = new HashMap<>();
    private final Map<String, Found> found = new LinkedHashMap<>();

    /** A form as it accumulates over the first pass. */
    private static final class Found {
        final String form;
        final String joined;
        int occurrences;
        final Set<Integer> elements = new TreeSet<>();
        Decision decision = Decision.UNDECIDED;
        Rule rule = Rule.UNSEEN;

        Found(String form, String joined) {
            this.form = form;
            this.joined = joined;
        }
    }

    private final Map<String, Decision> decided;
    private final @Nullable Predicate<String> wordTest;

    private TextRepair(Map<String, Decision> decided, @Nullable Predicate<String> wordTest) {
        this.decided = decided;
        this.wordTest = wordTest;
    }

    /** Repairs by the document's vocabulary alone. */
    public static Result repair(Section root) {
        return repair(root, Map.of());
    }

    /**
     * @param decided the project's decisions by {@link #key form key}: JOIN or KEEP. They apply to
     *                any form found, whatever the rules would say; an UNDECIDED value is ignored.
     */
    public static Result repair(Section root, Map<String, Decision> decided) {
        return repair(root, decided, null);
    }

    /**
     * @param decided  the project's decisions by {@link #key form key}, as above
     * @param wordTest the spelling dictionary and the project's words ({@link WordTest}), for the
     *                 SPELLED rule; null leaves that rule out
     */
    public static Result repair(Section root, Map<String, Decision> decided, @Nullable Predicate<String> wordTest) {
        TextRepair r = new TextRepair(decided, wordTest);
        r.read(root);
        r.decide();
        Section repaired = map(root, r::join);
        List<SplitWord> report = new ArrayList<>();
        r.found.forEach((key, f) -> report.add(new SplitWord(f.form, f.joined, f.decision, f.rule,
                f.occurrences, r.joinedCount(f), List.copyOf(f.elements))));
        report.sort((a, b) -> a.occurrences() != b.occurrences() ? Integer.compare(b.occurrences(), a.occurrences())
                : a.key().compareTo(b.key()));
        return new Result(repaired, report);
    }

    /** Lower case, without the space after the hyphen: how forms and words are counted. */
    static String key(String form) {
        return form.replace("- ", "-").toLowerCase(Locale.ROOT);
    }

    // ---------------------------------------------------------------- first pass: counting

    private void read(Section root) {
        map(root, (text, element) -> {
            countWords(text);
            Matcher m = CANDIDATE.matcher(text);
            while (m.find()) {
                String key = key(m.group());
                Found f = found.computeIfAbsent(key, k -> new Found(m.group().replace("- ", "-"), m.group(1) + m.group(2)));
                f.occurrences++;
                if (element >= 0) {
                    f.elements.add(element);
                }
            }
            return text;
        });
        readTables(root);
    }

    /** Table cells are evidence only: a parts list may be the one place "STATOR" is spelled whole. */
    private void readTables(Section section) {
        for (Unit u : section.units()) {
            if (u instanceof Unit.Table t) {
                cells(t.table());
            }
        }
        section.children().forEach(this::readTables);
    }

    private void cells(HtmlTable table) {
        for (List<String> row : table.rows()) {
            row.forEach(this::countWords);
        }
    }

    private void countWords(String text) {
        Matcher m = WORD.matcher(text);
        while (m.find()) {
            words.merge(m.group().toLowerCase(Locale.ROOT), 1, Integer::sum);
        }
    }

    // ---------------------------------------------------------------- deciding

    private void decide() {
        found.forEach((key, f) -> {
            Decision given = decided.get(key);
            if (given == Decision.JOIN || given == Decision.KEEP) {
                f.rule = Rule.DECIDED;
                f.decision = given;
                return;
            }
            f.rule = rule(key, f);
            f.decision = switch (f.rule) {
                case VOCABULARY, SPELLED -> Decision.JOIN;
                case HYPHENATED_MORE_COMMON, RECURRING_COMPOUND -> Decision.KEEP;
                case PREFIX, UNSEEN -> Decision.UNDECIDED;
                case DECIDED -> throw new IllegalStateException("rule() never returns DECIDED");
            };
        });
    }

    private Rule rule(String key, Found f) {
        if (PREFIXES.contains(key.substring(0, key.indexOf('-')))) {
            return Rule.PREFIX;
        }
        int joined = joinedCount(f);
        if (joined > 0) {
            return joined >= f.occurrences ? Rule.VOCABULARY : Rule.HYPHENATED_MORE_COMMON;
        }
        // Before the recurring-compound rule: a broken word printed often ("STA-TOR" on every page of
        // a chapter) is still a broken word when the dictionary or the project knows it.
        if (spelled(f)) {
            return Rule.SPELLED;
        }
        return f.occurrences >= MIN_RECURRING_COMPOUND ? Rule.RECURRING_COMPOUND : Rule.UNSEEN;
    }

    /**
     * The joined word is known and at least one part is not. Parts are tested as printed, so the
     * word test's short-word rule applies: "in-to" has two words and is not SPELLED.
     */
    private boolean spelled(Found f) {
        if (wordTest == null || !wordTest.test(f.joined)) {
            return false;
        }
        int hyphen = f.form.indexOf('-');
        return !wordTest.test(f.form.substring(0, hyphen)) || !wordTest.test(f.form.substring(hyphen + 1));
    }

    private int joinedCount(Found f) {
        return words.getOrDefault(f.joined.toLowerCase(Locale.ROOT), 0);
    }

    // ---------------------------------------------------------------- second pass: repairing

    private String join(String text, int element) {
        Matcher m = CANDIDATE.matcher(text);
        StringBuilder out = null;
        int last = 0;
        while (m.find()) {
            Found f = found.get(key(m.group()));
            if (f == null || f.decision != Decision.JOIN) {
                continue;
            }
            if (out == null) {
                out = new StringBuilder(text.length());
            }
            out.append(text, last, m.start()).append(m.group(1)).append(m.group(2));
            last = m.end();
        }
        return out == null ? text : out.append(text, last, text.length()).toString();
    }

    // ---------------------------------------------------------------- walking the tree

    /** The tree with every repairable text field passed through {@code fn}; unchanged objects are reused. */
    private static Section map(Section s, TextFunction fn) {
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

    private static Unit map(Unit u, TextFunction fn) {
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
            // Literal text: a hyphen in code or LaTeX is never a line break.
            case Unit.Code c -> c;
            case Unit.Equation q -> q;
        };
    }

    /** Re-parsed only when changed; labels hold digits, so a repair never changes kind or number. */
    private static Caption caption(Caption c, TextFunction fn, int element) {
        String t = fn.apply(c.text(), element);
        return t.equals(c.text()) ? c : Caption.parse(t);
    }

    private static int first(List<ElementRef> refs) {
        return refs.isEmpty() ? -1 : refs.getFirst().elementIndex();
    }
}
