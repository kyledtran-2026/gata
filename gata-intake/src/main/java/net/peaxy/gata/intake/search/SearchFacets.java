package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.facet.DocumentFacet;
import net.peaxy.gata.core.facet.FacetKind;
import net.peaxy.gata.core.facet.FacetMatcher;
import net.peaxy.gata.core.facet.FacetScope;
import net.peaxy.gata.core.facet.FacetStatus;
import net.peaxy.gata.intake.facets.FacetText;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * What the searched documents cover, for searches: the documents a query names, and what a passage's
 * document is about. Proposed and confirmed facets count alike; rejected ones are not read.
 */
@Repository
public class SearchFacets {

    /** A document that has a matched facet, and whether a person has checked that it does. */
    public record MatchedDocument(UUID documentId, String document, FacetStatus status) {
    }

    /** A facet the query names, with the words that name it: shows where a wrong facet does harm. */
    public record FacetMatch(FacetKind kind, String value, String matchedText, List<MatchedDocument> documents) {

        public FacetMatch {
            documents = List.copyOf(documents);
        }
    }

    /**
     * The documents searched a second time for one query, and why.
     *
     * @param documents empty when the query names no equipment, or equipment that most documents cover
     * @param matches   what was recognized, also when it did not lead to a scope
     */
    public record Scope(Set<UUID> documents, List<FacetMatch> matches) {

        static final Scope NONE = new Scope(Set.of(), List.of());

        public Scope {
            documents = Set.copyOf(documents);
            matches = List.copyOf(matches);
        }

        boolean isEmpty() {
            return documents.isEmpty();
        }
    }

    /** One facet of a document; {@code kind} is null for a document without facets. */
    record Row(UUID documentId, String document, @Nullable FacetKind kind, @Nullable String value,
               List<String> aliases, @Nullable FacetStatus status) {

        DocumentFacet facet() {
            return new DocumentFacet(documentId, kind, value, aliases);
        }
    }

    /** The facets of the searched documents. An evaluation reads them once for all its questions. */
    static final class Known {

        private final Map<UUID, List<Row>> byDocument = new LinkedHashMap<>();
        private final List<DocumentFacet> facets;

        Known(List<Row> rows) {
            rows.forEach(r -> byDocument.computeIfAbsent(r.documentId(), d -> new ArrayList<>()).add(r));
            this.facets = rows.stream().filter(r -> r.kind() != null).map(Row::facet).toList();
        }

        Scope scope(String query) {
            FacetScope scope = FacetMatcher.match(query, facets, byDocument.size());
            return new Scope(scope.documents(), scope.matches().stream().map(this::match).toList());
        }

        /** The facets of one document; empty when it has none. */
        List<DocumentFacet> of(UUID documentId) {
            return byDocument.getOrDefault(documentId, List.of()).stream().filter(r -> r.kind() != null)
                    .map(Row::facet).toList();
        }

        private FacetMatch match(FacetScope.Match m) {
            String key = FacetText.key(m.value()); // another document may write PX 9 for PX-9
            return new FacetMatch(m.kind(), m.value(), m.matchedText(), m.documents().stream()
                    .flatMap(d -> byDocument.get(d).stream()
                            .filter(r -> r.kind() == m.kind() && FacetText.key(r.value()).equals(key)).limit(1))
                    .map(r -> new MatchedDocument(r.documentId(), r.document(), r.status()))
                    .sorted(Comparator.comparing(MatchedDocument::document).thenComparing(MatchedDocument::documentId))
                    .toList());
        }
    }

    /**
     * Every document with searchable chunks, those without facets included: how many documents are
     * searched decides whether a scope separates anything.
     */
    static final String SQL = """
            SELECT d.id, d.original_filename, f.facet, f.value, f.aliases, f.status
            FROM gata_documents d
            LEFT JOIN gata_document_facets f ON f.document_id = d.id AND f.status <> 'REJECTED'
            WHERE d.project_id = ANY (CAST(:projects AS uuid[]))
              AND EXISTS (SELECT 1 FROM gata_chunks c WHERE c.document_id = d.id AND c.active)
            ORDER BY d.id, f.facet, f.value
            """;

    private final JdbcClient jdbc;

    public SearchFacets(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Known known(Collection<UUID> projects) {
        return new Known(jdbc.sql(SQL)
                .param("projects", ChunkSearchRepository.ids(projects))
                .query((rs, n) -> {
                    String kind = rs.getString("facet");
                    String status = rs.getString("status");
                    return new Row(rs.getObject("id", UUID.class), rs.getString("original_filename"),
                            kind == null ? null : FacetKind.valueOf(kind), rs.getString("value"),
                            strings(rs.getArray("aliases")), status == null ? null : FacetStatus.valueOf(status));
                })
                .list());
    }

    private static List<String> strings(@Nullable Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
