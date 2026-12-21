package net.peaxy.gata.intake.extraction.spelling;

import net.peaxy.gata.intake.extraction.structure.WordTest;
import org.assertj.core.api.PredicateAssert;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

import java.util.Set;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * The en_US dictionary in the jar, loaded as the application loads it. No Spring context: the
 * dictionary takes a second to build, so it is built once for the class.
 *
 * <p>The expectations were checked against the same dictionary files with another Hunspell
 * implementation, so a failure here after changing the release or the Lucene version points at
 * that change.
 */
class SpellingVocabularyTest {

    private static SpellingVocabulary vocabulary;

    @BeforeAll
    static void load() {
        vocabulary = new SpellingVocabulary(new SpellingProperties("classpath:dictionaries/en_US"),
                new DefaultResourceLoader());
    }

    @Test
    void theWordsOfTheLetterSpacedExamplePass() {
        // MinerU's reading of the Peterbilt Trucks operator's manual, page 4-6, once joined.
        assertThat(vocabulary.spell("weather")).isTrue();
        for (String w : new String[]{"cold", "fast", "engine", "starting", "helps", "relieve", "loads",
                "electrical", "system", "cranking", "motor", "condition", "guidelines", "follow"}) {
            assertThat(vocabulary.spell(w)).as(w).isTrue();
        }
    }

    @Test
    void affixRulesCoverInflectedForms() {
        assertThat(vocabulary.spell("relieves")).isTrue();
        assertThat(vocabulary.spell("overheating")).isTrue();
        assertThat(vocabulary.spell("guidelines")).isTrue();
    }

    @Test
    void theFragmentsAreNotWords() {
        for (String w : new String[]{"weathe", "ectri", "ieve", "syste", "dition", "rti"}) {
            assertThat(vocabulary.spell(w)).as(w).isFalse();
        }
    }

    @Test
    void capitalizationIsCheckedAsHunspellDoes() {
        assertThat(vocabulary.spell("in")).isTrue();
        assertThat(vocabulary.spell("In")).isTrue();
        assertThat(vocabulary.spell("IN")).isTrue();
        assertThat(vocabulary.spell("Paris")).isTrue();
        assertThat(vocabulary.spell("paris")).as("a proper noun needs its capital").isFalse();
    }

    @Test
    void namesTheDictionaryLacksNeedTheDocumentOrTheProject() {
        assertThat(vocabulary.spell("Peterbilt")).isFalse();
        WordTest test = vocabulary.wordTest(Set.of("peterbilt"), Set.of());
        words(test).accepts("Peterbilt", "PETERBILT");
    }

    @Test
    void theWordTestRefusesShortDictionaryEntries() {
        // Hunspell accepts these; in letter-spaced text they are fragments.
        assertThat(vocabulary.spell("ca")).isTrue();
        assertThat(vocabulary.spell("n")).isTrue();
        WordTest test = vocabulary.wordTest(Set.of(), Set.of());
        words(test).rejects("ca", "n", "e", "co").accepts("in", "a", "engine");
    }

    @Test
    void blankAndOverlongWordsAreNotSpelled() {
        assertThat(vocabulary.spell(null)).isFalse();
        assertThat(vocabulary.spell(" ")).isFalse();
        assertThat(vocabulary.spell("a".repeat(WordTest.MAX_LENGTH + 1))).isFalse();
    }

    @Test
    void oneInstanceServesManyThreads() throws InterruptedException {
        String[] words = {"engine", "weather", "electrical", "Paris"};
        boolean[] ok = new boolean[16];
        Thread[] threads = new Thread[ok.length];
        for (int t = 0; t < threads.length; t++) {
            int id = t;
            threads[t] = Thread.ofVirtual().start(() -> {
                boolean all = true;
                for (int i = 0; i < 2_000; i++) {
                    all &= vocabulary.spell(words[i % words.length]) && !vocabulary.spell("ectri");
                }
                ok[id] = all;
            });
        }
        for (Thread thread : threads) {
            thread.join();
        }
        assertThat(ok).containsOnly(true);
    }

    @Test
    void aMissingDictionaryStopsStartup() {
        assertThatIllegalStateException()
                .isThrownBy(() -> new SpellingVocabulary(new SpellingProperties("classpath:dictionaries/xx_XX"),
                        new DefaultResourceLoader()))
                .withMessageContaining("classpath:dictionaries/xx_XX");
    }

    /** Typed as a Predicate, so AssertJ picks its predicate assertions rather than the ones for any object. */
    private static PredicateAssert<String> words(Predicate<String> test) {
        return assertThat(test);
    }
}
