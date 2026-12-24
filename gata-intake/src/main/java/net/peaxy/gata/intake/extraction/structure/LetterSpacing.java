package net.peaxy.gata.intake.extraction.structure;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Removes the spaces a PDF's text layer put inside words ("I n cold weathe r, fast e ng i n e sta
 * rti ng"), one text at a time. {@link LetterSpacingRepair} decides which texts of a document get it.
 *
 * <p>The repair only removes spaces between pieces; it never adds a space and never changes a letter.
 * Every real word break is among the spaces printed, so the right reading is always reachable, and
 * the only possible mistake is a wrong boundary, never a wrong character. A name cannot turn into a
 * dictionary word.
 *
 * <p><b>Tokens.</b> A text is split at spaces. A token is joinable when, apart from opening
 * punctuation before it and closing punctuation after it, it is letters only (apostrophes and
 * single hyphens inside allowed: "a nti-lock" is "anti-lock"). Tokens with digits, slashes or
 * markup ("1-800", "Y53-6076", "$x$") stand alone and are never joined, so part numbers and values
 * stay as printed. A hyphenated word is known when the word test knows it whole or every part. Opening punctuation may
 * only start a joined word and closing punctuation only end one.
 *
 * <p><b>Clauses.</b> Tokens are read in clauses: up to and including a token whose closing
 * punctuation holds one of {@code , . ; : ! ?}, and at most to the end of a line. A clause that
 * cannot be read stops only itself.
 *
 * <p><b>Readings.</b> A reading splits a clause into groups of neighbouring tokens. A group of two
 * or more tokens is valid when its letters, joined, pass the word test. A single token is valid
 * when it passes the word test, stands alone (digits and markup), or has at least
 * {@link Settings#minStandalone()} letters: an unknown long token is a name or a term, and is
 * counted as unknown. A token of up to three letters that fails the word test ("ng", "rti") is a
 * fragment and must be joined. Of all valid readings, those with the fewest unknown tokens are kept:
 * "rel ieve" is a valid reading ("rel" is a dictionary word, "ieve" an unknown token) and
 * "relieve" has no unknown token, so it wins.
 *
 * <p><b>Ambiguity.</b> Among the kept readings, the one with the most words (spaces removed only
 * where needed) and the one with the fewest are compared. Where they agree, that reading is used.
 * Where they differ and the reading with the most words leaves the tokens as printed ("a part",
 * "in to"), they stay as printed, unless the document uses the joined word more often than the
 * rarest printed one ("ope rate": "operate" over "ope"). Where they differ otherwise ("O pe
 * rati ng": "Ope rating" or "Operating"; "b e a t": "be at" or "beat"), the document's vocabulary
 * decides: the reading whose rarest word the document uses more often wins. When the document uses
 * neither, a reading that makes the whole span one word of {@value #LONG_WORD} letters or more wins
 * ("fol lowi ng" is "following", not "fol lowing"). Otherwise the span is left as printed and
 * reported ("b e a t"), because a membership test cannot choose.
 *
 * <p><b>Unresolved.</b> A fragment that joins into no known word (often in a name: "Pe te rb il t")
 * is left as printed together with the words joined next to it, which were joined around a piece
 * that fits nowhere and are a guess. The rest of the clause is repaired, and the fragments are
 * reported so a reviewer can add the name to the project's words.
 *
 * <p><b>Punctuation.</b> In a repaired clause, a token of closing punctuation only (",", ".") is
 * attached to the word or closing parenthesis before it, and "(" or "[" alone to the word after it ("( D E F )" becomes
 * "(DEF)" when DEF is a known word).
 */
public final class LetterSpacing {

    /**
     * @param fragmentShare a text is letter-spaced when at least this share of its words are fragments
     * @param minWords      ... and it has at least this many words; shorter texts are repaired only
     *                      in a letter-spaced document
     * @param maxJoin       most tokens joined into one word
     * @param minStandalone fewest letters an unknown token needs to stand alone
     * @param documentShare a document is letter-spaced when at least this share of its texts of
     *                      {@code minWords} words or more are letter-spaced; then every text with
     *                      a fragment is repaired, headings and short list items included
     */
    public record Settings(double fragmentShare, int minWords, int maxJoin, int minStandalone, double documentShare) {

        public static final Settings DEFAULTS = new Settings(0.25, 8, 10, 4, 0.3);

        public Settings {
            if (!(fragmentShare > 0 && fragmentShare <= 1)) {
                throw new IllegalArgumentException("fragment-share must be above 0 and at most 1: " + fragmentShare);
            }
            if (minWords < 1) {
                throw new IllegalArgumentException("min-words must be at least 1: " + minWords);
            }
            if (maxJoin < 2 || maxJoin > 32) {
                throw new IllegalArgumentException("max-join must be 2 to 32: " + maxJoin);
            }
            if (minStandalone < 2) {
                throw new IllegalArgumentException("min-standalone must be at least 2: " + minStandalone);
            }
            if (!(documentShare > 0 && documentShare <= 1)) {
                throw new IllegalArgumentException("document-share must be above 0 and at most 1: " + documentShare);
            }
        }
    }

    /** Words and fragments of one text, for the gate. */
    /**
     * @param splits neighbouring pieces that join into a known word that at least one of them is not
     *               ("Mai ntenance": "Mai" is a word, "ntenance" is not, "Maintenance" is). A split
     *               without a fragment: both pieces are long enough to pass for words or names
     */
    public record Counts(int words, int fragments, int splits) {

        public Counts(int words, int fragments) {
            this(words, fragments, 0);
        }

        /** Letter-spaced on its own: enough words, and enough of them fragments. */
        public boolean spaced(Settings s) {
            return words >= s.minWords() && fragments >= s.fragmentShare() * words;
        }

        /**
         * Whether the text is repaired: letter-spaced on its own, or, in a letter-spaced document, any
         * fragment or split ("Noise Control System - Mai ntenance Log" has no fragment).
         */
        public boolean gated(Settings s, boolean documentSpaced) {
            return spaced(s) || (documentSpaced && (fragments > 0 || splits > 0));
        }

        /** Whether anything in the text looks spaced: a fragment or a split. */
        public boolean pieces() {
            return fragments > 0 || splits > 0;
        }
    }

    /**
     * The text after the repair, and the clauses that changed or could not be read.
     *
     * @param undecided spans whose reading was not settled by the word test alone: left as printed
     *                  as ambiguous or unread, or read with the document's vocabulary. Their words are
     *                  no evidence for that vocabulary.
     */
    public record Result(String text, List<SpacedClause> clauses, List<String> undecided) {

        public Result {
            clauses = List.copyOf(clauses);
            undecided = List.copyOf(undecided);
        }
    }

    /** Fragments are this long at most. */
    static final int MAX_FRAGMENT = 3;
    /**
     * An ambiguous span neither reading of which the document uses elsewhere is read as one word
     * when that word has at least this many letters ("fol lowi ng" as "following", not "fol
     * lowing"); "a fi re" (afire, a fire) and "b e a t" stay as printed.
     */
    static final int LONG_WORD = 6;
    /** Letters in an abbreviation printed spaced ("D P F"), at most. */
    static final int MAX_SPACED_ABBREVIATION = 5;
    /**
     * Units of measure printed in manuals, lower case. Each stands alone at no cost and is no
     * fragment, so "40,000 km" is neither repaired nor reported.
     */
    static final Set<String> UNITS = Set.of("km", "mm", "cm", "kg", "lb", "lbs", "psi", "kpa", "rpm", "mph", "kph",
            "ft", "nm", "hp", "kw", "ml", "qt", "gal", "oz", "vdc", "vac", "amp", "kmh", "bar");

    /**
     * Function words of French and Spanish that English does not use, lower case: the sign of a text
     * in another language, which the repair leaves alone (bilingual manuals print French and Spanish
     * sections, whose short words the English dictionary does not know).
     */
    static final Set<String> OTHER_LANGUAGE_WORDS = Set.of("le", "les", "des", "du", "et", "ou", "une", "que", "qui",
            "ne", "pas", "sur", "pour", "avec", "dans", "est", "sont", "ce", "se", "au", "aux", "par", "à", "de", "la",
            "en", "el", "los", "las", "del", "y", "una", "por", "para", "con", "es", "lo", "su", "sus", "al");

    /** A text is in another language when at least this many of its words are such function words ... */
    static final int OTHER_LANGUAGE_MIN_WORDS = 2;
    /** ... and they are at least this share of its words. */
    static final double OTHER_LANGUAGE_MIN_SHARE = 0.2;
    /** ... or accents, elisions and long function words are this share of its words of three letters or more. */
    static final double OTHER_LANGUAGE_STRONG_SHARE = 0.1;

    /** Cost of an unknown token standing alone. */
    private static final int UNKNOWN = 1;
    /** Cost of a piece no group holds: more than all unknown tokens a clause can have. */
    private static final int UNREAD = 1 << 20;

    static final String OPENING = "(\"'“‘*_[";
    static final String CLOSING = ")\"'”’*_],.;:!?";
    static final String CLAUSE_END = ",.;:!?";
    /** A token of only these is attached to the word before it. */
    static final String ATTACH_BEFORE = ",.;:!?)]";
    /** A token of only one of these is attached to the word after it. */
    static final String ATTACH_AFTER = "([";

    private LetterSpacing() {
    }

    /**
     * A token: its opening punctuation, its letters, its closing punctuation. Tokens that are not
     * letters only have an empty core and stand alone.
     *
     * @param tail every closing punctuation mark at the end, whether or not the token is joinable;
     *             decides where a clause ends
     */
    record Token(String raw, String lead, String core, String trail, String tail) {

        static Token of(String raw) {
            int s = 0;
            int e = raw.length();
            while (s < e && OPENING.indexOf(raw.charAt(s)) >= 0) {
                s++;
            }
            while (e > s && CLOSING.indexOf(raw.charAt(e - 1)) >= 0) {
                e--;
            }
            int t = raw.length();
            while (t > 0 && CLOSING.indexOf(raw.charAt(t - 1)) >= 0) {
                t--;
            }
            String tail = raw.substring(t);
            String core = raw.substring(s, e);
            return wordLike(core) ? new Token(raw, raw.substring(0, s), core, raw.substring(e), tail)
                    : new Token(raw, "", "", "", tail);
        }

        boolean joinable() {
            return !core.isEmpty();
        }

        boolean endsClause() {
            for (int i = 0; i < tail.length(); i++) {
                if (CLAUSE_END.indexOf(tail.charAt(i)) >= 0) {
                    return true;
                }
            }
            return false;
        }

        int letters() {
            return (int) core.codePoints().filter(Character::isLetter).count();
        }

        boolean fragment(Predicate<String> word) {
            return joinable() && letters() <= MAX_FRAGMENT && !known(core, word) && !unit();
        }

        /** A unit of measure ("km", "psi", "rpm"): a word of its own that the dictionary may lack. */
        boolean unit() {
            return UNITS.contains(core.toLowerCase(Locale.ROOT));
        }

        /** Capitals only, two letters or more ("SAE", "ABS"): an abbreviation, which may stand alone. */
        boolean abbreviation() {
            return letters() >= 2 && core.codePoints().noneMatch(Character::isLowerCase);
        }
    }

    /** Letters, with combining marks and apostrophes inside; starts and ends with a letter. */
    private static boolean wordLike(String s) {
        if (s.isEmpty()) {
            return false;
        }
        if (!Character.isLetter(s.codePointAt(0)) || !Character.isLetter(s.codePointBefore(s.length()))) {
            return false;
        }
        return s.codePoints().allMatch(c -> Character.isLetter(c) || c == '\'' || c == '’' || c == '-'
                || Character.getType(c) == Character.NON_SPACING_MARK
                || Character.getType(c) == Character.COMBINING_SPACING_MARK)
                && !s.contains("--");
    }

    /**
     * Whether a text is French or Spanish rather than English: at least
     * {@value #OTHER_LANGUAGE_MIN_WORDS} of its words, and {@value #OTHER_LANGUAGE_MIN_SHARE} of
     * them, are function words of those languages, or a word carries an accent English does not
     * use. Letter-spaced English rarely leaves such words: its pieces are parts of English words.
     */
    public static boolean otherLanguage(String text) {
        int words = 0;
        int foreign = 0;
        // Accents, elisions and long function words ("para", "pour"): letter-spaced English
        // never prints them, so they decide a spaced text whose pieces swell the word count.
        int strong = 0;
        int long3 = 0;
        for (String raw : text.split("\\s+")) {
            if (raw.isEmpty()) {
                continue;
            }
            Token t = Token.of(raw);
            String core = t.joinable() ? t.core() : raw;
            if (!t.joinable() && core.codePoints().noneMatch(Character::isLetter)) {
                continue;
            }
            words++;
            String lower = core.toLowerCase(Locale.ROOT);
            // "l'essieu", "d'abord", "n'est": the elided article is French too.
            int apostrophe = Math.max(lower.indexOf('\''), lower.indexOf('’'));
            if (OTHER_LANGUAGE_WORDS.contains(lower) || ACCENTED.matcher(lower).find()
                    || (apostrophe == 1 && "ldnjcsqm".indexOf(lower.charAt(0)) >= 0 && lower.length() > 2)) {
                foreign++;
                if (!OTHER_LANGUAGE_WORDS.contains(lower) || lower.length() >= 4) {
                    strong++;
                }
            }
            if (t.letters() >= 3) {
                long3++;
            }
        }
        return foreign >= OTHER_LANGUAGE_MIN_WORDS && foreign >= OTHER_LANGUAGE_MIN_SHARE * words
                || strong >= OTHER_LANGUAGE_MIN_WORDS && strong >= OTHER_LANGUAGE_STRONG_SHARE * long3;
    }

    /** Letters with accents French and Spanish print and English words do not. */
    private static final java.util.regex.Pattern ACCENTED = java.util.regex.Pattern.compile("[àâçéèêëîïôûùüÿœñáíóú]");

    /** Joinable tokens and fragments of a text. */
    public static Counts count(String text, Predicate<String> word) {
        int words = 0;
        int fragments = 0;
        int splits = 0;
        Token previous = null;
        for (String raw : text.split("\\s+")) {
            if (raw.isEmpty()) {
                continue;
            }
            Token t = Token.of(raw);
            if (t.joinable()) {
                words++;
                if (t.fragment(word)) {
                    fragments++;
                }
                if (previous != null && split(previous, t, word)) {
                    splits++;
                }
            }
            // Only pieces with nothing printed between them can be one word.
            previous = t.joinable() && t.trail().isEmpty() ? t : null;
        }
        return new Counts(words, fragments, splits);
    }

    /** Two neighbouring pieces that join into a known word that at least one of them is not. */
    private static boolean split(Token a, Token b, Predicate<String> word) {
        if (!b.lead().isEmpty() || known(a.core(), word) && known(b.core(), word)) {
            return false;
        }
        String joined = a.core() + b.core();
        return joined.length() <= WordTest.MAX_LENGTH && known(joined, word);
    }

    /** The letters-only words of a text, as they are printed: what a clean text adds to the document's words. */
    public static List<String> words(String text) {
        List<String> out = new ArrayList<>();
        for (String raw : text.split("\\s+")) {
            if (!raw.isEmpty()) {
                Token t = Token.of(raw);
                if (t.joinable()) {
                    out.add(t.core());
                }
            }
        }
        return out;
    }

    /**
     * Repairs one text. The caller has decided the text is letter-spaced ({@link Counts#gated}).
     *
     * @param elementIndex the element the text came from, for the clauses reported; -1 for a title
     */
    public static Result repair(String text, int elementIndex, Predicate<String> word, Settings settings) {
        return repair(text, elementIndex, word, settings, Map.of());
    }

    /**
     * @param vocabulary how often each word (lower case) occurs in the document's clean text and in
     *                   its unambiguous repairs; decides spans that read two ways
     */
    public static Result repair(String text, int elementIndex, Predicate<String> word, Settings settings,
                                Map<String, Integer> vocabulary) {
        return repair(text, elementIndex, word, settings, vocabulary, Map.of());
    }

    /**
     * @param decisions the project's readings of clauses, by {@link #clauseKey}: a clause with a
     *                  reading of the same letters takes it before any reading of its own and is
     *                  reported {@link SpacedClause.Outcome#DECIDED}
     */
    public static Result repair(String text, int elementIndex, Predicate<String> word, Settings settings,
                                Map<String, Integer> vocabulary, Map<String, String> decisions) {
        List<SpacedClause> clauses = new ArrayList<>();
        List<String> undecided = new ArrayList<>();
        String[] lines = text.split("\n", -1);
        StringBuilder out = new StringBuilder(text.length());
        for (int l = 0; l < lines.length; l++) {
            if (l > 0) {
                out.append('\n');
            }
            out.append(line(lines[l], elementIndex, word, settings, vocabulary, decisions, clauses, undecided));
        }
        return new Result(out.toString(), clauses, undecided);
    }

    // ---------------------------------------------------------------- one line

    private static String line(String line, int element, Predicate<String> word, Settings settings,
                               Map<String, Integer> vocabulary, Map<String, String> decisions,
                               List<SpacedClause> clauses, List<String> undecided) {
        // Tokens and the spaces between them, so spaces not removed are kept exactly as printed.
        List<String> raws = new ArrayList<>();
        List<String> gaps = new ArrayList<>();
        int i = 0;
        int n = line.length();
        int start = 0;
        while (start < n && line.charAt(start) == ' ') {
            start++;
        }
        String prefix = line.substring(0, start);
        i = start;
        while (i < n) {
            int e = i;
            while (e < n && line.charAt(e) != ' ') {
                e++;
            }
            List<String> parts = split(line.substring(i, e));
            for (int p = 0; p < parts.size() - 1; p++) {
                raws.add(parts.get(p));
                gaps.add("");
            }
            raws.add(parts.getLast());
            int g = e;
            while (g < n && line.charAt(g) == ' ') {
                g++;
            }
            gaps.add(line.substring(e, g));
            i = g;
        }
        if (raws.isEmpty()) {
            return line;
        }
        Token[] tokens = raws.stream().map(Token::of).toArray(Token[]::new);

        StringBuilder out = new StringBuilder(line.length()).append(prefix);
        int a = 0;
        while (a < tokens.length) {
            int b = a;
            while (b < tokens.length - 1 && !tokens[b].endsClause()) {
                b++;
            }
            b++;
            Clause c = decided(tokens, gaps, a, b, decisions);
            if (c == null) {
                c = clause(tokens, gaps, a, b, word, settings, vocabulary);
            }
            out.append(c.text());
            undecided.addAll(c.undecided());
            if (c.report() != null) {
                clauses.add(c.report().at(element));
            }
            out.append(gaps.get(b - 1));
            a = b;
        }
        return out.toString();
    }

    private record Clause(String text, SpacedClause report, List<String> undecided) {
    }

    /**
     * The project's reading of the clause, when it has one that changes the clause and keeps its
     * letters; null otherwise. The table's check already refuses other letters; checking again here
     * keeps a decision from changing text even if it came from somewhere else.
     */
    private static @Nullable Clause decided(Token[] all, List<String> gaps, int a, int b, Map<String, String> decisions) {
        if (decisions.isEmpty()) {
            return null;
        }
        String original = join(all, gaps, a, b);
        String reading = decisions.get(clauseKey(original));
        if (reading == null || reading.equals(original) || !sameLetters(original, reading)) {
            return null;
        }
        return new Clause(reading, new SpacedClause(-1, original, reading, SpacedClause.Outcome.DECIDED, List.of(),
                List.of()), List.of());
    }

    /**
     * A clause as decisions are keyed: whitespace runs as one space, no space at either end. The
     * same printed clause, spaced a little differently by the reader, gets the same key.
     */
    public static String clauseKey(String clause) {
        return WHITESPACE.matcher(clause).replaceAll(" ").strip();
    }

    /** Whether two texts hold the same characters once all whitespace is removed: only spaces differ. */
    public static boolean sameLetters(String a, String b) {
        return WHITESPACE.matcher(a).replaceAll("").equals(WHITESPACE.matcher(b).replaceAll(""));
    }

    private static final java.util.regex.Pattern WHITESPACE = java.util.regex.Pattern.compile("\\s+");

    /**
     * A printed token cut at a slash between letters and at a hyphen on a word's edge, each a token
     * of its own with no space around it: "i n boa rd/outboa rd" joins "inboard" and "outboard",
     * "l ow- to" joins "low", "high -fri cti o n" joins "friction". The output keeps them unspaced.
     */
    static List<String> split(String raw) {
        List<String> parts = new ArrayList<>();
        int from = 0;
        for (int c = 0; c < raw.length(); c++) {
            char ch = raw.charAt(c);
            boolean letterBefore = c > 0 && Character.isLetter(raw.charAt(c - 1));
            boolean letterAfter = c + 1 < raw.length() && Character.isLetter(raw.charAt(c + 1));
            boolean cut = ch == '/' ? letterBefore || letterAfter
                    : ch == '-' && letterBefore != letterAfter;
            if (cut) {
                if (c > from) {
                    parts.add(raw.substring(from, c));
                }
                parts.add(String.valueOf(ch));
                from = c + 1;
            }
        }
        if (from < raw.length()) {
            parts.add(raw.substring(from));
        }
        return parts.isEmpty() ? List.of(raw) : parts;
    }

    // ---------------------------------------------------------------- one clause

    private static Clause clause(Token[] all, List<String> gaps, int a, int b, Predicate<String> word,
                                 Settings settings, Map<String, Integer> vocabulary) {
        int n = b - a;
        String original = join(all, gaps, a, b);
        int k = settings.maxJoin();

        // cost[i][len]: -1 not a group; 0 a known word or a token that stands alone; UNKNOWN an
        // unknown token of minStandalone letters or more; UNREAD a piece no group can hold, kept
        // only so the rest of the clause still has a reading.
        int[][] cost = new int[n][k + 1];
        // How much the document uses each known word: the last tie-break between readings with the
        // same cost and word count ("an d in" read as "and in", not "an din").
        double[][] score = new double[n][k + 1];
        for (int[] row : cost) {
            Arrays.fill(row, -1);
        }
        for (int i = 0; i < n; i++) {
            Token t = all[a + i];
            if (!t.joinable()) {
                cost[i][1] = 0;
                continue;
            }
            if (known(t.core(), word) || t.unit()) {
                cost[i][1] = 0;
                score[i][1] = score(t.core(), vocabulary);
            } else if (t.letters() >= settings.minStandalone() || t.abbreviation() || label(all, a + i, a, b)) {
                cost[i][1] = UNKNOWN;
            } else {
                cost[i][1] = UNREAD;
            }
            if (!t.trail().isEmpty()) {
                continue;
            }
            StringBuilder joined = new StringBuilder(t.core());
            boolean crossed = false;
            for (int len = 2; len <= k && i + len <= n; len++) {
                Token next = all[a + i + len - 1];
                // A line-end hyphen printed on its own ("e n - gaged", "d iffe re n - ti a l"): the
                // group may cross one, once letters stand on both sides; it never ends a group.
                if (!crossed && lineHyphen(next) && i + len < n && all[a + i + len].joinable()
                        && all[a + i + len].lead().isEmpty()) {
                    crossed = true;
                    continue;
                }
                if (!next.joinable() || !next.lead().isEmpty()) {
                    break;
                }
                joined.append(next.core());
                if (joined.length() > WordTest.MAX_LENGTH) {
                    break;
                }
                // A unit spaced apart ("L b", "N m") joins as a unit.
                if (crossed) {
                    // Across a hyphen only a long known word: "in - to" is two words, "en - gaged" one.
                    if (joined.length() >= LONG_WORD && word.test(joined.toString())) {
                        cost[i][len] = 0;
                        score[i][len] = score(joined.toString(), vocabulary);
                    }
                } else if (known(joined.toString(), word) || UNITS.contains(joined.toString().toLowerCase(Locale.ROOT))) {
                    cost[i][len] = 0;
                    score[i][len] = score(joined.toString(), vocabulary);
                } else if (spacedAbbreviation(all, a + i, a + i + len)) {
                    cost[i][len] = UNKNOWN;
                }
                if (!next.trail().isEmpty()) {
                    break;
                }
            }
        }

        // Two shortest-path passes over the same graph: the lowest cost (fewest unread pieces, then
        // fewest unknown tokens) first, then the most words (spaces removed only where needed) and
        // the fewest words.
        long[] costMost = filled(n + 1);
        int[] wordsMost = new int[n + 1];
        double[] scoreMost = new double[n + 1];
        double[] scoreFewest = new double[n + 1];
        int[] backMost = new int[n + 1];
        long[] costFewest = filled(n + 1);
        int[] wordsFewest = new int[n + 1];
        int[] backFewest = new int[n + 1];
        costMost[0] = 0;
        costFewest[0] = 0;
        for (int i = 0; i < n; i++) {
            for (int len = 1; len <= k && i + len <= n; len++) {
                if (cost[i][len] < 0) {
                    continue;
                }
                int j = i + len;
                long c = costMost[i] + cost[i][len];
                int w = wordsMost[i] + 1;
                double sc = scoreMost[i] + score[i][len];
                if (c < costMost[j] || (c == costMost[j] && (w > wordsMost[j]
                        || (w == wordsMost[j] && sc > scoreMost[j])))) {
                    costMost[j] = c;
                    wordsMost[j] = w;
                    scoreMost[j] = sc;
                    backMost[j] = i;
                }
                c = costFewest[i] + cost[i][len];
                w = wordsFewest[i] + 1;
                sc = scoreFewest[i] + score[i][len];
                if (c < costFewest[j] || (c == costFewest[j] && (w < wordsFewest[j]
                        || (w == wordsFewest[j] && sc > scoreFewest[j])))) {
                    costFewest[j] = c;
                    wordsFewest[j] = w;
                    scoreFewest[j] = sc;
                    backFewest[j] = i;
                }
            }
        }

        boolean[] cutMost = cuts(backMost, n);
        boolean[] cutFewest = cuts(backFewest, n);
        List<String> undecided = new ArrayList<>();
        List<int[]> groups = new ArrayList<>();
        // Tokens left as printed: ambiguous spans, and the pieces around an unread one.
        boolean[] asPrinted = new boolean[n];
        List<int[]> spanRanges = new ArrayList<>();
        int p = 0;
        while (p < n) {
            int q = p + 1;
            while (!(cutMost[q] && cutFewest[q])) {
                q++;
            }
            boolean same = true;
            boolean mostKeepsTokens = true;
            for (int m = p + 1; m < q; m++) {
                same &= cutMost[m] == cutFewest[m];
                mostKeepsTokens &= cutMost[m];
            }
            boolean[] chosen;
            if (same) {
                chosen = cutMost;
            } else if (mostKeepsTokens) {
                // Printed as words already ("a part", "ope rate"): kept, unless the document uses the
                // joined word more than the rarest printed one ("operate" over "ope").
                chosen = rarest(all, a, p, q, cutFewest, vocabulary) > rarest(all, a, p, q, cutMost, vocabulary)
                        ? cutFewest : cutMost;
                undecided.add(join(all, gaps, a + p, a + q));
            } else {
                chosen = choose(all, a, p, q, cutMost, cutFewest, vocabulary);
                undecided.add(join(all, gaps, a + p, a + q));
            }
            if (chosen != null) {
                int g = p;
                for (int m = p + 1; m <= q; m++) {
                    if (chosen[m]) {
                        groups.add(new int[]{g, m});
                        g = m;
                    }
                }
            } else {
                for (int m = p; m < q; m++) {
                    groups.add(new int[]{m, m + 1});
                    asPrinted[m] = true;
                }
                spanRanges.add(new int[]{p, q});
            }
            p = q;
        }

        // An unread piece takes the joined words next to it with it: they were joined around a
        // piece that fits nowhere, so they are a guess ("Pe te rb il t" read as "Pete rb il t").
        Set<String> fragments = new LinkedHashSet<>();
        boolean unread = false;
        for (int g = 0; g < groups.size(); g++) {
            // A piece of an ambiguous span was read in both readings; it is printed as it is already.
            if (!unreadGroup(groups.get(g), cost) || asPrinted[groups.get(g)[0]]) {
                continue;
            }
            unread = true;
            // The zone is the run of unread pieces and the one short joined word on each side of
            // it. A long word ("transmission") is no chance join, and in a fully spaced line every
            // word is a joined one: taking them all would leave the whole line as printed.
            int from = g;
            while (from > 0 && unreadGroup(groups.get(from - 1), cost)) {
                from--;
            }
            if (from > 0 && shortJoined(groups.get(from - 1), all, a)) {
                from--;
            }
            int to = g;
            while (to + 1 < groups.size() && unreadGroup(groups.get(to + 1), cost)) {
                to++;
            }
            if (to + 1 < groups.size() && shortJoined(groups.get(to + 1), all, a)) {
                to++;
            }
            int first = groups.get(from)[0];
            int last = groups.get(to)[1];
            if (!asPrinted[first]) {
                spanRanges.add(new int[]{first, last});
                undecided.add(join(all, gaps, a + first, a + last));
            }
            for (int m = first; m < last; m++) {
                asPrinted[m] = true;
                if (all[a + m].fragment(word)) {
                    fragments.add(all[a + m].core());
                }
            }
        }
        List<int[]> kept = new ArrayList<>();
        for (int[] g : groups) {
            if (asPrinted[g[0]] && g[1] - g[0] > 1) {
                for (int m = g[0]; m < g[1]; m++) {
                    kept.add(new int[]{m, m + 1});
                }
            } else {
                kept.add(g);
            }
        }
        spanRanges.sort((x, y) -> Integer.compare(x[0], y[0]));
        List<String> spans = new ArrayList<>();
        for (int[] r : spanRanges) {
            spans.add(join(all, gaps, a + r[0], a + r[1]));
        }

        String repaired = assemble(all, gaps, a, kept);
        if (repaired.equals(original) && spans.isEmpty()) {
            return new Clause(original, null, undecided);
        }
        SpacedClause.Outcome outcome = unread ? SpacedClause.Outcome.UNRESOLVED
                : spans.isEmpty() ? SpacedClause.Outcome.REPAIRED : SpacedClause.Outcome.AMBIGUOUS;
        return new Clause(repaired, new SpacedClause(-1, original, repaired, outcome, spans, List.copyOf(fragments)),
                undecided);
    }

    /**
     * The reading of an ambiguous span whose words the document uses more: each reading scores the
     * count of its rarest word, and the higher score wins. "O pe rati ng" reads "Ope rating" or
     * "Operating"; a manual that prints "operating" a hundred times and "ope" never takes
     * "Operating". Without a winner, one long word ({@link #LONG_WORD}) wins over pieces the
     * document never uses. Null otherwise: the span stays as printed.
     */
    private static boolean[] choose(Token[] all, int a, int p, int q, boolean[] cutMost, boolean[] cutFewest,
                                    Map<String, Integer> vocabulary) {
        int most = rarest(all, a, p, q, cutMost, vocabulary);
        int fewest = rarest(all, a, p, q, cutFewest, vocabulary);
        if (most != fewest) {
            return most > fewest ? cutMost : cutFewest;
        }
        // Neither is seen elsewhere in the document, typically because the word is spaced the same
        // way wherever it occurs ("fol lowi ng"). One long known word read across the pieces is
        // then taken: pieces lining up into a word of LONG_WORD letters by chance is rare, while
        // short words such as "fol" and "ope" are exactly what fragments happen to spell.
        if (most == 0 && longWord(all, a, p, q, cutFewest)) {
            return cutFewest;
        }
        return null;
    }

    /**
     * Whether the word test knows a word; a hyphenated one ("anti-lock", "lock-up") when it knows
     * it whole or knows every part.
     */
    static boolean known(String word, Predicate<String> test) {
        if (test.test(word)) {
            return true;
        }
        if (word.indexOf('-') < 0) {
            return false;
        }
        for (String part : word.split("-", -1)) {
            if (part.isEmpty() || !test.test(part)) {
                return false;
            }
        }
        return true;
    }

    private static double score(String word, Map<String, Integer> vocabulary) {
        return Math.log1p(vocabulary.getOrDefault(word.toLowerCase(Locale.ROOT), 0));
    }

    /** Whether the span is one word of at least {@link #LONG_WORD} letters in this reading. */
    private static boolean longWord(Token[] all, int a, int p, int q, boolean[] cut) {
        for (int m = p + 1; m < q; m++) {
            if (cut[m]) {
                return false;
            }
        }
        int letters = 0;
        for (int m = p; m < q; m++) {
            letters += all[a + m].letters();
        }
        return letters >= LONG_WORD;
    }

    private static int rarest(Token[] all, int a, int p, int q, boolean[] cut, Map<String, Integer> vocabulary) {
        int rarest = Integer.MAX_VALUE;
        StringBuilder w = new StringBuilder();
        for (int m = p; m < q; m++) {
            w.append(all[a + m].core());
            if (cut[m + 1]) {
                if (!w.isEmpty()) {
                    rarest = Math.min(rarest, vocabulary.getOrDefault(w.toString().toLowerCase(Locale.ROOT), 0));
                }
                w.setLength(0);
            }
        }
        return rarest == Integer.MAX_VALUE ? 0 : rarest;
    }

    private static boolean unreadGroup(int[] g, int[][] cost) {
        return g[1] - g[0] == 1 && cost[g[0]][1] == UNREAD;
    }

    /**
     * A single letter with no word on one side: a unit or a label after a number or a symbol
     * ("20 ° F", "950 N.", "3432A-0032 R"), or a list marker at the start of a line ("b."). It may
     * stand alone; a reading that joins it into a word still costs less.
     */
    private static boolean label(Token[] all, int i, int a, int b) {
        if (all[i].letters() != 1) {
            return false;
        }
        if (i > a && endsWithApostrophe(all[i - 1].raw())) {
            // "operator' s", "don ' t": the end of a word split at its apostrophe.
            return true;
        }
        return i == a || !all[i - 1].joinable() || i + 1 == b || !all[i + 1].joinable();
    }

    /**
     * Capitals of one or two letters each, {@value #MAX_SPACED_ABBREVIATION} letters at most in
     * all: an abbreviation printed spaced ("D P F", "E L ST", "P L C"). It joins at the cost of
     * one unknown word; known words read across the same pieces still cost less ("A I" stays).
     */
    private static boolean spacedAbbreviation(Token[] all, int from, int to) {
        int letters = 0;
        for (int m = from; m < to; m++) {
            Token t = all[m];
            if (t.letters() > 2 || !t.abbreviation() && t.letters() != 1
                    || t.core().codePoints().anyMatch(Character::isLowerCase)) {
                return false;
            }
            letters += t.letters();
        }
        return letters <= MAX_SPACED_ABBREVIATION;
    }

    private static boolean endsWithApostrophe(String raw) {
        return raw.endsWith("'") || raw.endsWith("’");
    }

    /** A hyphen standing alone, as a line-end hyphen is printed in letter-spaced text. */
    private static boolean lineHyphen(Token t) {
        return t.raw().equals("-");
    }

    /** Joined from pieces into a word shorter than {@link #LONG_WORD} letters ("Pete"). */
    private static boolean shortJoined(int[] g, Token[] all, int a) {
        if (g[1] - g[0] < 2) {
            return false;
        }
        int letters = 0;
        for (int m = g[0]; m < g[1]; m++) {
            letters += all[a + m].letters();
        }
        return letters < LONG_WORD;
    }

    private static boolean[] cuts(int[] back, int n) {
        boolean[] cut = new boolean[n + 1];
        for (int j = n; j > 0; j = back[j]) {
            cut[j] = true;
        }
        cut[0] = true;
        return cut;
    }

    /** The groups joined, the spaces between groups kept, lone punctuation attached. */
    private static String assemble(Token[] all, List<String> gaps, int a, List<int[]> groups) {
        List<String> pieces = new ArrayList<>(groups.size());
        List<String> between = new ArrayList<>(groups.size());
        for (int[] g : groups) {
            StringBuilder piece = new StringBuilder();
            for (int m = g[0]; m < g[1]; m++) {
                // The line-end hyphen a joined word crossed is dropped with the spaces.
                if (m > g[0] && m < g[1] - 1 && lineHyphen(all[a + m])) {
                    continue;
                }
                piece.append(all[a + m].raw());
            }
            pieces.add(piece.toString());
            between.add(gaps.get(a + g[1] - 1));
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < pieces.size(); i++) {
            out.append(pieces.get(i));
            if (i + 1 < pieces.size() && !attached(pieces.get(i), pieces.get(i + 1))) {
                out.append(between.get(i));
            }
        }
        return out.toString();
    }

    /** Whether the space between two pieces goes: "e ng i n e ." and "( DEF" lose it. */
    private static boolean attached(String left, String right) {
        int end = left.codePointBefore(left.length());
        boolean closes = right.chars().allMatch(c -> ATTACH_BEFORE.indexOf(c) >= 0)
                && (Character.isLetter(end) || end == ')');
        boolean opens = left.length() == 1 && ATTACH_AFTER.indexOf(left.charAt(0)) >= 0
                && Character.isLetter(right.codePointAt(0));
        return closes || opens;
    }

    private static String join(Token[] all, List<String> gaps, int from, int to) {
        StringBuilder out = new StringBuilder();
        for (int m = from; m < to; m++) {
            out.append(all[m].raw());
            if (m + 1 < to) {
                out.append(gaps.get(m));
            }
        }
        return out.toString();
    }

    private static long[] filled(int size) {
        long[] a = new long[size];
        Arrays.fill(a, Long.MAX_VALUE);
        return a;
    }
}
