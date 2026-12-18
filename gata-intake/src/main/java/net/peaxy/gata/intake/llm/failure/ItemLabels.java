package net.peaxy.gata.intake.llm.failure;

import org.jspecify.annotations.Nullable;

import java.util.regex.Pattern;

/**
 * How items are named in errors, logs and failure records: enough to find the item in the document
 * without a database query. One place, so every step names a chunk the same way.
 */
public final class ItemLabels {

    private static final Pattern SPACES = Pattern.compile("\\s+");

    private ItemLabels() {
    }

    /**
     * A chunk: its ordinal, its heading, and the start of its text, for example
     * {@code chunk 42 "…> 3.2 Hydraulic reservoir" ("Remove the four bolts securing the reservoir…")}.
     * A long heading keeps its end, the most specific part of a breadcrumb; long text keeps its start.
     */
    public static String chunk(int ordinal, @Nullable String header, @Nullable String text) {
        StringBuilder s = new StringBuilder("chunk ").append(ordinal);
        String h = flat(header);
        if (!h.isEmpty()) {
            s.append(" \"").append(h.length() <= 80 ? h : "…" + h.substring(h.length() - 79)).append('"');
        }
        String t = flat(text);
        if (!t.isEmpty()) {
            s.append(" (\"").append(t.length() <= 60 ? t : t.substring(0, 59).stripTrailing() + "…").append("\")");
        }
        return s.toString();
    }

    /**
     * An image: its content-list element, its 1-based page, and its caption when it has one, for
     * example {@code image element 1234, page 217 "Figure 3-2 Hydraulic pump"}.
     */
    public static String image(int elementIndex, @Nullable Integer pageIdx, @Nullable String caption) {
        StringBuilder s = new StringBuilder("image element ").append(elementIndex);
        if (pageIdx != null) {
            s.append(", page ").append(pageIdx + 1);
        }
        String c = flat(caption);
        if (!c.isEmpty()) {
            s.append(" \"").append(c.length() <= 80 ? c : c.substring(0, 79).stripTrailing() + "…").append('"');
        }
        return s.toString();
    }

    private static String flat(@Nullable String s) {
        return s == null ? "" : SPACES.matcher(s).replaceAll(" ").strip();
    }
}
