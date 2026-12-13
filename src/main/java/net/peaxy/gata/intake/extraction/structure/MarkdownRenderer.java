package net.peaxy.gata.intake.extraction.structure;

import java.util.stream.Collectors;

/**
 * Renders a structured document, or one section's own units, as Markdown: the form chunks and
 * LLM prompts use. Admonitions become block quotes with the label in bold, so a model reading a
 * chunk sees which text is a safety statement. Tables become GFM tables; pages whose rows were not
 * extracted are named so an answer never presents a partial table as complete.
 */
public final class MarkdownRenderer {

    private MarkdownRenderer() {
    }

    public static String render(StructuredDocument doc) {
        StringBuilder out = new StringBuilder();
        if (doc.title() != null) {
            out.append("# ").append(doc.title()).append("\n\n");
        }
        for (StructuredDocument.SectionPath path : doc.sections()) {
            Section s = path.section();
            if (s.kind() != SectionKind.ROOT) {
                int level = Math.min(path.ancestors().size() + 2, 6);
                out.append("#".repeat(level)).append(' ').append(s.heading()).append("\n\n");
            }
            appendUnits(out, doc, s);
        }
        return out.toString();
    }

    /** One section's own units (not its subsections), under its breadcrumb. */
    public static String renderSection(StructuredDocument doc, StructuredDocument.SectionPath path) {
        StringBuilder out = new StringBuilder();
        if (path.section().kind() != SectionKind.ROOT) {
            out.append("## ").append(path.breadcrumb()).append("\n\n");
        }
        appendUnits(out, doc, path.section());
        return out.toString();
    }

    private static void appendUnits(StringBuilder out, StructuredDocument doc, Section section) {
        for (Unit unit : section.units()) {
            String text = render(doc, unit);
            if (!text.isEmpty()) {
                out.append(text).append("\n\n");
            }
        }
    }

    public static String render(StructuredDocument doc, Unit unit) {
        return switch (unit) {
            case Unit.Prose p -> p.text();
            case Unit.Admonition a -> "> **" + a.kind() + ":** " + a.text().replace("\n\n", "\n>\n> ");
            case Unit.ListUnit l -> l.items().stream().map(i -> "- " + i).collect(Collectors.joining("\n"));
            case Unit.Table t -> table(doc, t);
            case Unit.Figure f -> figure(f);
            case Unit.Equation e -> "$$" + e.latex() + "$$";
            case Unit.Code c -> (c.caption().isEmpty() ? "" : "**" + c.caption() + "**\n")
                    + "```" + (c.language() == null ? "" : c.language()) + "\n" + c.text() + "\n```";
            case Unit.Navigation n -> ""; // contents pages repeat headings; they are not content
        };
    }

    private static String table(StructuredDocument doc, Unit.Table t) {
        StringBuilder out = new StringBuilder();
        if (!t.caption().isEmpty()) {
            out.append("**").append(t.caption().text()).append("**\n\n");
        }
        out.append(t.table().toMarkdown());
        String missing = t.parts().stream()
                .filter(p -> p.status() == Unit.TablePart.Status.NOT_EXTRACTED)
                .map(p -> doc.pageLabel(p.ref().pageIdx()))
                .collect(Collectors.joining(", "));
        if (!missing.isEmpty()) {
            out.append("\n_[Rows on page(s) ").append(missing).append(" were not extracted.]_");
        }
        if (!t.footnote().isEmpty()) {
            out.append("\n").append(t.footnote());
        }
        return out.toString().strip();
    }

    private static String figure(Unit.Figure f) {
        if (f.decorativeCandidate()) {
            return "";
        }
        String label = f.caption().isEmpty() ? f.kind().name().toLowerCase() : f.caption().text();
        StringBuilder out = new StringBuilder("![").append(label).append("](")
                .append(f.imagePath() == null ? "" : f.imagePath()).append(')');
        if (!f.text().isEmpty()) {
            out.append("\n").append(f.text());
        }
        if (!f.footnote().isEmpty()) {
            out.append("\n").append(f.footnote());
        }
        return out.toString();
    }
}
