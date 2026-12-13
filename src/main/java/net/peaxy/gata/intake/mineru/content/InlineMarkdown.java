package net.peaxy.gata.intake.mineru.content;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Inline Markdown from MinerU 4's {@code structured_content.json} back to {@link RichText}: the
 * text a reader sees, with inline formulas kept apart as {@link Span.InlineMath}.
 *
 * <p>MinerU writes the text conservatively, so the rules can be exact rather than heuristic:
 * <ul>
 * <li>Literal {@code * _ ` ~ $} and the other ASCII punctuation it escapes come with a backslash
 *     ({@code part\_no}, {@code \$4.50}); a backslash before punctuation is dropped.</li>
 * <li>An unescaped {@code $...$} is an inline formula, kept as LaTeX.</li>
 * <li>Unescaped {@code * _ ~} are emphasis or strike markers ({@code **bold**}) and are dropped; a
 *     Word heading's bold run arrives as {@code **HP-200 Hydraulic Pump**}.</li>
 * <li>An unescaped backtick pair is inline code; its content is kept as it is, unescaped.</li>
 * <li>A link {@code [text](url)} keeps its text; an image {@code ![alt](src)} is dropped, since
 *     images are blocks of their own.</li>
 * <li>{@code &amp;} in front of an entity name ({@code &amp;nbsp;}) is MinerU protecting text
 *     that only looks like an entity, and is turned back into {@code &}.</li>
 * </ul>
 * Pure, so every rule is unit tested.
 */
public final class InlineMarkdown {

    /** What MinerU escapes in text; CommonMark allows a backslash before any ASCII punctuation. */
    private static final String ESCAPABLE = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~";
    private static final Pattern PROTECTED_ENTITY = Pattern.compile("&amp;(?=[A-Za-z][A-Za-z0-9]*;|#[0-9]+;|#[xX][0-9A-Fa-f]+;)");

    private InlineMarkdown() {
    }

    public static RichText parse(String markdown) {
        if (markdown == null || markdown.isEmpty()) {
            return RichText.EMPTY;
        }
        List<Span> spans = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        int i = 0;
        int n = markdown.length();
        while (i < n) {
            char c = markdown.charAt(i);
            if (c == '\\' && i + 1 < n && ESCAPABLE.indexOf(markdown.charAt(i + 1)) >= 0) {
                text.append(markdown.charAt(i + 1));
                i += 2;
            } else if (c == '$') {
                int end = closing(markdown, i + 1, '$');
                if (end < 0) {
                    text.append(c); // unpaired: not a formula
                    i++;
                } else {
                    flush(text, spans);
                    String math = markdown.substring(i + 1, end).strip();
                    if (!math.isEmpty()) {
                        spans.add(new Span.InlineMath(math));
                    }
                    i = end + 1;
                }
            } else if (c == '`') {
                int run = runLength(markdown, i, '`');
                int end = markdown.indexOf("`".repeat(run), i + run);
                if (end < 0) {
                    text.append(markdown, i, i + run);
                    i += run;
                } else {
                    text.append(markdown, i + run, end); // code content is literal
                    i = end + run;
                }
            } else if (c == '!' && i + 1 < n && markdown.charAt(i + 1) == '[') {
                int after = link(markdown, i + 1);
                if (after < 0) {
                    text.append(c);
                    i++;
                } else {
                    i = after; // an image inside text: dropped
                }
            } else if (c == '[') {
                int close = closing(markdown, i + 1, ']');
                int after = link(markdown, i);
                if (after < 0 || close < 0) {
                    text.append(c);
                    i++;
                } else {
                    text.append(parse(markdown.substring(i + 1, close)).plain());
                    i = after;
                }
            } else if (c == '*' || c == '_' || c == '~') {
                i++; // emphasis and strike markers; literal ones are escaped
            } else {
                text.append(c);
                i++;
            }
        }
        flush(text, spans);
        return spans.isEmpty() ? RichText.EMPTY : new RichText(spans);
    }

    private static void flush(StringBuilder text, List<Span> spans) {
        if (!text.isEmpty()) {
            spans.add(new Span.Text(PROTECTED_ENTITY.matcher(text).replaceAll("&")));
            text.setLength(0);
        }
    }

    /** Index of the next unescaped {@code close} from {@code from}, or -1. */
    private static int closing(String s, int from, char close) {
        for (int k = from; k < s.length(); k++) {
            char c = s.charAt(k);
            if (c == '\\') {
                k++;
            } else if (c == close) {
                return k;
            }
        }
        return -1;
    }

    /**
     * For {@code [text](target)} starting at {@code open}: the index after its closing parenthesis,
     * or -1 when it is not a link. Parentheses inside the target are balanced.
     */
    private static int link(String s, int open) {
        int close = closing(s, open + 1, ']');
        if (close < 0 || close + 1 >= s.length() || s.charAt(close + 1) != '(') {
            return -1;
        }
        int depth = 0;
        for (int k = close + 1; k < s.length(); k++) {
            char c = s.charAt(k);
            if (c == '\\') {
                k++;
            } else if (c == '(') {
                depth++;
            } else if (c == ')' && --depth == 0) {
                return k + 1;
            }
        }
        return -1;
    }

    private static int runLength(String s, int from, char c) {
        int k = from;
        while (k < s.length() && s.charAt(k) == c) {
            k++;
        }
        return k - from;
    }
}
