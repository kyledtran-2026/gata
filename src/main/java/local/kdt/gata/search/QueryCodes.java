package local.kdt.gata.search;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Part numbers, codes, and labels in a query ("MS51957-28", "AN960C10L", "6-4.3", "FDCS"): what full
 * text search splits apart and embeddings match only loosely, but a person types exactly. Keyword
 * search also matches them as substrings of chunk text, through the trigram index.
 */
final class QueryCodes {

    /** A token with a digit and a letter, or with a digit and a joiner (-./): "MS51957-28", "6-4.3", "7A20520". */
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9./-]*[A-Za-z0-9]");
    /** An all-capitals word of four or more letters: an acronym or tag such as "FDCS". */
    private static final Pattern ACRONYM = Pattern.compile("[A-Z]{4,}");
    static final int MIN_LENGTH = 3;
    static final int MAX_CODES = 8;

    private QueryCodes() {
    }

    static List<String> of(String query) {
        Set<String> codes = new LinkedHashSet<>();
        Matcher m = TOKEN.matcher(query);
        while (m.find() && codes.size() < MAX_CODES) {
            String t = m.group();
            boolean digit = t.chars().anyMatch(Character::isDigit);
            boolean letter = t.chars().anyMatch(Character::isLetter);
            boolean joiner = t.chars().anyMatch(c -> c == '-' || c == '.' || c == '/');
            if (t.length() >= MIN_LENGTH && digit && (letter || joiner) || ACRONYM.matcher(t).matches()) {
                codes.add(t);
            }
        }
        return List.copyOf(codes);
    }

    /** {@code %code%} for ILIKE, with the pattern characters in the code escaped. */
    static String likePattern(String code) {
        return "%" + code.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }
}
