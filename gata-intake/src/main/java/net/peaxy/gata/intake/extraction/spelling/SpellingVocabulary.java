package net.peaxy.gata.intake.extraction.spelling;

import net.peaxy.gata.intake.extraction.structure.WordTest;
import org.apache.lucene.analysis.hunspell.Dictionary;
import org.apache.lucene.analysis.hunspell.Hunspell;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.text.ParseException;
import java.util.List;
import java.util.Set;

/**
 * The spelling dictionary, loaded once at startup: answers whether a word is spelled correctly.
 *
 * <p>Lucene's {@link Hunspell} is a pure-Java implementation of Hunspell, so the dictionary's affix
 * rules apply: "relieves", "guidelines" and "overheating" pass without being listed, and
 * capitalization is checked as Hunspell does ("Paris" passes, "paris" does not). Only
 * {@link Hunspell#spell(String)} is used. Suggestions change letters, and a repair that changed
 * letters could turn a name into a word.
 *
 * <p>{@code Hunspell} is thread-safe, so one instance serves every worker thread. The dictionary is
 * built in a {@link ByteBuffersDirectory}, which Lucene uses only while sorting the word list during
 * construction, so no temporary files are written and the directory is closed once the dictionary
 * exists.
 *
 * <p>A dictionary that cannot be read stops the application at startup rather than letting the
 * repairs run with no words: every letter-spaced clause would then be left as it is, silently.
 */
@Component
@EnableConfigurationProperties(SpellingProperties.class)
public class SpellingVocabulary {

    private static final Logger LOG = LoggerFactory.getLogger(SpellingVocabulary.class);

    private final Hunspell hunspell;
    private final String location;

    public SpellingVocabulary(SpellingProperties props, ResourceLoader resources) {
        this.location = props.dictionary();
        Resource aff = resources.getResource(location + ".aff");
        Resource dic = resources.getResource(location + ".dic");
        long start = System.nanoTime();
        try (ByteBuffersDirectory sorting = new ByteBuffersDirectory();
             InputStream affix = aff.getInputStream();
             InputStream words = dic.getInputStream()) {
            // ignoreCase false: Hunspell's own case rules decide, so a proper noun keeps its capital.
            this.hunspell = new Hunspell(new Dictionary(sorting, "gata-spelling", affix, List.of(words), false));
        } catch (IOException | ParseException e) {
            throw new IllegalStateException("Spelling dictionary " + location + " (.aff and .dic) could not be read: "
                    + e.getMessage(), e);
        }
        LOG.info("Spelling dictionary {} loaded in {} ms ({} bytes of words)", location,
                (System.nanoTime() - start) / 1_000_000, size(dic));
    }

    /** Whether Hunspell accepts the word as written. No length or short-word rule: {@link WordTest} has those. */
    public boolean spell(String word) {
        if (word == null || word.isBlank() || word.length() > WordTest.MAX_LENGTH) {
            return false;
        }
        return hunspell.spell(word);
    }

    /**
     * Hunspell's suggestions for a word it does not accept, best first, computed for at most
     * {@code timeLimitMs}: a partial list when the time runs out. For the garbled-text report only; a
     * suggestion changes letters, so no repair uses one.
     */
    public List<String> suggest(String word, long timeLimitMs) {
        return hunspell.suggest(word, timeLimitMs);
    }

    /**
     * The word test for one document: the dictionary, the document's clean words and the project's
     * words, both in lower case.
     */
    public WordTest wordTest(Set<String> documentWords, Set<String> projectWords) {
        return new WordTest(this::spell, documentWords, projectWords);
    }

    /** Where the dictionary was loaded from, for step details and logs. */
    public String location() {
        return location;
    }

    private static long size(Resource resource) {
        try {
            return resource.contentLength();
        } catch (IOException e) {
            return -1;
        }
    }
}
