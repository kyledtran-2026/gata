package net.peaxy.gata.intake.extraction.structure;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Repairs letter-spaced text across a document's section tree ({@link LetterSpacing} does one text).
 *
 * <p>Three passes over the text fields ({@link TextFields}):
 *
 * <ol>
 * <li><b>Words.</b> The document's own names and terms are collected from its clean texts (texts
 *     with no fragment): words the word test does not know, of {@value #MIN_DOCUMENT_WORD_LENGTH}
 *     letters or more, seen at least {@value #MIN_DOCUMENT_WORD_COUNT} times. A name printed
 *     cleanly somewhere (a title page, a running header) then joins where it is spaced ("Pe te rb
 *     il t" with "Peterbilt" on the cover). Twice keeps a stray misreading out. Then the document is letter-spaced when at least
 *     {@link LetterSpacing.Settings#documentShare()} of its texts with
 *     {@link LetterSpacing.Settings#minWords()} words or more are letter-spaced.</li>
 * <li><b>Vocabulary.</b> Every text is read once without deciding ambiguous spans, and the
 *     known words of the result are counted: how often the document itself uses "operating",
 *     "rating" or "ope".</li>
 * <li><b>Repairing.</b> A text is repaired when it is letter-spaced on its own, or has any
 *     fragment in a letter-spaced document, so a short heading of such a document ("D iesel
 *     Exhaust F l u id") is repaired too while a clean document's stray "x" is not. A span that
 *     reads two ways takes the reading the vocabulary favours ({@link LetterSpacing}).</li>
 * </ol>
 *
 * <p>Texts in another language ({@link LetterSpacing#otherLanguage}, the French and Spanish
 * sections of bilingual manuals) are left out of every pass: their short words are no English
 * fragments.
 *
 * <p>The project's spacing decisions (readings stored per clause, {@link LetterSpacing#clauseKey})
 * are applied in the vocabulary pass and in the repair, so a decided clause's words also count as
 * evidence for the spans around it.
 *
 * <p>Runs before {@link TextRepair}: a hyphen split such as "STA- TOR" is a candidate only between
 * whole words, which letter-spaced text does not have.
 */
public final class LetterSpacingRepair {

    /** A clean word must appear this often to count as the document's own. */
    static final int MIN_DOCUMENT_WORD_COUNT = 2;
    /** Shortest document word: shorter pieces are too often fragments themselves. */
    static final int MIN_DOCUMENT_WORD_LENGTH = 5;

    /**
     * @param documentSpaced whether the document as a whole is letter-spaced
     * @param texts          text fields read
     * @param gated          text fields repaired
     * @param documentWords  words taken from the document's clean texts
     * @param decided        clauses that took the project's stored reading
     */
    public record Summary(boolean documentSpaced, int texts, int gated, int documentWords, long repaired,
                          long ambiguous, long unresolved, int otherLanguage, long decided) {

        public static final Summary NONE = new Summary(false, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    /** The repaired tree, the clauses reported in document order, and the counts. */
    public record Result(Section root, List<SpacedClause> clauses, Summary summary) {

        public Result {
            clauses = List.copyOf(clauses);
        }
    }

    private LetterSpacingRepair() {
    }

    public static Result repair(Section root, WordTest test, LetterSpacing.Settings settings) {
        return repair(root, test, settings, Map.of());
    }

    /** @param decisions the project's readings of clauses, by {@link LetterSpacing#clauseKey} */
    public static Result repair(Section root, WordTest test, LetterSpacing.Settings settings,
                                Map<String, String> decisions) {
        List<String> texts = new ArrayList<>();
        int[] otherLanguage = {0};
        TextFields.map(root, (text, element) -> {
            if (text.isBlank()) {
                return text;
            }
            // A French or Spanish section is not English letter-spaced text: it is not repaired, and
            // it counts neither toward the document gate nor toward the document's words.
            if (LetterSpacing.otherLanguage(text)) {
                otherLanguage[0]++;
            } else {
                texts.add(text);
            }
            return text;
        });

        Set<String> own = documentWords(texts, test);
        Set<String> words = new HashSet<>(test.documentWords());
        words.addAll(own);
        WordTest full = test.withDocumentWords(words);

        int long_ = 0;
        int spaced = 0;
        for (String text : texts) {
            LetterSpacing.Counts c = LetterSpacing.count(text, full);
            if (c.words() >= settings.minWords()) {
                long_++;
                spaced += c.spaced(settings) ? 1 : 0;
            }
        }
        boolean documentSpaced = long_ > 0 && spaced >= settings.documentShare() * long_;

        Map<String, Integer> vocabulary = vocabulary(texts, full, settings, documentSpaced, decisions);

        List<SpacedClause> clauses = new ArrayList<>();
        int[] gated = {0};
        Section repaired = TextFields.map(root, (text, element) -> {
            if (text.isBlank() || LetterSpacing.otherLanguage(text)
                    || !LetterSpacing.count(text, full).gated(settings, documentSpaced)) {
                return text;
            }
            gated[0]++;
            LetterSpacing.Result r = LetterSpacing.repair(text, element, full, settings, vocabulary, decisions);
            clauses.addAll(r.clauses());
            return r.text();
        });
        Summary summary = new Summary(documentSpaced, texts.size(), gated[0], own.size(),
                count(clauses, SpacedClause.Outcome.REPAIRED), count(clauses, SpacedClause.Outcome.AMBIGUOUS),
                count(clauses, SpacedClause.Outcome.UNRESOLVED), otherLanguage[0],
                count(clauses, SpacedClause.Outcome.DECIDED));
        return new Result(repaired, clauses, summary);
    }

    /**
     * How often each known word (lower case) occurs once the texts are read without deciding any
     * ambiguous span: clean texts as printed, letter-spaced texts as repaired, without the spans
     * left as printed. The last pass decides an ambiguous span by these counts.
     */
    static Map<String, Integer> vocabulary(List<String> texts, WordTest test, LetterSpacing.Settings settings,
                                           boolean documentSpaced) {
        return vocabulary(texts, test, settings, documentSpaced, Map.of());
    }

    static Map<String, Integer> vocabulary(List<String> texts, WordTest test, LetterSpacing.Settings settings,
                                           boolean documentSpaced, Map<String, String> decisions) {
        Map<String, Integer> counts = new HashMap<>();
        for (String text : texts) {
            String read = text;
            if (LetterSpacing.count(text, test).gated(settings, documentSpaced)) {
                LetterSpacing.Result r = LetterSpacing.repair(text, -1, test, settings, Map.of(), decisions);
                read = r.text();
                // Spans the word test alone could not settle are no evidence: "maxi m u m" left
                // as printed would count "maxi" for the reading it competes with.
                for (String span : r.undecided()) {
                    read = read.replaceFirst(Pattern.quote(span), " ");
                }
            }
            for (String w : LetterSpacing.words(read)) {
                if (test.test(w)) {
                    counts.merge(w.toLowerCase(Locale.ROOT), 1, Integer::sum);
                }
            }
        }
        return counts;
    }

    /**
     * Names and terms of the texts without fragments or splits: words the dictionary and the project lack, of
     * {@value #MIN_DOCUMENT_WORD_LENGTH} letters or more, lower case, seen often enough. Known words
     * need no help, and shorter unknown pieces ("stan dard", "WARN ING") are as often fragments of a
     * spaced heading as words.
     */
    static Set<String> documentWords(List<String> texts, WordTest test) {
        Map<String, Integer> counts = new HashMap<>();
        for (String text : texts) {
            // A text with spaced pieces is no source of names: "ntenance" from "Mai ntenance" is not one.
            if (LetterSpacing.count(text, test).pieces()) {
                continue;
            }
            for (String w : LetterSpacing.words(text)) {
                if (w.codePointCount(0, w.length()) >= MIN_DOCUMENT_WORD_LENGTH && w.length() <= WordTest.MAX_LENGTH
                        && !test.test(w)) {
                    counts.merge(w.toLowerCase(Locale.ROOT), 1, Integer::sum);
                }
            }
        }
        Set<String> out = new HashSet<>();
        counts.forEach((w, n) -> {
            if (n >= MIN_DOCUMENT_WORD_COUNT) {
                out.add(w);
            }
        });
        return out;
    }

    private static long count(List<SpacedClause> clauses, SpacedClause.Outcome outcome) {
        return clauses.stream().filter(c -> c.outcome() == outcome).count();
    }
}
