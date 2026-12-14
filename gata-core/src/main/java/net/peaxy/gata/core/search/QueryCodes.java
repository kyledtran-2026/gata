package net.peaxy.gata.core.search;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Part numbers, codes, and labels in a query ("MS51957-28", "AN960C10L", "6-4.3", "FDCS",
 * "7552214"): what full text search splits apart or cannot match on its own, but a person types
 * exactly. Keyword search also matches them as substrings of chunk text; how is the store's
 * business (GATA-IN: ILIKE through a trigram index).
 * <p>
 * A code is one of:
 * <ul>
 * <li>a token of at least {@value #MIN_LENGTH} characters with a digit and a letter, or a digit
 *     and a joiner (-./): "MS51957-28", "6-4.3", "7A20520";</li>
 * <li>an all-capitals word of four or more letters: an acronym or tag such as "FDCS";</li>
 * <li>a run of at least {@value #MIN_DIGITS} digits: a numeric part number, NSN without dashes, or
 *     item number ("7552214", "004512"). Spreadsheets and parts lists are full of these, and full
 *     text search alone ANDs every word of the question, so "What is part number 7552214?" finds
 *     nothing when the row says "PART NO." instead. Four digits or fewer are left out, because
 *     years, quantities, and pressures ("2024", "3000 psi") are not identifiers.</li>
 * </ul>
 * GATA-IN's evaluation measures keyword search with these codes, so GATA-CHAT extracts them the
 * same way.
 */
public final class QueryCodes {

    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9./-]*[A-Za-z0-9]");
    private static final Pattern ACRONYM = Pattern.compile("[A-Z]{4,}");
    private static final Pattern DIGITS = Pattern.compile("[0-9]+");
    public static final int MIN_LENGTH = 3;
    public static final int MIN_DIGITS = 5;
    /** Most codes taken from one query, in the order they appear. */
    public static final int MAX_CODES = 8;

    private QueryCodes() {
    }

    /** The query's codes, each once, in order, at most {@value #MAX_CODES}. */
    public static List<String> of(String query) {
        Set<String> codes = new LinkedHashSet<>();
        Matcher m = TOKEN.matcher(query);
        while (m.find() && codes.size() < MAX_CODES) {
            String t = m.group();
            if (isCode(t)) {
                codes.add(t);
            }
        }
        return List.copyOf(codes);
    }

    public static boolean isCode(String token) {
        if (DIGITS.matcher(token).matches()) {
            return token.length() >= MIN_DIGITS;
        }
        boolean digit = token.chars().anyMatch(Character::isDigit);
        boolean letter = token.chars().anyMatch(Character::isLetter);
        boolean joiner = token.chars().anyMatch(c -> c == '-' || c == '.' || c == '/');
        return token.length() >= MIN_LENGTH && digit && (letter || joiner) || ACRONYM.matcher(token).matches();
    }
}
