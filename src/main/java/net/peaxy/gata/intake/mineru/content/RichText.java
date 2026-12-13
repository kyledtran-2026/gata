package net.peaxy.gata.intake.mineru.content;

import java.util.List;

/**
 * The spans of one MinerU text field (paragraph body, caption, list item, ...).
 *
 * <p>Two renderings are offered because the consumers differ: {@link #plain()} for headings,
 * classification, and full-text search, where LaTeX markers are noise, and {@link #markdown()} for
 * chunk text, where {@code $...$} tells the LLM that the content is a formula.
 */
public record RichText(List<Span> spans) {

    public static final RichText EMPTY = new RichText(List.of());

    public RichText {
        spans = List.copyOf(spans);
    }

    public static RichText of(String text) {
        return text == null || text.isEmpty() ? EMPTY : new RichText(List.of(new Span.Text(text)));
    }

    public boolean isBlank() {
        return spans.stream().allMatch(s -> s.content().isBlank());
    }

    /** Text with formulas as raw LaTeX, separated from neighboring words by a space. */
    public String plain() {
        return render(false);
    }

    /** Text with formulas wrapped in {@code $...$}. */
    public String markdown() {
        return render(true);
    }

    private String render(boolean dollars) {
        if (spans.size() == 1 && spans.getFirst() instanceof Span.Text t) {
            return t.content().strip();
        }
        StringBuilder out = new StringBuilder();
        boolean spaceBeforeNext = false;
        for (Span span : spans) {
            String content = span.content();
            if (content.isEmpty()) {
                continue;
            }
            switch (span) {
                case Span.Text t -> {
                    // MinerU joins a formula and the following word without a space ("{ : }turn off").
                    if (spaceBeforeNext && !Character.isWhitespace(t.content().charAt(0))) {
                        out.append(' ');
                    }
                    out.append(t.content());
                    spaceBeforeNext = false;
                }
                case Span.InlineMath m -> {
                    if (!out.isEmpty() && !Character.isWhitespace(out.charAt(out.length() - 1))) {
                        out.append(' ');
                    }
                    out.append(dollars ? "$" + m.content().strip() + "$" : m.content().strip());
                    spaceBeforeNext = true;
                }
            }
        }
        return out.toString().strip();
    }
}
