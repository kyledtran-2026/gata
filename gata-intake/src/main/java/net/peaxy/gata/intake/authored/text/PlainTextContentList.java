package net.peaxy.gata.intake.authored.text;

import net.peaxy.gata.intake.authored.ContentListJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Plain text to content-list blocks for step 210. Pure, so every rule is tested on strings.
 *
 * <p>No headings are made here. Paragraphs go to the extraction profile like MinerU's, so
 * numbered headings ("6-4.3 Removal", "2.1 Wiring") open sections as they do in a PDF, and WARNING
 * and NOTE paragraphs become admonitions. A plain-text title is not guessed: an all-capitals line
 * is as often a label as a heading, and a wrong section is worse than none.
 *
 * <ul>
 * <li>Paragraphs are separated by blank lines, form feeds (a printed page break), and rule lines
 *     ("=====", "-----"), which underline a heading or divide parts.</li>
 * <li>Lines of a paragraph are joined with a space: plain text is wrapped by hand, and the
 *     chunker splits by sentence, not by line. A word broken by a hyphen at the end of a line is
 *     joined without one when the next line starts in lower case.</li>
 * <li>A paragraph whose lines are mostly split into columns by runs of spaces or tabs is kept as
 *     preformatted text, because its alignment is what makes it readable (a table drawn in text).</li>
 * <li>Bullet lines ("-", "*", "•", "1.", "a)") make a list; a lead-in line before them stays a
 *     paragraph, so the chunker keeps "Do the following:" with its list. An indented line inside a
 *     list is the wrapped end of the item before it. A single numbered line on its own ("1. SCOPE")
 *     stays a paragraph, so the profile can take it as a heading.</li>
 * </ul>
 */
public final class PlainTextContentList {

    private static final Pattern BREAK_LINE = Pattern.compile("^[ \\t]*(?:[=\\-*_~#]{3,}[ \\t]*)?$");
    private static final Pattern BULLET = Pattern.compile("^\\s*(?:[-*•]|\\d{1,3}[.)]|[a-z][.)])\\s+\\S.*");
    /** Two words separated by two or more spaces or a tab: a column gap. */
    private static final Pattern COLUMN_GAP = Pattern.compile("\\S(?: {2,}|\\t)\\S");

    private PlainTextContentList() {
    }

    public static List<Map<String, Object>> blocks(String text) {
        List<Map<String, Object>> out = new ArrayList<>();
        List<String> paragraph = new ArrayList<>();
        for (String line : text.replace("\f", "\n\n").split("\n", -1)) {
            if (BREAK_LINE.matcher(line).matches()) {
                emitParagraph(paragraph, out);
                paragraph = new ArrayList<>();
            } else {
                paragraph.add(line.stripTrailing());
            }
        }
        emitParagraph(paragraph, out);
        return out;
    }

    private static void emitParagraph(List<String> lines, List<Map<String, Object>> out) {
        if (lines.isEmpty()) {
            return;
        }
        if (columnar(lines)) {
            out.add(ContentListJson.code(null, String.join("\n", lines)));
        } else {
            runs(lines, out);
        }
    }

    /** At least two lines, and at least half of them with a column gap. */
    static boolean columnar(List<String> lines) {
        long gapped = lines.stream().filter(l -> COLUMN_GAP.matcher(l.strip()).find()).count();
        return lines.size() >= 2 && gapped * 2 >= lines.size();
    }

    /** Splits a paragraph into prose and bullet runs, in order. */
    private static void runs(List<String> lines, List<Map<String, Object>> out) {
        List<String> run = new ArrayList<>();
        boolean bullets = false;
        for (String line : lines) {
            boolean bullet = BULLET.matcher(line).matches();
            if (!bullet && bullets && !run.isEmpty() && Character.isWhitespace(line.charAt(0))) {
                run.set(run.size() - 1, joinLine(run.getLast(), line.strip()));
                continue;
            }
            if (!run.isEmpty() && bullet != bullets) {
                emitRun(run, bullets, out);
                run = new ArrayList<>();
            }
            bullets = bullet;
            run.add(line.strip());
        }
        emitRun(run, bullets, out);
    }

    private static void emitRun(List<String> run, boolean bullets, List<Map<String, Object>> out) {
        if (run.isEmpty()) {
            return;
        }
        // One numbered line alone ("1. SCOPE") is a heading or a sentence, not a list; the profile decides.
        boolean lone = run.size() == 1 && !run.getFirst().matches("^[-*•]\\s+.*");
        if (bullets && !lone) {
            out.add(ContentListJson.list(run.stream().map(PlainTextContentList::withoutBullet).toList()));
            return;
        }
        String text = run.getFirst();
        for (String line : run.subList(1, run.size())) {
            text = joinLine(text, line);
        }
        out.add(ContentListJson.paragraph(text));
    }

    /** "- Item" and "* Item" lose the mark, which the list says; "1. Step" keeps its number. */
    private static String withoutBullet(String item) {
        return item.matches("^[-*•]\\s+.*") ? item.substring(1).strip() : item;
    }

    /** A line joined to the text before it: "main-" and "tenance" make "maintenance". */
    static String joinLine(String before, String line) {
        if (before.endsWith("-") && before.length() > 1 && Character.isLetter(before.charAt(before.length() - 2))
                && !line.isEmpty() && Character.isLowerCase(line.charAt(0))) {
            return before.substring(0, before.length() - 1) + line;
        }
        return before + " " + line;
    }
}
