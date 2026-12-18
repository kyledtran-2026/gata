package net.peaxy.gata.intake.authored.text;

import net.peaxy.gata.intake.authored.ContentListJson;
import org.commonmark.Extension;
import org.commonmark.ext.front.matter.YamlFrontMatterBlock;
import org.commonmark.ext.front.matter.YamlFrontMatterExtension;
import org.commonmark.ext.front.matter.YamlFrontMatterVisitor;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.BlockQuote;
import org.commonmark.node.Code;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.Heading;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.ListBlock;
import org.commonmark.node.Node;
import org.commonmark.node.OrderedList;
import org.commonmark.node.Paragraph;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.Text;
import org.commonmark.node.ThematicBreak;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Markdown to content-list blocks for step 210. Pure, so every rule is tested on strings.
 *
 * <p>commonmark-java parses the file into a syntax tree (CommonMark with GFM tables and YAML front
 * matter), and each top-level node becomes blocks:
 *
 * <ul>
 * <li><b>Headings</b> become titles with the author's level, so {@code ##} nests under {@code #}.</li>
 * <li><b>Paragraphs</b> become paragraphs, with inline markup dropped and line breaks inside a
 *     paragraph joined. Link and image text is kept; URLs are not, because they are noise in a chunk
 *     and a search for them is rare. A paragraph holding only images is dropped: the image files are
 *     not part of the upload, so there is nothing to describe.</li>
 * <li><b>Lists</b> become one list per Markdown list, nested items flattened in order with two
 *     spaces per level, and ordered items keeping their numbers, because "3. Remove the panel" is a
 *     procedure step.</li>
 * <li><b>Code blocks</b> (fenced or indented) become code, with the fence's language.</li>
 * <li><b>GFM tables</b> become tables, rendered to HTML, the form step 320 reads; a header row is
 *     part of the syntax, so the first row is always the header. An HTML {@code <table>} written
 *     into the file is passed on the same way.</li>
 * <li><b>Block quotes</b> are unwrapped. A GitHub alert ({@code > [!WARNING]}) becomes
 *     "WARNING: ...", the form the extraction profile recognizes as an admonition; so does
 *     {@code > **WARNING:** ...}, because the bold markers are dropped.</li>
 * <li><b>Front matter</b> is not text. Its {@code title}, when the file does not open with a level-1
 *     heading, becomes a level-1 title, so the document line of every chunk names the document.</li>
 * <li>Thematic breaks and other raw HTML are layout and are dropped.</li>
 * </ul>
 *
 * <p>The parser and renderer are thread-safe and built once.
 */
public final class MarkdownContentList {

    private static final List<Extension> EXTENSIONS = List.of(TablesExtension.create(), YamlFrontMatterExtension.create());
    private static final Parser PARSER = Parser.builder().extensions(EXTENSIONS).build();
    private static final HtmlRenderer HTML = HtmlRenderer.builder().extensions(EXTENSIONS).build();

    /** GitHub's alert syntax, as the first words of a block quote. */
    private static final Pattern ALERT = Pattern.compile("^\\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)]\\s*",
            Pattern.CASE_INSENSITIVE);
    /** An HTML block that is a whole table. One cut by a blank line has no closing tag and is dropped. */
    private static final Pattern HTML_TABLE = Pattern.compile("(?is)^\\s*<table\\b.*</table>\\s*$");

    private MarkdownContentList() {
    }

    public static List<Map<String, Object>> blocks(String markdown) {
        Node doc = PARSER.parse(markdown);
        List<Map<String, Object>> out = new ArrayList<>();
        String fmTitle = frontMatterTitle(doc);
        if (fmTitle != null && !(firstContent(doc) instanceof Heading h && h.getLevel() == 1)) {
            out.add(ContentListJson.title(fmTitle, 1));
        }
        children(doc, out);
        return out;
    }

