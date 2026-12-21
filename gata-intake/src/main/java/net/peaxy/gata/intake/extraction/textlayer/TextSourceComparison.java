package net.peaxy.gata.intake.extraction.textlayer;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import net.peaxy.gata.intake.common.util.StringCleaner;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How two readings of one block compare: MinerU's text and PDFBox's text of the same box.
 *
 * <p>Both read the same text layer, so when the letters agree they differ only in where words
 * break, and PDFBox's text can replace MinerU's without changing a character, value, or part
 * number. Letters are compared after {@link StringCleaner#clean}, so ligatures, invisible
 * characters and look-alike hyphens and spaces count the same in both.
 */
public final class TextSourceComparison {

    /** Fewer characters than this from PDFBox means it found no text in the box. */
    static final int MIN_CHARACTERS = 3;

    // \w as Postgres reads it in the stage 0 query: letters, digits, underscore.
    private static final Pattern SINGLE_LETTER = Pattern.compile("(?<![\\p{L}\\p{N}_])[b-hj-zB-HJ-Z](?![\\p{L}\\p{N}_])");
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}_]+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern EDGE_PUNCTUATION = Pattern.compile("^\\p{P}+|\\p{P}+$");
    private static final Pattern LETTERS = Pattern.compile("\\p{L}+");
    /** One- and two-letter words that are words, not pieces: the short-word list of the word test. */
    static final Set<String> SHORT_WORDS = Set.of(
            "a", "i", "am", "an", "as", "at", "be", "by", "do", "go", "he", "if", "in", "is",
            "it", "me", "my", "no", "of", "on", "or", "so", "to", "up", "us", "we");
    /** A block shorter than this many words is too short to call letter-spaced. */
    static final int MIN_WORDS = 4;

    @Catalogued(name = "textLayerVerdict", description = "How PDFBox's reading of a block compares with MinerU's.")
    public enum Verdict implements CodedValue {
        SAME("Same", "The two readings are equal, apart from runs of whitespace."),
        SPACING("Spacing differs", "Same letters, digits and punctuation; only the word breaks differ."),
        DIFFERENT("Letters differ", "The readings have different characters: a box read wrongly, or a text layer that differs from what MinerU read."),
        EMPTY("No text layer", "PDFBox found no text in the box: a scanned page or a drawing.");

        private final String label;
        private final String description;

        Verdict(String label, String description) {
            this.label = label;
            this.description = description;
        }

        /** A verdict by name in any case; unknown text names the verdicts. */
        public static Verdict parse(String text) {
            for (Verdict v : values()) {
                if (v.name().equalsIgnoreCase(text.strip())) {
                    return v;
                }
            }
            throw new IllegalArgumentException("Unknown verdict '" + text + "'; use one of SAME, SPACING, DIFFERENT, EMPTY");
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

    private TextSourceComparison() {
    }

    public static Verdict compare(String mineru, String pdfbox) {
        String pdfLetters = letters(pdfbox);
        if (pdfLetters.length() < MIN_CHARACTERS) {
            return Verdict.EMPTY;
        }
        if (normalized(mineru).equals(normalized(pdfbox))) {
            return Verdict.SAME;
        }
        return letters(mineru).equals(pdfLetters) ? Verdict.SPACING : Verdict.DIFFERENT;
    }

    /**
     * The stage 0 query's rule: single letters other than "a" and "I" make up more than 3% of the
     * words, so the counts here and in the database agree.
     */
    public static boolean letterSpaced(String text) {
        int words = count(WORD.matcher(text));
        return words >= MIN_WORDS && count(SINGLE_LETTER.matcher(text)) * 100 > 3 * words;
    }

    /**
     * Pieces of broken words: tokens of one or two letters that are not a common short word ("ng",
     * "el", "n", "en" of "en gine"). The measure that decides between two readings with the same
     * letters, so a reading that splits a word in a new place is never preferred. Tokens with digits
     * do not count, so "4 -6" and "4-6" tie and the text layer's reading is taken.
     */
    public static int fragments(String text) {
        int n = 0;
        for (String token : WHITESPACE.split(text.strip())) {
            String bare = EDGE_PUNCTUATION.matcher(token).replaceAll("");
            if (bare.length() >= 1 && bare.length() <= 2 && LETTERS.matcher(bare).matches()
                    && !SHORT_WORDS.contains(bare.toLowerCase(Locale.ROOT))) {
                n++;
            }
        }
        return n;
    }

    static String normalized(String text) {
        return WHITESPACE.matcher(StringCleaner.clean(text)).replaceAll(" ").strip();
    }

    static String letters(String text) {
        return WHITESPACE.matcher(StringCleaner.clean(text)).replaceAll("");
    }

    private static int count(Matcher m) {
        int n = 0;
        while (m.find()) {
            n++;
        }
        return n;
    }
}
