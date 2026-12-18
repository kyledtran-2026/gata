package net.peaxy.gata.intake.extraction.table;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Every table-like element of one document with its category, and the totals.
 *
 * @param notes what the result cannot show, such as image tables when step 300 has not run
 */
public record TableClassification(List<TableCandidate> tables, Summary summary, List<String> notes) {

    public TableClassification {
        tables = List.copyOf(tables);
        notes = List.copyOf(notes);
    }

    static TableClassification of(List<TableCandidate> tables, List<String> notes) {
        return new TableClassification(tables, Summary.of(tables), notes);
    }

    /** This result with every part that needs extraction probed, and the totals counted again. */
    TableClassification withProbes(Function<TableCandidate.Part, PartProbe> probe) {
        return of(tables.stream().map(t -> t.withProbes(probe)).toList(), notes);
    }

    /**
     * Totals. Every enum value is present, with 0 when nothing has it, so documents and projects can
     * be compared column by column. Text-layer and orientation counts cover probed parts only.
     *
     * @param categories     candidates per category
     * @param partsToExtract pages of REAL_INCOMPLETE and IMAGE_TABLE candidates without rows
     * @param probedParts    of those, how many were probed
     */
    public record Summary(Map<TableCategory, Integer> categories, int partsToExtract, int probedParts,
                          Map<PartProbe.TextLayer, Integer> textLayers,
                          Map<PartProbe.Orientation, Integer> orientations) {

        public static final Summary EMPTY = new Summary(zeros(TableCategory.values()), 0, 0,
                zeros(PartProbe.TextLayer.values()), zeros(PartProbe.Orientation.values()));

        static Summary of(List<TableCandidate> tables) {
            Map<TableCategory, Integer> categories = zeros(TableCategory.values());
            Map<PartProbe.TextLayer, Integer> layers = zeros(PartProbe.TextLayer.values());
            Map<PartProbe.Orientation, Integer> orientations = zeros(PartProbe.Orientation.values());
            int toExtract = 0;
            int probed = 0;
            for (TableCandidate t : tables) {
                categories.merge(t.category(), 1, Integer::sum);
                for (TableCandidate.Part p : t.partsToExtract()) {
                    toExtract++;
                    if (p.probe() != null) {
                        probed++;
                        layers.merge(p.probe().textLayer(), 1, Integer::sum);
                        orientations.merge(p.probe().orientation(), 1, Integer::sum);
                    }
                }
            }
            return new Summary(categories, toExtract, probed, layers, orientations);
        }

        /** Totals over several documents. */
        public Summary plus(Summary other) {
            return new Summary(sum(categories, other.categories), partsToExtract + other.partsToExtract,
                    probedParts + other.probedParts, sum(textLayers, other.textLayers),
                    sum(orientations, other.orientations));
        }

        private static <E extends Enum<E>> Map<E, Integer> zeros(E[] values) {
            Map<E, Integer> map = new LinkedHashMap<>();
            for (E v : values) {
                map.put(v, 0);
            }
            return map;
        }

        private static <E> Map<E, Integer> sum(Map<E, Integer> a, Map<E, Integer> b) {
            Map<E, Integer> out = new LinkedHashMap<>(a);
            b.forEach((k, v) -> out.merge(k, v, Integer::sum));
            return out;
        }
    }

    /** Notes of several documents, each once, in first-seen order. */
    static List<String> distinct(List<List<String>> notes) {
        List<String> out = new ArrayList<>();
        notes.stream().flatMap(List::stream).filter(Objects::nonNull).filter(n -> !out.contains(n)).forEach(out::add);
        return out;
    }
}
