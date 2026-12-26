package net.peaxy.gata.intake.facets;

import net.peaxy.gata.core.util.Hashes;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * What the chat model is shown about one document, and the document's own words in it.
 *
 * <p>A manual's first pages usually name what it covers, but not always: some print only "OPERATOR'S
 * MANUAL" and name the trucks in a table on page 40. So the input also has the passages of the whole
 * document that name a model, the most frequent first ({@link #mentions}).
 *
 * <p>Built from what step 400 stored, so the model reads the repaired text. Only printed text is used,
 * never a description another model wrote: a facet has to be backed by what the document prints.
 *
 * @param prompt the text sent
 * @param source the document's words alone, without GATA's labels and counts. Evidence is looked for
 *               here, so a number GATA wrote ("14 times") can never back a facet
 */
public record FacetInput(String prompt, String source) {

    /**
     * A printed passage of the document, in document order.
     *
     * @param page 0-based; 0 for a document without pages
     */
    public record Passage(int page, String text) {
    }

    /**
     * @param documentLine first line of the chunk headers: subject or file name in words, printed id, title
     * @param tenantNames  customer and project name; "Peterbilt" in one makes "Peterbilt 579" a mention
     * @param headings     headings of chapters and appendices, in order
     */
    public record Document(String fileName, @Nullable String documentLine, @Nullable String printedId,
                           List<String> tenantNames, List<String> headings, List<Passage> passages) {
    }

    /** A passage that names a model, with how often it is printed and the page it is first on (from 1). */
    record Mention(String text, int count, int firstPage) {
    }

    static final int MAX_MENTIONS = 20;
    static final int MAX_HEADINGS = 40;

    private static final String CODE = "\\p{Lu}{0,3}-?\\d{2,4}\\p{Lu}{0,2}(?![\\p{L}\\p{N}])";
    private static final String CODES = CODE + "(?:\\s*(?:[,/&]\\s*(?i:and\\s+|or\\s+)?|(?i:\\band\\b|\\bor\\b)\\s*)" + CODE + ")*";
    private static final Pattern MODEL_MENTION = Pattern.compile("(?<!\\p{L})(?i:models?)\\s*[:#]?\\s*" + CODES);
    /** Words of names and titles that say nothing about a make; "SERVICE 500" is not a truck. */
    private static final Set<String> NOT_A_NAME = Set.of("manual", "manuals", "operator", "operators", "service",
            "maintenance", "repair", "owner", "owners", "guide", "handbook", "model", "models", "truck", "trucks",
            "document", "documents", "print", "conventional", "medium", "heavy", "duty", "section", "chapter", "volume",
            "edition", "revision", "january", "february", "march", "april", "june", "july", "august", "september",
            "october", "november", "december", "steer", "drive", "auto", "automated", "automatic", "start", "stop",
            "speed", "spec", "specification", "specifications", "sheet", "cover", "covers", "company");

    /** The text sent, at most about {@code maxChars} long. Opening pages get what headings and mentions leave. */
    public static FacetInput of(Document doc, int openingPages, int maxChars) {
        List<String> source = new ArrayList<>();
        StringBuilder head = new StringBuilder("File name: ").append(FacetText.clean(doc.fileName())).append('\n');
        source.add(doc.fileName());
        if (doc.documentLine() != null && !doc.documentLine().isBlank()) {
            String line = cut(FacetText.clean(doc.documentLine()), 400);
            head.append("Title: ").append(line).append('\n');
            source.add(line);
        }
        if (doc.printedId() != null && !doc.printedId().isBlank()) {
            head.append("Printed id: ").append(FacetText.clean(doc.printedId())).append('\n');
            source.add(doc.printedId());
        }

        StringBuilder tail = new StringBuilder();
        List<String> headings = within(doc.headings().stream().map(FacetText::clean).filter(h -> !h.isEmpty())
                .distinct().limit(MAX_HEADINGS).map(h -> cut(h, 120)).toList(), maxChars * 15 / 100);
        if (!headings.isEmpty()) {
            tail.append("\nChapters:\n");
            headings.forEach(h -> tail.append("- ").append(h).append('\n'));
            source.addAll(headings);
        }
        int budget = maxChars * 25 / 100;
        List<Mention> mentions = mentions(doc);
        if (!mentions.isEmpty()) {
            tail.append("\nPassages of the whole document that name a model, most frequent first:\n");
            for (Mention m : mentions) {
                budget -= m.text().length() + 40;
                if (budget < 0) {
                    break;
                }
                tail.append("- \"").append(m.text()).append("\" (").append(m.count()).append(m.count() == 1 ? " time" : " times")
                        .append(", first on page ").append(m.firstPage()).append(")\n");
                source.add(m.text());
            }
        }

        StringBuilder opening = new StringBuilder();
        int room = maxChars - head.length() - tail.length() - 40;
        for (Passage p : doc.passages()) {
            if (p.page() >= openingPages || room <= 0) {
                break;
            }
            String text = cut(FacetText.clean(p.text()), room);
            opening.append(text).append('\n');
            room -= text.length() + 1;
        }
        if (!opening.isEmpty()) {
            head.append("\nFirst pages:\n<<<\n").append(opening).append(">>>\n");
            source.add(opening.toString());
        }
        return new FacetInput(head.append(tail).toString(), String.join("\n", source));
    }

    /** Hash of the text sent: a document whose hash, model and prompt are unchanged is not asked again. */
    public String sha256() {
        return Hashes.sha256Hex(prompt);
    }

    /**
     * Passages that print "Model" or a name from the file name, title, customer or project before a
     * number, the most frequent first and at most {@value #MAX_MENTIONS}. Counted without regard to case.
     */
    static List<Mention> mentions(Document doc) {
        Set<String> names = new LinkedHashSet<>();
        List<String> from = new ArrayList<>(doc.tenantNames());
        from.add(doc.fileName());
        from.add(doc.documentLine() == null ? "" : doc.documentLine());
        for (String text : from) {
            for (String word : FacetText.tokens(text)) {
                if (word.length() >= 4 && !Character.isDigit(word.charAt(0)) && !NOT_A_NAME.contains(word)
                        && !FacetText.KINDS_OF_PARTS.contains(word)) {
                    names.add(word);
                }
            }
        }
        List<Pattern> patterns = new ArrayList<>(List.of(MODEL_MENTION));
        if (!names.isEmpty()) {
            patterns.add(Pattern.compile("(?<!\\p{L})(?i:" + names.stream().map(Pattern::quote).collect(Collectors.joining("|"))
                    + ")\\s+(?:(?i:models?)\\s+)?" + CODES));
        }
        Map<String, Mention> found = new LinkedHashMap<>();
        for (Passage p : doc.passages()) {
            String text = FacetText.clean(p.text());
            Set<Integer> ends = new HashSet<>();
            for (Pattern pattern : patterns.reversed()) { // "Peterbilt Model 520" before the "Model 520" inside it
                Matcher m = pattern.matcher(text);
                while (m.find()) {
                    if (ends.add(m.end())) {
                        String printed = cut(m.group(), 120);
                        found.merge(printed.toLowerCase(Locale.ROOT), new Mention(printed, 1, p.page() + 1),
                                (a, b) -> new Mention(a.text(), a.count() + 1, a.firstPage()));
                    }
                }
            }
        }
        return found.values().stream()
                .sorted(Comparator.comparingInt(Mention::count).reversed().thenComparingInt(Mention::firstPage))
                .limit(MAX_MENTIONS).toList();
    }

    private static List<String> within(List<String> lines, int budget) {
        List<String> out = new ArrayList<>();
        int left = budget;
        for (String line : lines) {
            left -= line.length() + 3;
            if (left < 0) {
                break;
            }
            out.add(line);
        }
        return out;
    }

    /** Cut at a space, so no number is shown in part: "3480" must not become "348". */
    static String cut(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        int space = text.lastIndexOf(' ', max);
        return space <= 0 ? "" : text.substring(0, space);
    }
}
