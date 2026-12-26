package net.peaxy.gata.intake.facets;

import net.peaxy.gata.core.facet.FacetKind;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks the model's facets against the document and keeps those its text backs. Pure.
 *
 * <p>A wrong facet sends searches to the wrong manual, and a model that knows trucks will gladly add
 * the 567 to a manual that prints only 579. So code, not the model, decides what is stored:
 * <ol>
 * <li>the evidence is in the document's words that were sent, compared in lower case with spaces
 *     collapsed;</li>
 * <li>every number of the value is in the evidence, with no digit beside it: "348" is not found in
 *     "3480", but "535" is in "MODEL535", which is how one manual prints its title. Letters printed
 *     as one code with a number ("PX-9", "T680") must be there with it;</li>
 * <li>the other words of a value with a number are somewhere in the text sent, so "PACCAR" may come
 *     from the cover and "PX-9" from the page that names it;</li>
 * <li>a value without a number has all its words in the evidence;</li>
 * <li>a number of up to three digits right after a kind of part, or in a list that starts so, is the page of
 *     an index entry: "Transmission 27, 33".</li>
 * </ol>
 * A model named by a kind of part, such as "12-speed automated transmission", is stored as a component.
 *
 * <p>The check does not know whether the document covers the equipment or only mentions it. That is the
 * model's judgment, and a reviewer's.
 */
public final class FacetEvidence {

    /** A facet to store. */
    public record Accepted(FacetKind facet, String value, String key, List<String> aliases, String evidence) {
    }

    /** A facet left out, as the model wrote it, and why. Stored with the document's set for review. */
    public record Refused(@Nullable String facet, @Nullable String value, @Nullable String evidence, String reason) {
    }

    public record Checked(List<Accepted> accepted, List<Refused> refused) {
    }

    /** "File name: ..." or "- ...": what the model may copy from GATA's own labels. */
    private static final Pattern LABEL = Pattern.compile("^(?:-\\s+)?(?:(?i:file name|title|printed id|first pages|chapters):\\s*)?");
    private static final Pattern COUNT = Pattern.compile("\\s*\\(\\d+ times?, first on page \\d+\\)$");
    private static final Pattern YEAR = Pattern.compile("(?:19|20)\\d{2}");
    /** Letters and a number in one code, or a number alone. */
    private static final Pattern NUMBERED = Pattern.compile("(?:(?<!\\p{L})(\\p{L}{1,6})-?)?(\\d+)");
    /** A kind of part and the numbers after it, as an index prints an entry and its pages. */
    private static final Pattern INDEX_ENTRY = Pattern.compile("(?<!\\p{L})(?:" + String.join("|", FacetText.KINDS_OF_PARTS)
            + ")[\\s.,:]+\\d{1,3}(?!\\d)(?:\\s*[,&\u2013-]\\s*\\d{1,3}(?!\\d))*");
    /** Words of a value that say what it is, not which one. */
    private static final Set<String> GENERIC = Set.of("model", "models", "series");

    private FacetEvidence() {
    }

    public static Checked check(List<ProposedFacets.Item> items, FacetInput input) {
        String source = FacetText.folded(input.source());
        Set<String> sourceWords = new HashSet<>(FacetText.tokens(input.source()));
        List<String> makes = items.stream()
                .filter(i -> FacetKind.MAKE.code().equals(i.facet()) && i.value() != null).map(ProposedFacets.Item::value).toList();
        Map<String, Accepted> accepted = new LinkedHashMap<>();
        List<Refused> refused = new ArrayList<>();
        for (ProposedFacets.Item item : items) {
            FacetKind kind = Arrays.stream(FacetKind.values()).filter(k -> k.code().equals(item.facet())).findFirst().orElse(null);
            if (kind == null || item.value() == null || item.evidence() == null) {
                refused.add(new Refused(item.facet(), item.value(), item.evidence(), "incomplete, or an unknown kind"));
                continue;
            }
            String evidence = evidence(item.evidence());
            for (String part : FacetText.split(kind, item.value())) {
                String value = FacetText.value(kind, part, makes);
                String reason = reason(kind, value, evidence, source, sourceWords);
                if (reason != null) {
                    refused.add(new Refused(kind.code(), value, item.evidence(), reason));
                    continue;
                }
                FacetKind stored = kind == FacetKind.MODEL && FacetText.tokens(value).stream()
                        .anyMatch(FacetText.KINDS_OF_PARTS::contains) ? FacetKind.COMPONENT : kind;
                String key = FacetText.key(value);
                accepted.putIfAbsent(stored + " " + key,
                        new Accepted(stored, value, key, FacetText.aliases(stored, value), evidence));
            }
        }
        return new Checked(List.copyOf(accepted.values()), List.copyOf(refused));
    }

    /** Why the value is not backed by the document; null when it is. */
    private static @Nullable String reason(FacetKind kind, String value, String evidence, String source,
                                           Set<String> sourceWords) {
        if (FacetText.key(value).isEmpty() || value.length() > FacetText.MAX_VALUE) {
            return "the value is empty or too long";
        }
        String quoted = FacetText.folded(evidence);
        if (quoted.isEmpty() || !source.contains(quoted)) {
            return "the evidence is not in the document's text";
        }
        if (kind == FacetKind.YEAR && !YEAR.matcher(value).matches()) {
            return "not a year";
        }
        String folded = FacetText.folded(value);
        Matcher numbers = NUMBERED.matcher(folded);
        boolean numbered = false;
        StringBuilder rest = new StringBuilder();
        while (numbers.find()) {
            numbered = true;
            numbers.appendReplacement(rest, " ");
            if (!printed(numbers.group(1), numbers.group(2), quoted)) {
                return "\"" + numbers.group() + "\" is not in the evidence";
            }
            if (kind != FacetKind.YEAR && !printed(numbers.group(1), numbers.group(2),
                    INDEX_ENTRY.matcher(quoted).replaceAll(" "))) {
                return "\"" + numbers.group() + "\" is a page of an index entry";
            }
        }
        numbers.appendTail(rest);
        Set<String> allowed = numbered ? sourceWords : new HashSet<>(FacetText.tokens(evidence));
        for (String word : FacetText.tokens(rest.toString())) {
            if (!allowed.contains(word) && !GENERIC.contains(word)) {
                return "\"" + word + "\" is not in the " + (numbered ? "text" : "evidence");
            }
        }
        return null;
    }

    /** The number with no digit beside it; with letters, as "px-9", "px9" or "px 9". */
    private static boolean printed(@Nullable String letters, String digits, String text) {
        String code = letters == null || GENERIC.contains(letters) ? "(?<!\\d)" + digits
                : "(?<!\\p{L})" + Pattern.quote(letters) + "[\\s_-]?" + digits;
        return Pattern.compile(code + "(?!\\d)").matcher(text).find();
    }

    /** The document's words alone: without a label, a count or the quotes GATA put around a passage. */
    private static String evidence(String text) {
        String e = LABEL.matcher(FacetText.clean(text)).replaceFirst("");
        e = COUNT.matcher(e).replaceFirst("").strip();
        return e.length() > 1 && e.startsWith("\"") && e.endsWith("\"") ? e.substring(1, e.length() - 1).strip() : e;
    }
}
