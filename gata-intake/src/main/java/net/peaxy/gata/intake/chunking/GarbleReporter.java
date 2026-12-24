package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.spelling.SpellingVocabulary;
import net.peaxy.gata.intake.extraction.structure.GarbleReport;
import net.peaxy.gata.intake.extraction.structure.Section;
import net.peaxy.gata.intake.extraction.structure.WordTest;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Step 400's garbled-text report for one document: the word test of its project (dictionary and
 * project words) and the dictionary's time-limited suggestions, given to {@link GarbleReport}.
 *
 * <p>Built apart from the letter-spacing inputs, so the report runs whether or not the repair is
 * switched on.
 */
@Component
@EnableConfigurationProperties(GarbleProperties.class)
public class GarbleReporter {

    private final SpellingVocabulary vocabulary;
    private final ProjectWordRepository projectWords;
    private final GarbleProperties props;

    public GarbleReporter(SpellingVocabulary vocabulary, ProjectWordRepository projectWords, GarbleProperties props) {
        this.vocabulary = vocabulary;
        this.projectWords = projectWords;
        this.props = props;
    }

    /** The report of a built document's tree; {@link GarbleReport.Result#NONE} when switched off. */
    public GarbleReport.Result report(Section root, UUID documentId) {
        if (!props.enabled()) {
            return GarbleReport.Result.NONE;
        }
        WordTest test = vocabulary.wordTest(Set.of(), projectWords.forDocument(documentId));
        long limit = props.timeLimit().toMillis();
        return GarbleReport.report(root, test, word -> vocabulary.suggest(word, limit), props.settings());
    }

    /** Step 400's details {@code garbled}. */
    public Map<String, Object> details(GarbleReport.Result r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", props.enabled());
        m.put("texts", r.texts());
        m.put("garbledTexts", r.garbledTexts());
        m.put("countedWords", r.countedWords());
        m.put("failingWords", r.failingWords());
        m.put("words", r.words().size());
        m.put("suggested", r.suggested());
        m.put("singleDocumentSuggestion", r.singleDocumentSuggestion());
        return m;
    }
}
