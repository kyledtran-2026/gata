package net.peaxy.gata.intake.facets;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.peaxy.gata.core.facet.FacetKind;

/**
 * How facet values are written, compared and abbreviated. Pure, and used for the model's values and
 * a reviewer's alike, so both end up as the same row.
 */
public final class FacetText {

    /** As gata_document_facets.value. */
    public static final int MAX_VALUE = 200;

    private static final Pattern SPACES = Pattern.compile("\\s+");
    private static final Pattern MODEL_WORD = Pattern.compile("(?i)^models?(?![\\p{L}])[\\s:#]*");
    /** Between models in "325, 330 and 337"; a hyphen is not one, because it is part of "PX-9". */
    private static final Pattern LIST = Pattern.compile("\\s*(?:[,;/&]|(?<![\\p{L}\\p{N}])(?:and|or)(?![\\p{L}\\p{N}]))\\s*",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NOT_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern LETTERS_THEN_DIGITS = Pattern.compile("(?<=\\p{L}) (?=\\p{N})");
    /** "PX-9", "T680", "MX13": letters and digits printed as one code. */
    private static final Pattern CODE = Pattern.compile(
            "(?<![\\p{L}\\p{N}])(\\p{L}{1,6})-?(\\d{1,4}\\p{L}{0,2})(?![\\p{L}\\p{N}])");

    /**
     * Words for a kind of part, in lower case. One before a number says nothing about a model: an index
     * prints "Transmission 27, 33", and those are pages.
     */
    static final Set<String> KINDS_OF_PARTS = Set.of("transmission", "transmissions", "engine", "engines", "axle",
            "axles", "brake", "brakes", "clutch", "clutches", "motor", "motors", "pump", "pumps", "suspension", "steering",
            "driveline", "drivelines", "gearbox", "chassis", "system", "systems");

    private FacetText() {
    }

    /** One line, spaces collapsed, typographic quotes and dashes as typed on a keyboard. */
    public static String clean(String text) {
        String t = Normalizer.normalize(text, Normalizer.Form.NFKC)
                .replaceAll("[\u2018\u2019\u201B\u2032]", "'")
                .replaceAll("[\u201C\u201D\u2033]", "\"")
                .replaceAll("[\u2010-\u2015\u2212]", "-");
        return SPACES.matcher(t).replaceAll(" ").strip();
    }

    /** {@link #clean} in lower case: the form in which evidence is looked for. */
    static String folded(String text) {
        return clean(text).toLowerCase(Locale.ROOT);
    }

    /** Lower-case words and digit runs; "MODEL535" is two, "operators_manual" is two, "Operator's" is "operators". */
    static List<String> tokens(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile("\\p{L}+|\\d+").matcher(folded(text).replace("'", ""));
        while (m.find()) {
            out.add(m.group());
        }
        return out;
    }

    /**
     * The value as stored. A model is stored without the word "model" and without its make, which has a
     * row of its own: "Peterbilt Model 330", "Model 330" and "330" are one model.
     *
     * @param makes the document's makes, as printed
     */
    public static String value(FacetKind kind, String value, Collection<String> makes) {
        String v = clean(value);
        if (kind != FacetKind.MODEL) {
            return v;
        }
        String before;
        do {
            before = v;
            v = MODEL_WORD.matcher(v).replaceFirst("");
            for (String make : makes) {
                String m = clean(make);
                if (!m.isEmpty() && v.length() > m.length() && v.regionMatches(true, 0, m + " ", 0, m.length() + 1)) {
                    v = v.substring(m.length() + 1).strip();
                }
            }
        } while (!v.equals(before));
        return v;
    }

    /**
     * The models of a list the model wrote as one value ("325, 330 and 337"). Split only when every
     * part has a digit, so a name with a comma or an "and" in it stays whole.
     */
    static List<String> split(FacetKind kind, String value) {
        if (kind != FacetKind.MODEL && kind != FacetKind.YEAR) {
            return List.of(value);
        }
        List<String> parts = LIST.splitAsStream(clean(value)).filter(p -> !p.isBlank()).toList();
        boolean list = parts.size() > 1 && parts.stream().allMatch(p -> p.chars().anyMatch(Character::isDigit));
        return list ? parts : List.of(value);
    }

    /**
     * What makes two values the same facet: letters and digits in lower case, with one space between
     * words and none between a letter and a digit. "PX-9", "PX 9" and "px9" have one key, so a rejected
     * value is not proposed again under another spelling. Empty for a value without letters or digits.
     */
    public static String key(String value) {
        String words = NOT_WORD.matcher(folded(value).replace("'", "")).replaceAll(" ").strip();
        return LETTERS_THEN_DIGITS.matcher(words).replaceAll("");
    }

    /**
     * Other ways people write the value's codes: "PACCAR PX-9" gives "PX-9", "PX9" and "PX 9". The value
     * itself is not repeated. Makes, years and document types have none: their words are found as written.
     */
    public static List<String> aliases(FacetKind kind, String value) {
        if (kind != FacetKind.MODEL && kind != FacetKind.COMPONENT) {
            return List.of();
        }
        Set<String> out = new LinkedHashSet<>();
        Matcher m = CODE.matcher(clean(value));
        while (m.find()) {
            out.add(m.group(1) + "-" + m.group(2));
            out.add(m.group(1) + m.group(2));
            out.add(m.group(1) + " " + m.group(2));
        }
        out.removeIf(a -> a.equalsIgnoreCase(clean(value)));
        return List.copyOf(out);
    }
}