    private static void children(Node parent, List<Map<String, Object>> out) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNext()) {
            block(n, out);
        }
    }

    private static void block(Node node, List<Map<String, Object>> out) {
        switch (node) {
            case Heading h -> {
                String text = text(h);
                if (!text.isEmpty()) {
                    out.add(ContentListJson.title(text, h.getLevel()));
                }
            }
            case Paragraph p -> {
                String text = text(p);
                if (!text.isEmpty() && !onlyImages(p)) {
                    out.add(ContentListJson.paragraph(text));
                }
            }
            case ListBlock l -> {
                List<String> items = new ArrayList<>();
                items(l, 0, items);
                if (!items.isEmpty()) {
                    out.add(ContentListJson.list(items));
                }
            }
            case FencedCodeBlock c -> code(language(c.getInfo()), c.getLiteral(), out);
            case IndentedCodeBlock c -> code(null, c.getLiteral(), out);
            case TableBlock t -> out.add(ContentListJson.table("", HTML.render(t)));
            case BlockQuote q -> blockQuote(q, out);
            case HtmlBlock h -> {
                if (HTML_TABLE.matcher(h.getLiteral()).matches()) {
                    out.add(ContentListJson.table("", h.getLiteral().strip()));
                }
            }
            case YamlFrontMatterBlock f -> {
                // metadata, not text; its title was taken in blocks()
            }
            case ThematicBreak b -> {
                // layout
            }
            default -> {
                // Link reference definitions and anything an extension adds: its text, if any.
                String text = text(node);
                if (!text.isEmpty()) {
                    out.add(ContentListJson.paragraph(text));
                }
            }
        }
    }

    /** The quote's blocks, with a GitHub alert marker on the first paragraph turned into "WARNING: ". */
    private static void blockQuote(BlockQuote q, List<Map<String, Object>> out) {
        int from = out.size();
        children(q, out);
        if (out.size() > from && "paragraph".equals(out.get(from).get("type"))) {
            String text = paragraphText(out.get(from));
            Matcher m = ALERT.matcher(text);
            if (m.find()) {
                String rest = text.substring(m.end()).strip();
                String label = m.group(1).toUpperCase();
                out.set(from, ContentListJson.paragraph(rest.isEmpty() ? label : label + ": " + rest));
            }
        }
    }

    private static void code(@Nullable String language, String literal, List<Map<String, Object>> out) {
        String body = literal.stripTrailing();
        if (!body.isBlank()) {
            out.add(ContentListJson.code(language, body));
        }
    }

    /** Items depth first; nested items are separate items, so each stays one line of the list. */
    private static void items(ListBlock list, int depth, List<String> out) {
        Integer start = list instanceof OrderedList o ? o.getMarkerStartNumber() : null;
        int number = start == null ? 1 : start;
        for (Node item = list.getFirstChild(); item != null; item = item.getNext(), number++) {
            StringBuilder text = new StringBuilder();
            List<ListBlock> nested = new ArrayList<>();
            for (Node c = item.getFirstChild(); c != null; c = c.getNext()) {
                String part = switch (c) {
                    case ListBlock l -> {
                        nested.add(l);
                        yield "";
                    }
                    // A command inside a step ("1. Run:" then a fenced block) belongs to the step.
                    case FencedCodeBlock f -> f.getLiteral().strip();
                    case IndentedCodeBlock f -> f.getLiteral().strip();
                    default -> text(c);
                };
                if (!part.isEmpty()) {
                    text.append(text.isEmpty() ? "" : " ").append(part);
                }
            }
            if (!text.isEmpty()) {
                String marker = list instanceof OrderedList ? number + ". " : "";
                out.add("  ".repeat(depth) + marker + text);
            }
            for (ListBlock l : nested) {
                items(l, depth + 1, out);
            }
        }
    }

    /** Inline text without URLs or markup: link and image text kept, code spans kept in backticks. */
    static String text(Node node) {
        StringBuilder sb = new StringBuilder();
        node.accept(new AbstractVisitor() {
            @Override
            public void visit(Text t) {
                sb.append(t.getLiteral());
            }

            @Override
            public void visit(Code c) {
                sb.append('`').append(c.getLiteral()).append('`');
            }

            @Override
            public void visit(SoftLineBreak b) {
                sb.append(' ');
            }

            @Override
            public void visit(HardLineBreak b) {
                sb.append('\n');
            }

            @Override
            public void visit(HtmlInline h) {
                // markup such as <br> or <sub>, not text
            }
        });
        return sb.toString().strip();
    }

    /** A paragraph of images only, the line breaks and spaces between them aside. */
    private static boolean onlyImages(Paragraph p) {
        boolean image = false;
        for (Node c = p.getFirstChild(); c != null; c = c.getNext()) {
            switch (c) {
                case Image i -> image = true;
                case SoftLineBreak b -> { }
                case HardLineBreak b -> { }
                case Text t when t.getLiteral().isBlank() -> { }
                default -> {
                    return false;
                }
            }
        }
        return image;
    }

    private static @Nullable String language(@Nullable String info) {
        if (info == null || info.isBlank()) {
            return null;
        }
        return info.strip().split("\\s+", 2)[0];
    }

    private static @Nullable String frontMatterTitle(Node doc) {
        YamlFrontMatterVisitor v = new YamlFrontMatterVisitor();
        doc.accept(v);
        List<String> title = v.getData().get("title");
        if (title == null || title.isEmpty()) {
            return null;
        }
        String t = title.getFirst().strip();
        if (t.length() >= 2 && (t.startsWith("\"") && t.endsWith("\"") || t.startsWith("'") && t.endsWith("'"))) {
            t = t.substring(1, t.length() - 1).strip();
        }
        return t.isEmpty() ? null : t;
    }

    private static @Nullable Node firstContent(Node doc) {
        Node n = doc.getFirstChild();
        while (n instanceof YamlFrontMatterBlock) {
            n = n.getNext();
        }
        return n;
    }

    private static String paragraphText(Map<String, Object> paragraph) {
        Map<?, ?> content = (Map<?, ?>) paragraph.get("content");
        List<?> spans = (List<?>) content.get("paragraph_content");
        return (String) ((Map<?, ?>) spans.getFirst()).get("content");
    }
}
