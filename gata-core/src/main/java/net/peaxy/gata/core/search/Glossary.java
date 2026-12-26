package net.peaxy.gata.core.search;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds a project's abbreviations in a query, so keyword search matches both ways of writing them: a
 * question about the "DPF" also finds "Diesel Particulate Filter", and the reverse. Pure.
 *
 * <p>The long form is searched as a phrase. Its single words would bring in every passage with "filter".
 *
 * <p>Vector search is left alone: the embedding model knows common abbreviations, and a longer query is
 * another query.
 */
public final class Glossary {

    /** Terms expanded in one query, in the order of the glossary. */
    static final int MAX_MATCHES = 4;

    /**
     * Abbreviations that are also words of any question. They count only as printed: "CAN" is the network,
     * "can" is not.
     */
    private static final Set<String> WORDS = Set.of("a", "air", "all", "am", "an", "and", "any", "are", "as", "at", "be",
            "but", "by", "can", "did", "do", "for", "get", "had", "has", "he", "how", "i", "if", "in", "is", "it", "low",
            "may", "me", "my", "new", "no", "not", "of", "off", "old", "on", "or", "our", "out", "pin", "run", "set", "so",
            "the", "to", "top", "up", "us", "use", "was", "we", "who", "why", "you");

    /**
     * An abbreviation of the project.
     *
     * @param longForms the ways the documents write it out, the most frequent first
     */
    public record Term(String shortForm, List<String> longForms) {

        public Term {
            longForms = List.copyOf(longForms);
        }
    }

    /**
     * A term the query uses.
     *
     * @param matched the query's words
     */
    public record Match(String shortForm, List<String> longForms, String matched) {

        public Match {
            longForms = List.copyOf(longForms);
        }
    }

    /**
     * @param words   the query's words without the abbreviations found, which are searched by {@code matches}
     *                in their place. Words of a long form stay, so a passage with some of them still counts
     * @param matches empty when the query uses no term; {@code words} is then the query
     */
    public record Expansion(String words, List<Match> matches) {

        public Expansion {
            matches = List.copyOf(matches);
        }

        /**
         * The codes without the abbreviations found. A code outranks any prose, so as one "FDCS" would keep
         * the passages that write it out below all that do not.
         */
        public List<String> without(List<String> codes) {
            return codes.stream().filter(c -> matches.stream().noneMatch(m -> m.shortForm().equalsIgnoreCase(c))).toList();
        }
    }

    private Glossary() {
    }

    public static Expansion expand(String words, List<Term> terms) {
        List<Match> matches = new ArrayList<>();
        String rest = words;
        for (Term term : terms) {
            if (matches.size() == MAX_MATCHES) {
                break;
            }
            Matcher shortForm = shortForm(term.shortForm()).matcher(rest);
            String matched = null;
            if (shortForm.find()) {
                matched = shortForm.group();
                rest = shortForm.replaceAll(" ");
            } else {
                for (String longForm : term.longForms()) {
                    Matcher written = longForm(longForm).matcher(words);
                    if (written.find()) {
                        matched = written.group();
                        break;
                    }
                }
            }
            if (matched != null) {
                matches.add(new Match(term.shortForm(), term.longForms(), matched));
            }
        }
        return new Expansion(rest, matches);
    }

    /** The abbreviation as a word of its own, or its plural ("DTCs"). */
    private static Pattern shortForm(String text) {
        boolean word = WORDS.contains(text.toLowerCase(Locale.ROOT));
        return Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(text) + "s?(?![\\p{L}\\p{N}])",
                word ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    /** The words of the long form; "Anti-lock" and "anti lock" are one. */
    private static Pattern longForm(String text) {
        List<String> parts = new ArrayList<>();
        for (String part : text.strip().split("[\\s/-]+")) {
            if (!part.isEmpty()) {
                parts.add(Pattern.quote(part));
            }
        }
        return Pattern.compile("(?<![\\p{L}\\p{N}])" + String.join("[\\s/-]+", parts) + "s?(?![\\p{L}\\p{N}])",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }
}
