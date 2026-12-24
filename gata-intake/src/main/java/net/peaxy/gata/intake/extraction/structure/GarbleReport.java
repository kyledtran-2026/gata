package net.peaxy.gata.intake.extraction.structure;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Text the repairs could not make readable: blocks with a large share of words no dictionary, the
 * document or the project knows, and for each such word the spelling dictionary's suggestions.
 * Pure: reads a section tree after the repairs, changes nothing, stores nothing.
 *
 * <p>The report answers two questions before anything acts on it: which documents would gain from
 * an OCR parse (their text layer reads as garble), and how often a suggestion would have been right.
 * A suggestion changes letters, which is how a name turns into another word, so no repair uses one.
 *
 * <p>Words counted: letters only, at least {@value #MIN_LETTERS} letters, no capital. Capitalized
 * words are names, headings and abbreviations, which a general dictionary lacks without any garble.
 */
public final class GarbleReport {

    /** Shortest word counted. */
    static final int MIN_LETTERS = 3;

    /** The spelling dictionary's suggestions for one word; may return fewer when its time runs out. */
    @FunctionalInterface
    public interface Suggester {
        List<String> suggest(String word);
    }

    /**
     * @param minShare       a text is garbled when at least this share of its counted words fails the word test
     * @param minWords       ... and it has at least this many counted words
     * @param maxWords       distinct failing words given suggestions, the most frequent first; the rest
     *                       are reported without, since each suggestion call takes time
     * @param maxSuggestions suggestions kept per word
     */
    public record Settings(double minShare, int minWords, int maxWords, int maxSuggestions) {

        public static final Settings DEFAULTS = new Settings(0.2, 5, 500, 5);

        public Settings {
            if (!(minShare > 0 && minShare <= 1) || minWords < 1 || maxWords < 0 || maxSuggestions < 1) {
                throw new IllegalArgumentException("Garble settings out of range: " + minShare + ", " + minWords
                        + ", " + maxWords + ", " + maxSuggestions);
            }
        }
    }

    /**
     * A word of the garbled texts that the word test does not know.
     *
     * @param word           as printed (no capital, by the counting rule)
     * @param occurrences    times in garbled texts
     * @param elementIndexes elements holding it, ascending; a section title adds none
     * @param suggestions    the dictionary's suggestions, at most {@code maxSuggestions}; empty when none,
     *                       or when the word was past {@code maxWords}
     * @param inDocument     the suggestions that occur as words of the document's readable texts: the
     *                       likeliest right ones
     * @param suggested      whether suggestions were asked for
     */
    public record Word(String word, int occurrences, List<Integer> elementIndexes, List<String> suggestions,
                       List<String> inDocument, boolean suggested) {

        public Word {
            elementIndexes = List.copyOf(elementIndexes);
            suggestions = List.copyOf(suggestions);
            inDocument = List.copyOf(inDocument);
        }
    }

    /**
     * @param texts         text fields read (other-language texts left out)
     * @param garbledTexts  text fields over the thresholds
     * @param countedWords  counted words over all texts read
     * @param failingWords  counted words failing the word test, over all texts read
     * @param words         the failing words of the garbled texts, the most frequent first
     */
    public record Result(int texts, int garbledTexts, int countedWords, int failingWords, List<Word> words) {

        public static final Result NONE = new Result(0, 0, 0, 0, List.of());

        public Result {
            words = List.copyOf(words);
        }

        /** Words given suggestions. */
        public long suggested() {
            return words.stream().filter(Word::suggested).count();
        }

        /** Words with exactly one suggestion that the document uses: what a reviewer checks first. */
        public long singleDocumentSuggestion() {
            return words.stream().filter(w -> w.inDocument().size() == 1).count();
        }
    }

    private record Field(String text, int elementIndex) {
    }

    private GarbleReport() {
    }

    /**
     * @param test      the word test as step 400 builds it: dictionary and project words. Not the
     *                  document's own words, which the letter-spacing repair learns from words printed
     *                  twice: a misreading repeated on every page ("brakc") would pass as a name
     * @param suggester asked once per distinct failing word, up to {@code settings.maxWords()}
     */
    public static Result report(Section root, WordTest test, Suggester suggester, Settings settings) {
        List<Field> fields = new ArrayList<>();
        TextFields.map(root, (text, element) -> {
            if (!text.isBlank() && !LetterSpacing.otherLanguage(text)) {
                fields.add(new Field(text, element));
            }
            return text;
        });
        if (fields.isEmpty()) {
            return Result.NONE;
        }
        WordTest full = test;

        record Occurrence(int count, TreeSet<Integer> elements) {
        }
        Map<String, Occurrence> failing = new LinkedHashMap<>();
        Set<String> readable = new HashSet<>();
        int garbled = 0;
        int counted = 0;
        int failed = 0;
        for (Field f : fields) {
            List<String> words = counted(f.text());
            List<String> unknown = words.stream().filter(w -> !full.test(w)).toList();
            counted += words.size();
            failed += unknown.size();
            if (words.size() >= settings.minWords() && unknown.size() >= settings.minShare() * words.size()) {
                garbled++;
                for (String w : unknown) {
                    Occurrence o = failing.computeIfAbsent(w, k -> new Occurrence(0, new TreeSet<>()));
                    TreeSet<Integer> elements = o.elements();
                    if (f.elementIndex() >= 0) {
                        elements.add(f.elementIndex());
                    }
                    failing.put(w, new Occurrence(o.count() + 1, elements));
                }
            } else {
                words.stream().filter(full).forEach(w -> readable.add(w.toLowerCase(Locale.ROOT)));
            }
        }

        List<Map.Entry<String, Occurrence>> ordered = new ArrayList<>(failing.entrySet());
        ordered.sort(Comparator.comparingInt((Map.Entry<String, Occurrence> e) -> e.getValue().count()).reversed()
                .thenComparing(Map.Entry::getKey));
        List<Word> out = new ArrayList<>(ordered.size());
        for (int i = 0; i < ordered.size(); i++) {
            Map.Entry<String, Occurrence> e = ordered.get(i);
            boolean ask = i < settings.maxWords();
            List<String> suggestions = ask ? suggester.suggest(e.getKey()).stream()
                    .limit(settings.maxSuggestions()).toList() : List.of();
            List<String> inDocument = suggestions.stream()
                    .filter(s -> readable.contains(s.toLowerCase(Locale.ROOT))).toList();
            out.add(new Word(e.getKey(), e.getValue().count(), List.copyOf(e.getValue().elements()), suggestions,
                    inDocument, ask));
        }
        return new Result(fields.size(), garbled, counted, failed, out);
    }

    /** The counted words of a text: letters only, {@value #MIN_LETTERS} letters or more, no capital. */
    static List<String> counted(String text) {
        List<String> out = new ArrayList<>();
        for (String w : LetterSpacing.words(text)) {
            if (w.codePointCount(0, w.length()) >= MIN_LETTERS && w.codePoints().allMatch(Character::isLetter)
                    && w.codePoints().noneMatch(Character::isUpperCase)) {
                out.add(w);
            }
        }
        return out;
    }
}
