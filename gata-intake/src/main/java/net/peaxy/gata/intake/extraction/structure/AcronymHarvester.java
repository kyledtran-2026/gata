package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The acronyms a document defines: "Diesel Particulate Filter (DPF)" in running text, and the rows
 * of an abbreviation table. Pure: reads a section tree, stores nothing.
 *
 * <p>In-text pairs follow Schwartz and Hearst (2003, "A simple algorithm for identifying abbreviation
 * definitions in biomedical text"): a short form in parentheses after its long form, or the reverse,
 * with the long form looked for among at most {@code min(|A| + 5, 2|A|)} words before the
 * parenthesis for a short form of |A| characters. The match is stricter than theirs: every letter of
 * the short form starts a word of the long form ({@link #longForm}).
 *
 * <p>Read after the text repairs, so letter-spaced text ("( D P F )") is already joined.
 */
public final class AcronymHarvester {

    /** Characters of a short form, at most. */
    static final int MAX_SHORT = 10;
    /** Rows of a table whose first column must be short forms, as a share. */
    static final double TABLE_SHARE = 0.8;
    /** Rows a table needs to count as an abbreviation table by its first column alone. */
    static final int TABLE_MIN_ROWS = 3;

    private static final Pattern PARENS = Pattern.compile("\\(([^()]{1,120})\\)");
    private static final Pattern ROMAN = Pattern.compile("[IVXLCDM]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern SHORT_FORM = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N}&/.\\-]*[\\p{L}\\p{N}.]|\\p{Lu}\\p{L}");
    private static final Pattern HEADER = Pattern.compile("(?i)abbreviations?|acronyms?|terms?|symbols?|short\\s+form");

    /**
     * One definition as found.
     *
     * @param elementIndex the element it came from; -1 for a section title
     */
    public record Definition(String shortForm, String longForm, Source source, int elementIndex) {
    }

    /**
     * A short form with one long form, over the document.
     *
     * @param longForm          as first printed
     * @param occurrences       definitions with this long form (compared without case)
     * @param firstElementIndex element of the first; -1 for a section title
     * @param source            TEXT when any definition was in text, else TABLE
     */
    public record Term(String shortForm, String longForm, Source source, int occurrences, int firstElementIndex) {

        /** The long form as compared: lower case, whitespace runs as one space. */
        public String longFormKey() {
            return key(longForm);
        }
    }

    /** Where a definition was found (gata_run_terms.source). */
    @Catalogued(name = "termSource", description = "Where step 400 found a document's definition of an acronym.",
            columns = "gata_run_terms.source")
    public enum Source implements CodedValue {

        TEXT("Text", "Running text: the short form in parentheses after its long form, or the reverse."),
        TABLE("Table", "A row of an abbreviation table.");

        private final String label;
        private final String description;

        Source(String label, String description) {
            this.label = label;
            this.description = description;
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return description;
        }
    }

    private AcronymHarvester() {
    }

    /** The document's terms, in order of first definition. */
    public static List<Term> harvest(Section root) {
        return aggregate(definitions(root));
    }

    /** Every definition, in document order: text fields first per section, then its tables. */
    public static List<Definition> definitions(Section root) {
        List<Definition> out = new ArrayList<>();
        TextFields.map(root, (text, element) -> {
            out.addAll(inText(text, element));
            return text;
        });
        tables(root, out);
        return out;
    }

    static List<Term> aggregate(List<Definition> definitions) {
        Map<String, Term> terms = new LinkedHashMap<>();
        for (Definition d : definitions) {
            String k = d.shortForm() + '\u0000' + key(d.longForm());
            Term t = terms.get(k);
            terms.put(k, t == null ? new Term(d.shortForm(), d.longForm(), d.source(), 1, d.elementIndex())
                    : new Term(t.shortForm(), t.longForm(),
                    t.source() == Source.TEXT || d.source() == Source.TEXT ? Source.TEXT : Source.TABLE,
                    t.occurrences() + 1, t.firstElementIndex()));
        }
        return List.copyOf(terms.values());
    }

    // ---------------------------------------------------------------- running text

    static List<Definition> inText(String text, int element) {
        List<Definition> out = new ArrayList<>();
        if (text.indexOf('(') < 0) {
            return out;
        }
        Matcher m = PARENS.matcher(text);
        while (m.find()) {
            String inside = m.group(1).strip();
            String before = text.substring(0, m.start());
            if (shortForm(inside)) {
                // "Diesel Particulate Filter (DPF)"
                String longForm = longForm(inside, lastWords(before, Math.min(inside.length() + 5, 2 * inside.length())));
                if (longForm != null) {
                    out.add(new Definition(inside, longForm, Source.TEXT, element));
                }
            } else if (inside.indexOf(' ') > 0) {
                // "DPF (Diesel Particulate Filter)"
                String previous = lastToken(before);
                if (previous != null && shortForm(previous)) {
                    String longForm = longForm(previous, inside);
                    if (longForm != null && longForm.length() >= inside.length() - 1) {
                        out.add(new Definition(previous, longForm, Source.TEXT, element));
                    }
                }
            }
        }
        return out;
    }

    /**
     * Whether a token can be a short form: 2 to {@value #MAX_SHORT} characters, starting with a
     * letter or digit, at least two letters and one capital, no space; not a unit, a roman numeral,
     * a word in lower case, or a label of one letter and digits ("A1", "3B").
     */
    static boolean shortForm(String s) {
        int n = s.codePointCount(0, s.length());
        if (n < 2 || n > MAX_SHORT || !SHORT_FORM.matcher(s).matches()) {
            return false;
        }
        long letters = s.codePoints().filter(Character::isLetter).count();
        if (letters < 2 || s.codePoints().noneMatch(Character::isUpperCase)) {
            return false;
        }
        String lower = s.toLowerCase(Locale.ROOT);
        if (LetterSpacing.UNITS.contains(lower) || ROMAN.matcher(s).matches()) {
            return false;
        }
        // "Bus", "Note": a capitalized word, not an abbreviation.
        return !(Character.isUpperCase(s.codePointAt(0)) && s.codePoints().skip(1).allMatch(Character::isLowerCase));
    }

    /**
     * The long form of a short form within a candidate text, or null: the shortest end of the
     * candidate whose words start, in order, with the short form's letters and digits (case
     * ignored), with only small words ("of", "and", "the") and second parts of compounds between
     * them. A word starts at a space, a hyphen or a slash, so "Power Take-off" spells PTO,
     * "light-emitting diode" LED, and "Anti-lock Braking System" ABS.
     *
     * <p>Stricter than Schwartz and Hearst's {@code findBestLongForm}, which lets letters match
     * inside words and accepts "Apply the brakes (ABS)"; abbreviations in manuals are built from
     * word initials.
     */
    static @Nullable String longForm(String shortForm, String candidate) {
        String letters = shortForm.codePoints().filter(Character::isLetterOrDigit)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                .toString().toLowerCase(Locale.ROOT);
        List<int[]> words = new ArrayList<>();
        Matcher m = WORD.matcher(candidate);
        while (m.find()) {
            words.add(new int[]{m.start(), m.end()});
        }
        int w = words.size() - 1;
        for (int i = letters.length() - 1; i >= 0; i--) {
            while (w >= 0 && Character.toLowerCase(candidate.charAt(words.get(w)[0])) != letters.charAt(i)) {
                int at = words.get(w)[0];
                String word = candidate.substring(at, words.get(w)[1]).toLowerCase(Locale.ROOT);
                // A small word, or the second part of a compound ("Anti-lock" gives only its A).
                boolean compoundPart = at > 0 && (candidate.charAt(at - 1) == '-' || candidate.charAt(at - 1) == '/');
                if (!SMALL_WORDS.contains(word) && !compoundPart) {
                    return null;
                }
                w--;
            }
            if (w < 0) {
                return null;
            }
            w--;
        }
        String out = candidate.substring(words.get(w + 1)[0]).strip().replaceAll("[\\s,;:\\-]+$", "");
        if (out.length() <= shortForm.length() || out.indexOf(' ') < 0 && out.indexOf('-') < 0
                && out.indexOf('/') < 0) {
            return null;
        }
        return out;
    }

    /** A word: letters and digits, starting after a space, a hyphen or a slash. */
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N}'’.]*");
    /** Words a long form may skip ("Technology and Maintenance Council", TMC). */
    static final Set<String> SMALL_WORDS = Set.of("of", "and", "the", "for", "a", "an", "to", "in",
            "on", "with", "by", "or", "&");

    /** The last {@code n} words of a text, from the last sentence end on. */
    private static String lastWords(String text, int n) {
        int sentence = Math.max(Math.max(text.lastIndexOf(". "), text.lastIndexOf(": ")), text.lastIndexOf("; "));
        String tail = text.substring(sentence < 0 ? 0 : sentence + 2).strip();
        String[] words = tail.split("\\s+");
        int from = Math.max(0, words.length - n);
        return String.join(" ", Arrays.copyOfRange(words, from, words.length));
    }

    private static @Nullable String lastToken(String text) {
        String t = text.strip();
        if (t.isEmpty()) {
            return null;
        }
        int space = t.lastIndexOf(' ');
        return t.substring(space + 1).replaceAll("^[\"'“‘]+|[,;:\"'”’]+$", "");
    }

    // ---------------------------------------------------------------- tables

    private static void tables(Section s, List<Definition> out) {
        for (Unit u : s.units()) {
            if (u instanceof Unit.Table t) {
                out.addAll(inTable(t));
            }
        }
        for (Section c : s.children()) {
            tables(c, out);
        }
    }

    /**
     * Rows of a two-column table that define a short form: every row whose first cell is a short
     * form and whose second cell matches it as a long form. A table whose header names
     * abbreviations, or whose first column is short forms in {@value #TABLE_SHARE} of at least
     * {@value #TABLE_MIN_ROWS} rows, keeps rows whose second cell has two words or more even when
     * the letters do not line up ("lbf | pound-force" is a unit and is left out anyway).
     */
    static List<Definition> inTable(Unit.Table t) {
        List<Definition> out = new ArrayList<>();
        List<List<String>> rows = t.table().rows();
        if (t.table().columnCount() != 2 || rows.isEmpty()) {
            return out;
        }
        int element = first(t.refs());
        boolean header = HEADER.matcher(rows.getFirst().getFirst().strip()).matches();
        List<List<String>> body = header ? rows.subList(1, rows.size()) : rows;
        long shortRows = body.stream().filter(r -> shortForm(r.get(0).strip())).count();
        boolean glossary = header || body.size() >= TABLE_MIN_ROWS && shortRows >= TABLE_SHARE * body.size();
        for (List<String> r : body) {
            String sf = r.get(0).strip();
            String lf = r.get(1).strip().replaceAll("\\s+", " ");
            if (!shortForm(sf) || lf.isEmpty()) {
                continue;
            }
            String matched = longForm(sf, lf);
            if (matched != null) {
                out.add(new Definition(sf, matched, Source.TABLE, element));
            } else if (glossary && lf.indexOf(' ') > 0) {
                out.add(new Definition(sf, lf, Source.TABLE, element));
            }
        }
        return out;
    }

    /** Lower case, whitespace runs as one space, none around a hyphen: "Anti -Lock" and "anti-lock" agree. */
    static String key(String longForm) {
        return longForm.toLowerCase(Locale.ROOT).replaceAll("\\s*-\\s*", "-").replaceAll("\\s+", " ").strip();
    }

    private static int first(List<ElementRef> refs) {
        return refs.isEmpty() ? -1 : refs.getFirst().elementIndex();
    }
}
