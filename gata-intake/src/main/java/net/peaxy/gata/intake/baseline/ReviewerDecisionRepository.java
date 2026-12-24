package net.peaxy.gata.intake.baseline;

import net.peaxy.gata.intake.extraction.structure.SplitWord;
import net.peaxy.gata.intake.extraction.structure.SplitWordDecision;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * The decisions a reviewer made on a document's project (gata_split_word_decisions and
 * gata_spacing_decisions, source REVIEWER). Step 400 applies the model's as well, through queries of
 * its own.
 */
@Repository
public class ReviewerDecisionRepository {

    private final JdbcClient jdbc;

    public ReviewerDecisionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** JOIN or KEEP per hyphenated form key ("hydrau-lic"). */
    public Map<String, SplitWord.Decision> splitWords(UUID documentId) {
        Map<String, SplitWord.Decision> out = new HashMap<>();
        jdbc.sql("""
                        SELECT s.form_key, s.decision
                        FROM gata_split_word_decisions s
                        JOIN gata_documents d ON d.project_id = s.project_id
                        WHERE d.id = :documentId AND s.source = 'REVIEWER'
                        """)
                .param("documentId", documentId)
                .query(rs -> {
                    out.put(rs.getString("form_key"), SplitWordDecision.valueOf(rs.getString("decision")).decision());
                });
        return out;
    }

    /** Readings of letter-spaced clauses, by clause key. */
    public Map<String, String> spacedClauses(UUID documentId) {
        Map<String, String> out = new HashMap<>();
        jdbc.sql("""
                        SELECT s.clause_key, s.reading
                        FROM gata_spacing_decisions s
                        JOIN gata_documents d ON d.project_id = s.project_id
                        WHERE d.id = :documentId AND s.source = 'REVIEWER'
                        """)
                .param("documentId", documentId)
                .query(rs -> {
                    out.put(rs.getString("clause_key"), rs.getString("reading"));
                });
        return out;
    }
}
