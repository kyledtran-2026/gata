package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.search.Glossary;
import net.peaxy.gata.core.search.Ranked;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The one keyword search, over the live chunks and over a baseline level: which rows are read is the
 * caller's, the matching and the score are the same, so a difference between two results comes from
 * what is indexed.
 *
 * <p><b>Words.</b> A chunk matches when it holds any word of the query, stop words left out and the
 * rest stemmed as the {@code tsv} column is. People type whole questions, and hardly any passage
 * holds every word of one. What tells the matches apart is BM25: a word counts more the fewer chunks
 * hold it ("caging" far above "Peterbilt"), a repeated word adds less each time, and a long chunk
 * does not win by its length.
 *
 * <p><b>What must hold.</b> A "quoted phrase" must be in the chunk and a {@code -word} must not; the
 * other words then only order the result.
 *
 * <p><b>Codes.</b> The English parser cuts "MS51957-28" into pieces that match other part numbers too,
 * so each code is also looked up as a case-insensitive substring through the trigram index. The BM25
 * score is mapped into [0, 1) and every code found adds {@link #CODE_WEIGHT}: an exact part number
 * outranks prose.
 *
 * <p><b>Abbreviations.</b> A term of the project's glossary ({@link Glossary}) counts as one word, however a
 * chunk writes it: "DPF", or "Diesel Particulate Filter" as a phrase. How rare it is, is counted over both.
 *
 * @param words    the query without what it excludes
 * @param required its quoted phrases and exclusions, in the syntax of websearch_to_tsquery; empty when
 *                 it has none
 */
record KeywordSearch(String words, String required) {

    /** Each code found in a chunk's text adds this much to its score, which is below 1 without codes. */
    static final double CODE_WEIGHT = 1.0;

    /**
     * A phrase, or an excluded word or phrase, at the start of a word: the marks in 3/8" and "lb-in"
     * are not operators, and neither is the sign of "-40 degrees".
     */
    private static final Pattern OPERATOR = Pattern.compile("(?<![^\\s(])(-?\"[^\"]+\"|-\\p{L}[^\\s\"]*)");

    static KeywordSearch of(String query) {
        StringBuilder required = new StringBuilder();
        Matcher m = OPERATOR.matcher(query);
        String words = m.replaceAll(operator -> {
            required.append(required.isEmpty() ? "" : " ").append(operator.group());
            return operator.group().startsWith("-") ? " " : Matcher.quoteReplacement(operator.group());
        });
        return new KeywordSearch(words, required.toString());
    }

    /**
     * Runs the search, best first.
     *
     * @param rows   FROM and WHERE of the chunks searched, the chunk table named {@code c}; it needs
     *               the columns id, tsv, text and token_count
     * @param params the parameters {@code rows} uses
     */
    List<Ranked> run(JdbcClient jdbc, String rows, Map<String, ?> params, Collection<String> codes, int limit) {
        return jdbc.sql(sql(rows))
                .params(params)
                .param("words", words)
                .param("required", required)
                .param("codeWeight", CODE_WEIGHT)
                .param("patterns", ChunkSearchRepository.arrayLiteral(
                        codes.stream().map(ChunkSearchRepository::likePattern).toList()))
                .param("limit", limit)
                .query((rs, n) -> new Ranked(rs.getObject("id", UUID.class), rs.getDouble("score")))
                .list();
    }

    /**
     * As {@link #run(JdbcClient, String, Map, Collection, int)}, with the abbreviations of the query searched
     * in both forms. Its own statement, so a query without any runs the one it always ran.
     */
    List<Ranked> run(JdbcClient jdbc, String rows, Map<String, ?> params, List<String> codes, int limit,
                     List<Glossary.Term> terms) {
        Glossary.Expansion expansion = Glossary.expand(words, terms);
        if (expansion.matches().isEmpty()) {
            return run(jdbc, rows, params, codes, limit);
        }
        List<String> numbers = new ArrayList<>();
        List<String> forms = new ArrayList<>();
        for (Glossary.Match match : expansion.matches()) {
            String number = Integer.toString(expansion.matches().indexOf(match));
            for (String form : forms(match)) {
                numbers.add(number);
                forms.add(form);
            }
        }
        return jdbc.sql(termSql(rows))
                .params(params)
                .param("words", expansion.words())
                .param("required", required)
                .param("termNos", ChunkSearchRepository.arrayLiteral(numbers))
                .param("forms", ChunkSearchRepository.arrayLiteral(forms))
                .param("codeWeight", CODE_WEIGHT)
                .param("patterns", ChunkSearchRepository.arrayLiteral(
                        expansion.without(codes).stream().map(ChunkSearchRepository::likePattern).toList()))
                .param("limit", limit)
                .query((rs, n) -> new Ranked(rs.getObject("id", UUID.class), rs.getDouble("score")))
                .list();
    }

    /**
     * Every spelling searched. A long form with hyphens also without them: the parser gives "Anti-lock" a
     * position for the compound and one for each part, so "Anti-lock" and "Anti lock" match different phrases.
     */
    private static List<String> forms(Glossary.Match match) {
        List<String> forms = new ArrayList<>(List.of(match.shortForm()));
        for (String longForm : match.longForms()) {
            forms.add(longForm);
            if (longForm.contains("-")) {
                forms.add(longForm.replace('-', ' '));
            }
        }
        return forms;
    }

    /**
     * BM25 with the usual constants, k1 = 1.2 and b = 0.75; a chunk's length is its token count.
     * <ul>
     * <li>{@code q.wanted} is NULL when every word is a stop word: only codes can match then.
     *     {@code q.required} has no nodes when nothing is required, which matches every row.</li>
     * <li>{@code found} holds every chunk with a word of the query, so counting a word's rows in
     *     {@code terms} gives how many chunks hold it, without another scan. Under a required phrase
     *     that is the count within the chunks that hold the phrase, which are the ones compared.</li>
     * </ul>
     */
    static String sql(String rows) {
        return STATEMENT.formatted(rows, "", """
                SELECT string_agg(quote_literal(lexeme), ' | ')
                                 FROM unnest(to_tsvector('english', :words))""", "");
    }

    /**
     * The same with the glossary's terms where words are chosen and counted. {@code forms} has a row per
     * spelling; one of a single word has a {@code lexeme}, whose repetitions count, while a phrase counts once
     * per chunk in whichever spelling. A term's name starts with '#', which no word of the index does.
     */
    static String termSql(String rows) {
        return STATEMENT.formatted(rows, """
                forms AS MATERIALIZED (
                    SELECT DISTINCT t.no, phraseto_tsquery('english', t.form) AS query,
                           CASE WHEN length(to_tsvector('english', t.form)) = 1
                                THEN (SELECT lexeme FROM unnest(to_tsvector('english', t.form))) END AS lexeme
                    FROM unnest(CAST(:termNos AS integer[]), CAST(:forms AS text[])) AS t(no, form)
                    WHERE numnode(phraseto_tsquery('english', t.form)) > 0
                ),\s""", """
                SELECT string_agg(part, ' | ')
                                 FROM (SELECT quote_literal(lexeme) AS part FROM unnest(to_tsvector('english', :words))
                                       UNION ALL
                                       SELECT '(' || query::text || ')' FROM forms) parts""", """

                    UNION ALL
                    SELECT f.id, f.token_count, '#' || m.no, m.times
                    FROM found f
                    CROSS JOIN LATERAL (
                        SELECT x.no, CAST(coalesce(sum((SELECT cardinality(t.positions) FROM unnest(f.tsv) t
                                                        WHERE t.lexeme = x.lexeme)), 0)
                                     + max(CASE WHEN x.lexeme IS NULL AND f.tsv @@ x.query THEN 1 ELSE 0 END)
                                     AS integer) AS times
                        FROM forms x
                        GROUP BY x.no
                    ) m
                    WHERE m.times > 0""");
    }

    /** Slots: 1 the rows, 2 the spellings of terms, 3 what a chunk must have one of, 4 the terms counted. */
    private static final String STATEMENT = """
                WITH %2$sq AS MATERIALIZED (
                    SELECT CAST((%3$s) AS tsquery) AS wanted,
                           websearch_to_tsquery('english', :required) AS required
                ), corpus AS MATERIALIZED (
                    SELECT count(*) AS chunks, avg(c.token_count)::float8 AS tokens
                    %1$s
                ), found AS MATERIALIZED (
                    SELECT c.id, c.tsv, c.token_count,
                           (SELECT count(*) FROM unnest(CAST(:patterns AS text[])) p WHERE c.text ILIKE p) AS codes
                    %1$s
                      AND (c.tsv @@ (SELECT wanted FROM q) OR c.text ILIKE ANY (CAST(:patterns AS text[])))
                      AND ((SELECT numnode(required) = 0 FROM q) OR c.tsv @@ (SELECT required FROM q))
                ), terms AS MATERIALIZED (
                    SELECT f.id, f.token_count, t.lexeme, cardinality(t.positions) AS times
                    FROM found f
                    CROSS JOIN LATERAL unnest(f.tsv) t
                    WHERE t.lexeme = ANY (ARRAY(SELECT lexeme FROM unnest(to_tsvector('english', :words))))%4$s
                ), rarity AS (
                    SELECT t.lexeme, ln(1 + (min(s.chunks) - count(*) + 0.5) / (count(*) + 0.5))::float8 AS weight
                    FROM terms t CROSS JOIN corpus s
                    GROUP BY t.lexeme
                ), prose AS (
                    SELECT t.id,
                           sum(r.weight * t.times * 2.2
                               / (t.times + 1.2 * (0.25 + 0.75 * t.token_count / s.tokens))) AS bm25
                    FROM terms t JOIN rarity r ON r.lexeme = t.lexeme CROSS JOIN corpus s
                    GROUP BY t.id
                )
                SELECT f.id, coalesce(p.bm25 / (1 + p.bm25), 0) + :codeWeight * f.codes AS score
                FROM found f LEFT JOIN prose p ON p.id = f.id
                ORDER BY score DESC, f.id
                LIMIT :limit
                """;
}
