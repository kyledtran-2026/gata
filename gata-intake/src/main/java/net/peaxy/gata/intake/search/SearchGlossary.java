package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.search.Glossary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The abbreviations the searched projects' documents define (gata_run_terms), for keyword search. */
@Repository
public class SearchGlossary {

    /** Ways of writing out one abbreviation that are searched; more are spelling variants. */
    static final int MAX_LONG_FORMS = 4;

    /**
     * Active runs only. The abbreviations most documents define come first, because a query expands a few at
     * most; their long forms likewise.
     */
    static final String SQL = """
            WITH forms AS (
                SELECT t.short_form, mode() WITHIN GROUP (ORDER BY t.long_form) AS long_form,
                       count(DISTINCT d.id) AS documents, sum(t.occurrences) AS occurrences
                FROM gata_documents d
                JOIN gata_run_terms t ON t.ingestion_run_id = d.active_run_id
                WHERE d.project_id = ANY (CAST(:projects AS uuid[]))
                GROUP BY t.short_form, t.long_form_key
            )
            SELECT short_form, long_form
            FROM forms
            ORDER BY sum(documents) OVER (PARTITION BY short_form) DESC, short_form, documents DESC, occurrences DESC,
                     long_form
            """;

    private final JdbcClient jdbc;

    public SearchGlossary(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** An evaluation reads them once for all its questions. */
    List<Glossary.Term> terms(Collection<UUID> projects) {
        Map<String, List<String>> forms = new LinkedHashMap<>();
        jdbc.sql(SQL).param("projects", ChunkSearchRepository.ids(projects)).query(rs -> {
            List<String> longForms = forms.computeIfAbsent(rs.getString("short_form"), s -> new ArrayList<>());
            if (longForms.size() < MAX_LONG_FORMS) {
                longForms.add(rs.getString("long_form"));
            }
        });
        return forms.entrySet().stream().map(e -> new Glossary.Term(e.getKey(), e.getValue())).toList();
    }
}
