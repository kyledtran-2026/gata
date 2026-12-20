package net.peaxy.gata.intake.learning.induction;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The leading tokens of a heading candidate, reduced to a shape (claude/extraction-learning-plan.md,
 * section 5, step 2): what numbering templates are matched against.
 *
 * <ul>
 * <li>{@code code}: the number's tokens and separators. {@code N} is 1 to 3 digits, {@code R} a Roman
 *     numeral, {@code L} a capital (one or two before a dash, as in "FP-2"), {@code l} one lower-case
 *     letter; separators are {@code -} and {@code .}; a parenthesized number is {@code (N)} or
 *     {@code (l)}; a period after the number is kept ({@code N-N.} for "6-1.").</li>
 * <li>{@code keyword}: CHAPTER, SECTION, APPENDIX, PART or ARTICLE when the candidate starts with
 *     one, with the case it is printed in; its number follows ({@code SECTION R}).</li>
 * <li>{@code follow}: how the text after the number starts.</li>
 * </ul>
 *
 * "6-4.1 General." is {@code N-N.N} followed by UPPER; "APPENDIX B" is APPENDIX {@code L};
 * "(a) Remove" is {@code (l)}. A candidate without a number or keyword has no shape.
 *
 * <p>Two readings need a rule. A single capital is a letter ({@code L}) unless it follows SECTION,
 * PART or ARTICLE, where I, V and X are Roman numerals; two or more of IVXLC are Roman anywhere. And
 * OCR sometimes loses the space after a Roman numeral ("SECTION IIGROUP ASSEMBLY"): Roman letters
 * followed directly by three capitals are still the number.
 *
 * @param number the number as printed, without parentheses or a trailing period ("6-4.1", "B", "a")
 * @param parts  the number's tokens ("6", "4", "1")
 * @param rest   the text after the number and its separators
 */
public record HeadingShape(@Nullable Keyword keyword, @Nullable KeywordCase keywordCase, String code, String number,
                           List<String> parts, Follow follow, String rest) {

    public enum Keyword {
        CHAPTER, SECTION, APPENDIX, PART, ARTICLE;

        /** Keywords after which a single I, V or X is a Roman numeral rather than a letter. */
        boolean romanSingles() {
            return this == SECTION || this == PART || this == ARTICLE;
        }
    }

    /** How a keyword is printed. */
    public enum KeywordCase {
        UPPER, TITLE, LOWER
    }

    /** How the text after the number starts: a capital, a lower-case letter, something else, or nothing. */
    public enum Follow {
        UPPER, LOWER, OTHER, NONE
    }

    public HeadingShape {
        parts = List.copyOf(parts);
    }

    private static final Pattern KEYWORD = Pattern.compile("^(?i)(chapter|section|appendix|part|article)\\s+");
    /** Roman letters glued to a capitalized title by OCR: the numeral is the letters before three capitals. */
    private static final Pattern GLUED_ROMAN = Pattern.compile("^([IVXLC]{1,4})(?=[A-Z]{3})");
    private static final Pattern KEYWORD_NUMBER = Pattern.compile("^(\\d{1,3}|[IVXLC]{1,5}|[A-Z])(?=$|[\\s.:\\-–)])");
    private static final Pattern PARENTHESIZED = Pattern.compile("^\\((\\d{1,2}|[a-z])\\)(?=\\s|$)");
    /** "6-4.1", "2.3", "12", "B-3", "FP-2": digits or one or two capitals, then dash or dot parts. */
    private static final Pattern DOTTED = Pattern.compile("^(\\d{1,3}|[A-Z]{1,2}(?=-\\d))((?:[-.]\\d{1,3})*)(\\.?)(?=\\s|$)");
    private static final Pattern ROMAN_ALONE = Pattern.compile("^([IVXLC]{2,5})(\\.?)(?=\\s|$)");
    private static final Pattern SEPARATORS = Pattern.compile("^[\\s.:\\-–]+");

    /** The shape of a candidate's text; null when it starts with neither a number nor a keyword. */
    public static @Nullable HeadingShape of(String text) {
        String t = text.strip();
        Matcher k = KEYWORD.matcher(t);
        if (k.find()) {
            return keyworded(t, k);
        }
        Matcher p = PARENTHESIZED.matcher(t);
        if (p.find()) {
            String number = p.group(1);
            String code = Character.isDigit(number.charAt(0)) ? "(N)" : "(l)";
            return withRest(null, null, code, number, List.of(number), t.substring(p.end()));
        }
        Matcher d = DOTTED.matcher(t);
        if (d.find()) {
            List<String> parts = new ArrayList<>();
            StringBuilder code = new StringBuilder();
            String first = d.group(1);
            parts.add(first);
            code.append(Character.isDigit(first.charAt(0)) ? "N" : "L");
            String tail = d.group(2);
            for (int i = 0; i < tail.length(); ) {
                char sep = tail.charAt(i++);
                int start = i;
                while (i < tail.length() && Character.isDigit(tail.charAt(i))) {
                    i++;
                }
                parts.add(tail.substring(start, i));
                code.append(sep).append('N');
            }
            String number = first + tail;
            code.append(d.group(3));
            return withRest(null, null, code.toString(), number, parts, t.substring(d.end()));
        }
        Matcher r = ROMAN_ALONE.matcher(t);
        if (r.find()) {
            return withRest(null, null, "R" + r.group(2), r.group(1), List.of(r.group(1)), t.substring(r.end()));
        }
        return null;
    }

    private static @Nullable HeadingShape keyworded(String t, Matcher k) {
        String word = k.group(1);
        Keyword keyword = Keyword.valueOf(word.toUpperCase(Locale.ROOT));
        KeywordCase wordCase = word.equals(word.toUpperCase(Locale.ROOT)) ? KeywordCase.UPPER
                : word.equals(word.toLowerCase(Locale.ROOT)) ? KeywordCase.LOWER : KeywordCase.TITLE;
        String after = t.substring(k.end());
        String number;
        int end;
        Matcher glued = GLUED_ROMAN.matcher(after);
        Matcher plain = KEYWORD_NUMBER.matcher(after);
        if (plain.find()) {
            number = plain.group(1);
            end = plain.end();
        } else if (keyword.romanSingles() && glued.find()) {
            number = glued.group(1);
            end = glued.end();
        } else {
            return null; // "Chapter overview", "Part of the assembly": a keyword without a number
        }
        String code;
        if (Character.isDigit(number.charAt(0))) {
            code = "N";
        } else if (number.matches("[IVXLC]+") && (number.length() > 1 || keyword.romanSingles())) {
            code = "R";
        } else if (number.length() == 1) {
            code = "L";
        } else {
            return null; // two or more capitals that are not Roman: a word, not a number
        }
        return withRest(keyword, wordCase, code, number, List.of(number), after.substring(end));
    }

    private static HeadingShape withRest(@Nullable Keyword keyword, @Nullable KeywordCase keywordCase, String code,
                                         String number, List<String> parts, String after) {
        String rest = SEPARATORS.matcher(after).replaceFirst("").strip();
        Follow follow = rest.isEmpty() ? Follow.NONE
                : Character.isUpperCase(rest.charAt(0)) ? Follow.UPPER
                : Character.isLowerCase(rest.charAt(0)) ? Follow.LOWER
                : Follow.OTHER;
        return new HeadingShape(keyword, keywordCase, code, number, parts, follow, rest);
    }

    /** The shape as one line, for reports and tests: "SECTION R UPPER", "N-N.N UPPER". */
    public String describe() {
        return (keyword == null ? "" : keyword + " ") + code + " " + follow;
    }
}
