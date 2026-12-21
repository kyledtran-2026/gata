package net.peaxy.gata.intake.extraction.structure;

import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Whether a token is a word, for the text repairs: the letter-spacing repair joins pieces only into
 * words this test accepts.
 *
 * <p>A word passes when it is in the spelling dictionary, among the document's own clean words, or
 * among the project's words. Words of one or two letters are the exception: they pass only when
 * they are in {@link #SHORT_WORDS}, whatever the dictionary says. The dictionary lists single
 * letters and short abbreviations ("e", "n", "ca", "ti", "co") as words, and those are exactly the
 * fragments a letter-spaced line is made of ("e ng i n e", "el ectri ca l").
 *
 * <p>The dictionary sees the word as written, so its capitalization rules hold: "Paris" passes and
 * "paris" does not, while "in", "In" and "IN" all pass. Document and project words are compared in
 * lower case, because the same name is printed in capitals in a heading and in title case in prose.
 *
 * <p>This type knows nothing of Hunspell or Spring, so the structure layer stays free of both; the
 * dictionary is a predicate supplied by {@code SpellingVocabulary}.
 *
 * @param dictionary    the spelling dictionary's test, given the word as written
 * @param documentWords the document's clean words, lower case
 * @param projectWords  the project's words a reviewer added, lower case
 */
public record WordTest(Predicate<String> dictionary, Set<String> documentWords, Set<String> projectWords)
        implements Predicate<String> {

    /**
     * The words of one or two letters that pass. Common function words only: every other short
     * dictionary entry is more often a fragment of a broken word than a word of its own.
     */
    public static final Set<String> SHORT_WORDS = Set.of(
            "a", "i", "am", "an", "as", "at", "be", "by", "do", "go", "he", "if", "in", "is",
            "it", "me", "my", "no", "of", "on", "or", "so", "to", "up", "us", "we");

    /** Longest word tested; anything longer is not a word but a run of joined pieces gone wrong. */
    public static final int MAX_LENGTH = 64;

    /** Only the short words pass: with it the letter-spacing repair joins nothing. */
    public static final WordTest NONE = new WordTest(word -> false, Set.of(), Set.of());

    public WordTest {
        documentWords = Set.copyOf(documentWords);
        projectWords = Set.copyOf(projectWords);
    }

    @Override
    public boolean test(String word) {
        if (word == null || word.isEmpty() || word.length() > MAX_LENGTH) {
            return false;
        }
        String lower = word.toLowerCase(Locale.ROOT);
        if (lower.codePointCount(0, lower.length()) <= 2) {
            return SHORT_WORDS.contains(lower);
        }
        return documentWords.contains(lower) || projectWords.contains(lower) || dictionary.test(word);
    }

    /** The same test with the document's clean words, which are known only once the document is read. */
    public WordTest withDocumentWords(Set<String> words) {
        return new WordTest(dictionary, words, projectWords);
    }
}
