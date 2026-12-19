package net.peaxy.gata.intake.catalog;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The value lists of a {@code CHECK} constraint, read from the text {@code pg_get_constraintdef}
 * returns.
 *
 * <p>Postgres stores {@code status IN ('A', 'B')} rewritten, so the definition reads back as
 * <pre>
 * ((status)::text = ANY ((ARRAY['A'::character varying, 'B'::character varying])::text[]))   varchar column
 * (variant = ANY (ARRAY['CONTENT'::text, 'QUESTION'::text]))                                    text column
 * (rotation = ANY (ARRAY[0, 90, 180, 270]))                                                     integer column
 * </pre>
 * Each {@code = ANY (ARRAY[...])} whose left side is a column, bare or cast, gives one list.
 * A left side that is anything else, such as {@code num_nulls(a, b) IN (0, 4)}, is not a coded
 * column and is skipped, as is a list with an element that is not a literal.
 *
 * <p>Parsing the stored text rather than the migration files, because the database is what the
 * running code meets, whatever migrations produced it.
 */
public final class CheckConstraintParser {

    /**
     * One {@code IN} list.
     *
     * @param strings true when the elements are string literals; false for numbers
     */
    public record ValueList(String column, List<String> values, boolean strings) {

        public ValueList {
            values = List.copyOf(values);
        }
    }

    private static final Pattern ANY = Pattern.compile("=\\s*ANY\\s*\\(");
    /** {@code (status)::text} or {@code (status)::character varying}, at the end of the left side. */
    private static final Pattern CAST_COLUMN = Pattern.compile("\\(([a-z_][a-z0-9_]*)\\)::[a-z ]+(?:\\[])?\\s*$");
    /** {@code rotation}, preceded by the start, a space or an opening parenthesis: not a function argument. */
    private static final Pattern BARE_COLUMN = Pattern.compile("(?:^|[\\s(])([a-z_][a-z0-9_]*)\\s*$");
    private static final Pattern NUMBER = Pattern.compile("-?\\d+(?:\\.\\d+)?");

    private CheckConstraintParser() {
    }

    /** Every list in the definition, in the order they appear. */
    public static List<ValueList> lists(String definition) {
        List<ValueList> lists = new ArrayList<>();
        Matcher any = ANY.matcher(definition);
        while (any.find()) {
            String column = column(definition.substring(0, any.start()));
            if (column == null) {
                continue;
            }
            int open = definition.indexOf("ARRAY[", any.end());
            // The array must follow ANY's own parentheses directly, not belong to a later expression.
            if (open < 0 || !definition.substring(any.end(), open).matches("\\(*")) {
                continue;
            }
            ValueList list = elements(column, definition, open + "ARRAY[".length());
            if (list != null) {
                lists.add(list);
            }
        }
        return lists;
    }

    private static @Nullable String column(String left) {
        String trimmed = left.stripTrailing();
        Matcher cast = CAST_COLUMN.matcher(trimmed);
        if (cast.find()) {
            return cast.group(1);
        }
        Matcher bare = BARE_COLUMN.matcher(trimmed);
        return bare.find() ? bare.group(1) : null;
    }

    /** The elements from {@code start} to the closing bracket; null when one is not a literal. */
    private static @Nullable ValueList elements(String column, String text, int start) {
        List<String> values = new ArrayList<>();
        boolean strings = false;
        boolean numbers = false;
        int i = start;
        while (i < text.length()) {
            while (i < text.length() && text.charAt(i) == ' ') {
                i++;
            }
            if (i >= text.length()) {
                return null;
            }
            String value;
            if (text.charAt(i) == '\'') {
                StringBuilder literal = new StringBuilder();
                i++;
                while (true) {
                    if (i >= text.length()) {
                        return null;
                    }
                    char c = text.charAt(i);
                    if (c == '\'') {
                        // A quote written twice is one quote inside the literal.
                        if (i + 1 < text.length() && text.charAt(i + 1) == '\'') {
                            literal.append('\'');
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    literal.append(c);
                    i++;
                }
                value = literal.toString();
                strings = true;
            } else {
                int end = i;
                while (end < text.length() && text.charAt(end) != ',' && text.charAt(end) != ']'
                        && text.charAt(end) != ':') {
                    end++;
                }
                value = text.substring(i, end).strip();
                if (!NUMBER.matcher(value).matches()) {
                    return null;
                }
                numbers = true;
                i = end;
            }
            // Skip a cast after the element ('A'::character varying).
            while (i < text.length() && text.charAt(i) != ',' && text.charAt(i) != ']') {
                i++;
            }
            values.add(value);
            if (i >= text.length()) {
                return null;
            }
            if (text.charAt(i) == ']') {
                return strings && numbers ? null : new ValueList(column, values, strings);
            }
            i++; // the comma
        }
        return null;
    }
}
