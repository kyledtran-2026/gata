package net.peaxy.gata.core.facet;

import org.jspecify.annotations.Nullable;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the documents a query is about from the equipment it names. Pure, with no model call.
 *
 * <p>In core because GATA-CHAT must select the same documents as GATA-IN's evaluation, or a release's
 * scores do not hold there.
 *
 * <ul>
 * <li>{@code MODEL} and {@code COMPONENT} select documents, and several matches select the union: "PX-7
 *     in my 579" concerns both manuals.</li>
 * <li>{@code YEAR} only narrows: documents of other years leave, documents without a year stay. It is
 *     ignored when no selected document is of that year.</li>
 * <li>{@code MAKE} selects nothing, since most documents of a project share it, but it is what makes
 *     "520" a truck in "Peterbilt 520". {@code DOC_TYPE} is not used.</li>
 * </ul>
 *
 * <p><b>Text</b> is compared as letter runs and digit runs, so "PX-9", "PX 9" and "px9" are one. A
 * number must stand alone: 520 is not found in "1520", "T520", "520A", "3432-520" or "520.5".
 *
 * <p><b>Codes</b> with letters and digits, and names of several words, count wherever they stand. Up to
 * {@value #MAX_GAP} other words may come between the words of a name, because people add detail:
 * "PACCAR Steer Axle" is found in "PACCAR 20k steer axle".
 *
 * <p><b>Weak values</b>, digits alone ("520") or a single word ("conventional"), are as often a
 * quantity or an ordinary word. They count only when the query also has the document's make, or the
 * word "model" before them. For digits, "my 579" is enough, and so is standing in a list whose first
 * number counts ("my 567 or 579"). Digits before a unit ("520 lb-ft") or after a word such as "page"
 * never count.
 *
 * <p>A missed match costs nothing, because the search then runs as it does without facets. The rules
 * therefore prefer missing one to inventing one.
 */
public final class FacetMatcher {

    /** Other words allowed between two words of a name; "20k" and "12-speed" are one each. */
    static final int MAX_GAP = 2;

    private static final Pattern TOKEN = Pattern.compile("\\p{L}+(?:'\\p{L}+)*|\\d+");
    /** What may stand between the parts of one code or name. */
    private static final Pattern JOINER = Pattern.compile("[\\s/_-]*");
    private static final Pattern LIST_GAP = Pattern.compile("[\\s,/&]*");
    private static final Pattern SENTENCE_END = Pattern.compile("[?!;:]|\\.(?=\\s|$)");
    private static final Pattern UNIT = Pattern.compile("""
            [\\s-]*(?:[°%"]|(?:lbs?|ft|foot|feet|n\\W?m|psi|kpa|mpa|bar|mm|cm|km|kmh|mph|miles?|mi|meters?|inch(?:es)?|\
            degrees?|deg|[fcvlghw]|volts?|amps?|watts?|hp|kw|rpm|hours?|hrs?|minutes?|mins?|seconds?|secs?|days?|\
            weeks?|months?|years?|gallons?|gals?|quarts?|qts?|pints?|lit(?:er|re)s?|oz|ounces?|kg|pounds?|percent|\
            times|speed|in\\.|in[\\s-]?lbs?)(?![\\p{L}\\p{N}/]))""");
    private static final Set<String> MODEL_WORDS = Set.of("model", "models");
    /** "my 579". Not "in" or "at", which stand before quantities as often. */
    private static final Set<String> DETERMINERS = Set.of("my", "our", "your", "his", "her", "their", "this", "that",
            "the", "a", "an");
    /** Words whose number is a place in a document, a part or a class, not a model. */
    private static final Set<String> NOT_A_MODEL = Set.of("page", "pages", "section", "sections", "chapter", "step",
            "steps", "figure", "fig", "table", "item", "paragraph", "part", "parts", "number", "no", "code", "codes",
            "spn", "fmi", "fuse", "group", "type", "class", "grade");
    private static final Set<String> LIST_WORDS = Set.of("and", "or", "vs", "versus");

    /** A run of letters or of digits, and where it stands in the text. */
    private record Token(String text, int start, int end) {

        boolean digits() {
            return Character.isDigit(text.charAt(0));
        }
    }

    /** First and last token of an occurrence. */
    private record Span(int first, int last) {
    }

    private final String text;
    private final List<Token> tokens;

    private FacetMatcher(String query) {
        this.text = clean(query);
        this.tokens = tokens(text);
    }

    /**
     * @param facets            facets of the searched documents
     * @param searchedDocuments how many documents are searched, those without facets included
     */
    public static FacetScope match(String query, Collection<DocumentFacet> facets, int searchedDocuments) {
        FacetMatcher q = new FacetMatcher(query);
        Map<UUID, Boolean> makeNamed = new HashMap<>();
        for (DocumentFacet f : facets) {
            if (f.kind() == FacetKind.MAKE) {
                makeNamed.merge(f.documentId(), q.find(tokens(clean(f.value())), true) != null, Boolean::logicalOr);
            }
        }

        // One match per kind and value, with every document that has it.
        Map<String, FacetScope.Match> matches = new LinkedHashMap<>();
        Set<UUID> selected = new LinkedHashSet<>();
        for (DocumentFacet f : facets) {
            if (f.kind() != FacetKind.MODEL && f.kind() != FacetKind.COMPONENT) {
                continue;
            }
            String found = q.found(f, makeNamed.getOrDefault(f.documentId(), false));
            if (found != null) {
                selected.add(f.documentId());
                matches.merge(f.kind() + " " + key(f.value()),
                        new FacetScope.Match(f.kind(), f.value(), found, Set.of(f.documentId())), FacetMatcher::union);
            }
        }
        if (selected.isEmpty()) {
            return FacetScope.NONE;
        }
        List<FacetScope.Match> all = new ArrayList<>(matches.values());
        Set<UUID> scope = q.ofYear(selected, facets, all);
        // A scope of most documents separates nothing, and would only weigh the same lists twice.
        return new FacetScope(scope.size() * 2 > searchedDocuments ? Set.of() : scope, all);
    }

    private static FacetScope.Match union(FacetScope.Match a, FacetScope.Match b) {
        Set<UUID> documents = new HashSet<>(a.documents());
        documents.addAll(b.documents());
        return new FacetScope.Match(a.kind(), a.value(), a.matchedText(), documents);
    }

    /** The selected documents without those of other years, when one of them is of a year the query names. */
    private Set<UUID> ofYear(Set<UUID> selected, Collection<DocumentFacet> facets, List<FacetScope.Match> matches) {
        Set<UUID> dated = new HashSet<>();
        Map<String, Set<UUID>> named = new LinkedHashMap<>();
        for (DocumentFacet f : facets) {
            if (f.kind() == FacetKind.YEAR && selected.contains(f.documentId())) {
                dated.add(f.documentId());
                if (find(tokens(clean(f.value())), true) != null) {
                    named.computeIfAbsent(f.value(), v -> new HashSet<>()).add(f.documentId());
                }
            }
        }
        if (named.isEmpty()) {
            return selected;
        }
        Set<UUID> out = new LinkedHashSet<>(selected);
        Set<UUID> ofYear = new HashSet<>();
        named.forEach((year, documents) -> {
            ofYear.addAll(documents);
            matches.add(new FacetScope.Match(FacetKind.YEAR, year, year, documents));
        });
        out.removeIf(d -> dated.contains(d) && !ofYear.contains(d));
        return out;
    }

    /** The query's words that name the facet; null when it does not. */
    private @Nullable String found(DocumentFacet facet, boolean makeNamed) {
        List<String> spellings = new ArrayList<>(List.of(facet.value()));
        spellings.addAll(facet.aliases());
        for (String spelling : spellings) {
            List<Token> wanted = tokens(clean(spelling));
            Span span = wanted.isEmpty() ? null : find(wanted, makeNamed);
            if (span != null) {
                return text.substring(tokens.get(span.first()).start(), tokens.get(span.last()).end());
            }
        }
        return null;
    }

    /** The first occurrence that counts. A single token is a weak value and needs a cue. */
    private @Nullable Span find(List<Token> wanted, boolean cue) {
        for (int i = 0; i < tokens.size(); i++) {
            Span span = at(i, wanted);
            if (span != null && (wanted.size() > 1 || (wanted.getFirst().digits()
                    ? !quantityOrPlace(i) && (cue || cued(i))
                    : cue || modelBefore(i)))) {
                return span;
            }
        }
        return null;
    }

    /** The wanted words from token {@code i} on, or null. */
    private @Nullable Span at(int i, List<Token> wanted) {
        int at = i;
        for (int w = 0; w < wanted.size(); w++) {
            if (w > 0) {
                at = next(at, wanted, w);
            }
            if (at < 0 || at >= tokens.size() || !same(tokens.get(at), wanted.get(w))) {
                return null;
            }
        }
        boolean code = wanted.size() > 1 && !wanted.getFirst().digits();
        if (wanted.getFirst().digits() && !aloneBefore(i) || wanted.getLast().digits() && !aloneAfter(at)) {
            return null;
        }
        // "a 9" is an article and a number, not the code A9.
        boolean article = code && Set.of("a", "i").contains(wanted.getFirst().text()) && wanted.get(1).digits()
                && gap(i).isBlank() && !gap(i).isEmpty();
        return article ? null : new Span(i, at);
    }

    /** Where the next wanted word stands: right after, or for two words up to {@value #MAX_GAP} further on. */
    private int next(int at, List<Token> wanted, int w) {
        if (at + 1 >= tokens.size()) {
            return -1;
        }
        if (same(tokens.get(at + 1), wanted.get(w))) {
            return JOINER.matcher(gap(at)).matches() ? at + 1 : -1;
        }
        if (wanted.get(w - 1).digits() || wanted.get(w).digits()) {
            return -1;
        }
        int between = 0;
        for (int j = at + 1; j < tokens.size(); j++) {
            if (SENTENCE_END.matcher(gap(j - 1)).find()) {
                return -1;
            }
            if (same(tokens.get(j), wanted.get(w))) {
                return j;
            }
            boolean joined = j > at + 1 && (gap(j - 1).isEmpty() || gap(j - 1).equals("-"));
            between += joined ? 0 : 1;
            if (between > MAX_GAP) {
                return -1;
            }
        }
        return -1;
    }

    /** Equal, or a word and its plural: "PACCAR Axle" and "PACCAR axles". */
    private static boolean same(Token a, Token b) {
        return a.text().equals(b.text()) || !a.digits() && !b.digits() && a.text().length() > 3 && b.text().length() > 3
                && (a.text().equals(b.text() + "s") || b.text().equals(a.text() + "s"));
    }

    /** No digit, code letter or decimal point before the number; "MODEL535" is a title printed without its space. */
    private boolean aloneBefore(int i) {
        if (i == 0) {
            return true;
        }
        Token before = tokens.get(i - 1);
        String gap = gap(i - 1);
        return switch (gap) {
            case "" -> MODEL_WORDS.contains(before.text());
            case "-" -> MODEL_WORDS.contains(before.text());
            case ".", "," -> !before.digits();
            default -> !gap.endsWith("$");
        };
    }

    /** No letter, digit or decimal after the number. "579s" is a plural, and "579-specific" is the 579. */
    private boolean aloneAfter(int i) {
        if (i + 1 == tokens.size()) {
            return true;
        }
        Token after = tokens.get(i + 1);
        return switch (gap(i)) {
            case "" -> after.text().equals("s");
            case "-", ".", "," -> !after.digits();
            default -> true;
        };
    }

    private boolean quantityOrPlace(int i) {
        if (UNIT.matcher(text).region(tokens.get(i).end(), text.length()).lookingAt()) {
            return true;
        }
        int head = head(i);
        return head > 0 && NOT_A_MODEL.contains(tokens.get(head - 1).text());
    }

    private boolean cued(int i) {
        int head = head(i);
        return head > 0 && (modelBefore(head) || DETERMINERS.contains(tokens.get(head - 1).text()));
    }

    private boolean modelBefore(int i) {
        return i > 0 && MODEL_WORDS.contains(tokens.get(i - 1).text());
    }

    /** First number of the list the number stands in: 567 for each of "567, 579 and 589". */
    private int head(int i) {
        int head = i;
        while (head > 0 && LIST_GAP.matcher(gap(head - 1)).matches()) {
            int before = LIST_WORDS.contains(tokens.get(head - 1).text()) ? head - 2 : head - 1;
            boolean list = before < head - 1 || !gap(head - 1).isBlank();
            if (before < 0 || !tokens.get(before).digits() || !list || !LIST_GAP.matcher(gap(before)).matches()) {
                break;
            }
            head = before;
        }
        return head;
    }

    /** The text between a token and the next. */
    private String gap(int i) {
        return text.substring(tokens.get(i).end(), tokens.get(i + 1).start());
    }

    private static List<Token> tokens(String text) {
        List<Token> out = new ArrayList<>();
        Matcher m = TOKEN.matcher(text);
        while (m.find()) {
            out.add(new Token(m.group().replace("'", ""), m.start(), m.end()));
        }
        return out;
    }

    private static String key(String value) {
        return String.join(" ", tokens(clean(value)).stream().map(Token::text).toList());
    }

    /** Lower case, with quotes and dashes as typed on a keyboard. */
    private static String clean(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[\u2018\u2019\u2032]", "'")
                .replaceAll("[\u201C\u201D\u2033]", "\"")
                .replaceAll("[\u2010-\u2015\u2212]", "-");
    }
}
