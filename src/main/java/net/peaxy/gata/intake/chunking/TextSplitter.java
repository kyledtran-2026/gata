package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.embedding.token.TokenCounter;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Splits text that is too long for one chunk at the largest boundary that works: blank lines,
 * then lines, then sentences, then words, then characters. A list therefore splits between items
 * and a code block between lines, before anything splits inside a sentence.
 *
 * <p>Each part repeats whole pieces from the end of the part before it, up to {@code overlapTokens},
 * so a statement cut at a boundary still has its context. Every part fits {@code maxTokens} by the
 * counter, overlap included.
 */
final class TextSplitter {

    /** A piece of the text with the separator that came before it in the original. */
    private record Piece(String text, String before) {
    }

    private TextSplitter() {
    }

    static List<String> split(String text, int maxTokens, int overlapTokens, TokenCounter tokens) {
        String t = text.strip();
        if (t.isEmpty()) {
            return List.of();
        }
        if (tokens.count(t) <= maxTokens) {
            return List.of(t);
        }
        List<Piece> pieces = new ArrayList<>();
        atomize(t, "", 0, maxTokens, tokens, pieces);
        return pack(pieces, maxTokens, overlapTokens, tokens);
    }

    /** Breaks text at the given level, and pieces still too long at the next level down. */
    private static void atomize(String text, String before, int level, int max, TokenCounter tokens, List<Piece> out) {
        if (tokens.count(text) <= max) {
            out.add(new Piece(text, before));
            return;
        }
        List<Piece> parts = switch (level) {
            case 0 -> byDelimiter(text, "\n\n");
            case 1 -> byDelimiter(text, "\n");
            case 2 -> sentences(text);
            case 3 -> byDelimiter(text, " ");
            default -> characters(text, max, tokens);
        };
        if (level >= 4) {
            for (int i = 0; i < parts.size(); i++) {
                out.add(new Piece(parts.get(i).text(), i == 0 ? before : ""));
            }
            return;
        }
        for (int i = 0; i < parts.size(); i++) {
            Piece p = parts.get(i);
            atomize(p.text(), i == 0 ? before : p.before(), level + 1, max, tokens, out);
        }
    }

    private static List<Piece> byDelimiter(String text, String delimiter) {
        List<Piece> out = new ArrayList<>();
        int start = 0;
        for (int i = text.indexOf(delimiter); i >= 0; i = text.indexOf(delimiter, start)) {
            add(out, text.substring(start, i), out.isEmpty() ? "" : delimiter);
            start = i + delimiter.length();
        }
        add(out, text.substring(start), out.isEmpty() ? "" : delimiter);
        return out;
    }

    private static List<Piece> sentences(String text) {
        BreakIterator it = BreakIterator.getSentenceInstance(Locale.ROOT);
        it.setText(text);
        List<Piece> out = new ArrayList<>();
        for (int start = it.first(), end = it.next(); end != BreakIterator.DONE; start = end, end = it.next()) {
            add(out, text.substring(start, end), out.isEmpty() ? "" : " ");
        }
        return out;
    }

    /** Last resort for a run of characters without spaces: the longest prefix that fits, repeatedly. */
    private static List<Piece> characters(String text, int max, TokenCounter tokens) {
        List<Piece> out = new ArrayList<>();
        String rest = text;
        while (!rest.isEmpty()) {
            int lo = 1;
            int hi = rest.length();
            while (lo < hi) {
                int mid = (lo + hi + 1) / 2;
                if (tokens.count(rest.substring(0, mid)) <= max) {
                    lo = mid;
                } else {
                    hi = mid - 1;
                }
            }
            out.add(new Piece(rest.substring(0, lo), ""));
            rest = rest.substring(lo);
        }
        return out;
    }

    private static void add(List<Piece> out, String text, String before) {
        String s = text.strip();
        if (!s.isEmpty()) {
            out.add(new Piece(s, before));
        }
    }

    /** Fills parts greedily; a new part starts with the previous part's last pieces as overlap. */
    private static List<String> pack(List<Piece> pieces, int max, int overlap, TokenCounter tokens) {
        List<String> parts = new ArrayList<>();
        List<Piece> current = new ArrayList<>();
        for (Piece p : pieces) {
            if (!current.isEmpty() && tokens.count(join(current, p)) > max) {
                parts.add(join(current, null));
                current = overlap(current, p, max, overlap, tokens);
            }
            current.add(p);
        }
        if (!current.isEmpty()) {
            parts.add(join(current, null));
        }
        return parts;
    }

    /** Trailing pieces of the closed part, up to the overlap, that still leave room for the next piece. */
    private static List<Piece> overlap(List<Piece> closed, Piece next, int max, int overlap, TokenCounter tokens) {
        List<Piece> kept = new ArrayList<>();
        if (overlap <= 0) {
            return kept;
        }
        for (int i = closed.size() - 1; i >= 0; i--) {
            List<Piece> candidate = new ArrayList<>(closed.subList(i, closed.size()));
            if (tokens.count(join(candidate, null)) > overlap || tokens.count(join(candidate, next)) > max) {
                break;
            }
            kept = candidate;
        }
        return kept;
    }

    private static String join(List<Piece> pieces, Piece next) {
        StringBuilder out = new StringBuilder();
        for (Piece p : pieces) {
            if (!out.isEmpty()) {
                out.append(p.before().isEmpty() ? " " : p.before());
            }
            out.append(p.text());
        }
        if (next != null) {
            if (!out.isEmpty()) {
                out.append(next.before().isEmpty() ? " " : next.before());
            }
            out.append(next.text());
        }
        return out.toString();
    }
}
