package net.peaxy.gata.intake.extraction.language;

import com.github.pemistahl.lingua.api.IsoCode639_1;
import com.github.pemistahl.lingua.api.Language;
import com.github.pemistahl.lingua.api.LanguageDetector;
import com.github.pemistahl.lingua.api.LanguageDetectorBuilder;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Tells whether a text is in another language than its project's.
 *
 * <p>The question is always asked against the project's language, because the detector (Lingua)
 * gives relative scores: the best language is always 1.0, however weak the evidence, so its score
 * says nothing on its own. What separates a French sentence from a letter-spaced English one is how
 * far English scores below the best language. A text is another language when that gap is at least
 * {@code min-gap}.
 *
 * <p>The answer is used to drop text, so every doubt keeps it:
 * <ul>
 * <li>a text with fewer than {@code min-letters} letters is not judged;</li>
 * <li>a text is kept when one of its parts (sentences, sides of a slash, lines) reads as the
 *     project's language. A paragraph with one English sentence and two French ones scores as French
 *     as a whole, and dropping it would lose the English one.</li>
 * </ul>
 *
 * <p>Only {@link ProjectLanguage}s are compared: with fewer candidates short text is judged better,
 * and only their models are loaded (about 160 MB of heap for six). The models are loaded when the
 * object is created, in a second or two, so the first document does not wait for them. One instance
 * is shared by all threads.
 */
public class LanguageDetection {

    private static final Logger LOG = LoggerFactory.getLogger(LanguageDetection.class);

    /** After a sentence or clause, at a slash or dash with spaces around it, and at a line break. */
    private static final Pattern PART_END = Pattern.compile("(?<=[.!?;:])\\s+|\\s+[/|\\u2013\\u2014-]\\s+|\\R");

    private final LanguageProperties settings;
    private final LanguageDetector detector;
    private final Map<ProjectLanguage, Language> linguaLanguages = new EnumMap<>(ProjectLanguage.class);

    public LanguageDetection(LanguageProperties settings) {
        this.settings = settings;
        for (ProjectLanguage language : ProjectLanguage.values()) {
            // Both sides name languages by ISO 639-1, so a new ProjectLanguage needs no change here.
            linguaLanguages.put(language, Language.Companion.getByIsoCode639_1(
                    IsoCode639_1.valueOf(language.code().toUpperCase(Locale.ROOT))));
        }
        long start = System.nanoTime();
        this.detector = LanguageDetectorBuilder
                .fromLanguages(linguaLanguages.values().toArray(Language[]::new))
                .withPreloadedLanguageModels()
                .build();
        LOG.info("Language detection: {} loaded in {} ms; min letters {}, min gap {}",
                Arrays.stream(ProjectLanguage.values()).map(ProjectLanguage::code).toList(),
                (System.nanoTime() - start) / 1_000_000, settings.minLetters(), settings.minGap());
    }

    /**
     * The language of a text that is not in the project's language. That it is another language is
     * reliable; which one is less so between close languages (a short Spanish phrase may come back
     * as Portuguese), so the name is for reports.
     *
     * @return null when the text is in the project's language, too short to judge, mixed, or in doubt
     */
    public @Nullable ProjectLanguage otherLanguage(String text, ProjectLanguage project) {
        ProjectLanguage other = otherOverall(text, project);
        return other == null || hasPartIn(text, project) ? null : other;
    }

    /**
     * As {@link #otherLanguage}, but by the text as a whole, whatever its parts read as. For text
     * whose parts are no sentences: a table's cells, which the caller checks by column and row.
     */
    public @Nullable ProjectLanguage otherOverall(String text, ProjectLanguage project) {
        if (letters(text) < settings.minLetters()) {
            return null;
        }
        Map<ProjectLanguage, Double> scores = scores(text);
        ProjectLanguage best = best(scores);
        boolean clear = best != null && best != project
                && 1.0 - scores.getOrDefault(project, 0.0) >= settings.minGap();
        return clear ? best : null;
    }

    /** Whether a text is long enough to judge and reads as the project's language. */
    public boolean isIn(String text, ProjectLanguage project) {
        return letters(text) >= settings.minLetters() && best(scores(text)) == project;
    }

    /**
     * The detector's scores: 1.0 for the best language, less for the others, a language it rules out
     * left out. Empty for a text without letters. For tests and for tuning the settings.
     */
    public Map<ProjectLanguage, Double> scores(String text) {
        Map<Language, Double> found = detector.computeLanguageConfidenceValues(text);
        Map<ProjectLanguage, Double> scores = new EnumMap<>(ProjectLanguage.class);
        linguaLanguages.forEach((language, lingua) -> {
            Double score = found.get(lingua);
            if (score != null) {
                scores.put(language, score);
            }
        });
        return Collections.unmodifiableMap(scores);
    }

    private boolean hasPartIn(String text, ProjectLanguage project) {
        String[] parts = PART_END.split(text);
        return parts.length > 1 && Arrays.stream(parts)
                .filter(part -> letters(part) >= settings.partMinLetters())
                .anyMatch(part -> best(scores(part)) == project);
    }

    private static @Nullable ProjectLanguage best(Map<ProjectLanguage, Double> scores) {
        return scores.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
    }

    private static long letters(String text) {
        return text.codePoints().filter(Character::isLetter).count();
    }
}
