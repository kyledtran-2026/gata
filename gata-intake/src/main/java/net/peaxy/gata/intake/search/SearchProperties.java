package net.peaxy.gata.intake.search;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Search settings ({@code gata.search.*}).
 *
 * @param efSearch          HNSW candidates examined per query (hnsw.ef_search); higher finds more
 *                          true neighbours at more cost. Raised to the rows a query asks for, up to
 *                          pgvector's limit of 1000.
 * @param iterativeScan     hnsw.iterative_scan: relaxed_order (default) keeps scanning the index
 *                          until enough rows pass the project filter; "off" for pgvector before 0.8
 * @param rrfK              constant of reciprocal rank fusion; 60 is the usual value, larger flattens ranks
 * @param defaultLimit      results when a request names none
 * @param maxLimit          most results a request may ask for
 * @param candidates        results each retrieval contributes before fusion, per result asked for
 * @param questionWeight    weight of the question vector list in fusion, 0 to 1. 0 turns question
 *                          search off: the question query does not run
 * @param questionOverfetch question rows fetched per candidate chunk, so that after keeping each
 *                          chunk once (it has up to 20 questions) enough chunks remain
 * @param facetWeight       weight of the lists read within the documents a query names, relative to
 *                          the same lists over all documents, 0 to 2. 0 turns facets off
 * @param glossary          whether keyword search matches an abbreviation of the project's glossary and its
 *                          long form as one
 * @param mergeDuplicates   whether passages with the same text are shown once
 */
@Validated
@ConfigurationProperties("gata.search")
public record SearchProperties(
        @Positive @DefaultValue("100") int efSearch,
        @DefaultValue("relaxed_order") String iterativeScan,
        @Positive @DefaultValue("60") int rrfK,
        @Positive @DefaultValue("10") int defaultLimit,
        @Positive @DefaultValue("100") int maxLimit,
        @Positive @DefaultValue("3") int candidates,
        @DecimalMin("0") @DecimalMax("1") @DefaultValue("0.9") double questionWeight,
        @Positive @DefaultValue("5") int questionOverfetch,
        @DecimalMin("0") @DecimalMax("2") @DefaultValue("0") double facetWeight,
        @DefaultValue("false") boolean glossary,
        @DefaultValue("false") boolean mergeDuplicates) {

    public SearchProperties {
        iterativeScan = iterativeScan == null || iterativeScan.isBlank() ? "off" : iterativeScan.strip();
        if (!iterativeScan.matches("off|relaxed_order|strict_order")) {
            throw new IllegalArgumentException("gata.search.iterative-scan must be off, relaxed_order, or strict_order");
        }
    }
}
