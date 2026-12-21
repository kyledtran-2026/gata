package net.peaxy.gata.intake.extraction.structure;

import org.assertj.core.api.PredicateAssert;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

class WordTestTest {

    /** A stand-in dictionary with the entries that matter: short abbreviations and a proper noun. */
    private static final Set<String> DICTIONARY = Set.of("engine", "weather", "ca", "co", "ti", "e", "n", "Paris",
            "con", "rel");

    private final WordTest test = new WordTest(DICTIONARY::contains, Set.of("peterbilt"), Set.of("stator"));

    @Test
    void dictionaryWordsPass() {
        words(test).accepts("engine", "weather", "con", "rel");
        words(test).rejects("ectri", "ieve", "dition");
    }

    @Test
    void shortDictionaryEntriesAreFragmentsNotWords() {
        // The dictionary lists them, but in letter-spaced text they are pieces of "electrical" and "engine".
        words(test).rejects("ca", "co", "ti", "e", "n", "el", "ng");
    }

    @Test
    void shortWordsPassFromTheFixedListInAnyCase() {
        words(test).accepts("a", "I", "in", "In", "IN", "of", "to", "we");
        assertThat(WordTest.SHORT_WORDS).allMatch(w -> w.length() <= 2 && w.equals(w.toLowerCase()));
    }

    @Test
    void theDictionarySeesTheWordAsWritten() {
        words(test).accepts("Paris").rejects("paris", "PARIS-");
    }

    @Test
    void documentAndProjectWordsPassInAnyCase() {
        words(test).accepts("peterbilt", "Peterbilt", "PETERBILT", "stator", "STATOR");
    }

    @Test
    void emptyNullAndOverlongTokensAreNotWords() {
        assertThat(test.test(null)).isFalse();
        words(test).rejects("", "x".repeat(WordTest.MAX_LENGTH + 1));
        WordTest everything = new WordTest(w -> true, Set.of(), Set.of());
        words(everything).accepts("x".repeat(WordTest.MAX_LENGTH));
    }

    @Test
    void noneAcceptsOnlyTheShortWords() {
        words(WordTest.NONE).accepts("in", "a").rejects("engine", "peterbilt", "ca");
    }

    @Test
    void documentWordsAreAddedWithoutLosingTheRest() {
        WordTest withDocument = new WordTest(DICTIONARY::contains, Set.of(), Set.of("stator"))
                .withDocumentWords(Set.of("peterbilt"));
        words(withDocument).accepts("Peterbilt", "stator", "engine");
    }

    /** Typed as a Predicate, so AssertJ picks its predicate assertions rather than the ones for any object. */
    private static PredicateAssert<String> words(Predicate<String> test) {
        return assertThat(test);
    }
}
