package net.peaxy.gata.core.search;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Shows passages with the same text once. Manuals share pages, and a project can hold one manual twice;
 * each copy would take a place among the results without adding anything.
 *
 * <p>Merged before reranking and before the cut to the result size, so the freed places go to other
 * passages. In core because a release's scores hold in GATA-CHAT only if it merges alike.
 */
public final class Duplicates {

    /**
     * A result and the copies it stands for.
     *
     * @param others the other candidates with its text, best ranked first; they may be of other documents
     *               and pages, so whoever shows or grades the result needs them
     */
    public record Merged<T>(T item, List<T> others) {

        public Merged {
            others = List.copyOf(others);
        }
    }

    private Duplicates() {
    }

    /**
     * Each text once, at the place of its best ranked copy.
     *
     * @param ranked    best first
     * @param text      the passage without its header, which names the document and so differs; compared
     *                  with whitespace runs as one space
     * @param preferred copies to show rather than others, such as those of the documents a query names; the
     *                  best ranked of them stands for all
     */
    public static <T> List<Merged<T>> merge(List<T> ranked, Function<T, String> text, Predicate<T> preferred) {
        Map<String, List<T>> copies = new LinkedHashMap<>();
        for (T item : ranked) {
            copies.computeIfAbsent(text.apply(item).strip().replaceAll("\\s+", " "), key -> new ArrayList<>()).add(item);
        }
        return copies.values().stream().map(same -> {
            T shown = same.stream().filter(preferred).findFirst().orElse(same.getFirst());
            return new Merged<>(shown, same.stream().filter(item -> item != shown).toList());
        }).toList();
    }
}
