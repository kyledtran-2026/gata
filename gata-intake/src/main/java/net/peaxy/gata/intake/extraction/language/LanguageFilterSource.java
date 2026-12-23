package net.peaxy.gata.intake.extraction.language;

import net.peaxy.gata.intake.extraction.structure.LanguageFilter;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * The language filter of a run: the detector, asked for the language recorded on the run. Steps 310,
 * 320 and 400 each build the document's structure, and the run's language is the same for all three
 * even when the project's setting changes between them, so they leave out the same content.
 */
@Component
public class LanguageFilterSource {

    private final JdbcClient jdbc;
    private final LanguageDetection detection;

    public LanguageFilterSource(JdbcClient jdbc, LanguageDetection detection) {
        this.jdbc = jdbc;
        this.detection = detection;
    }

    /** A run from before languages were recorded has none and gets {@link ProjectLanguage#DEFAULT}. */
    public LanguageFilter forRun(UUID runId) {
        ProjectLanguage language = jdbc.sql("SELECT language FROM gata_ingestion_runs WHERE id = :runId AND language IS NOT NULL")
                .param("runId", runId)
                .query(String.class)
                .optional()
                .map(ProjectLanguage::parse)
                .orElse(ProjectLanguage.DEFAULT);
        return of(language, detection);
    }

    static LanguageFilter of(ProjectLanguage project, LanguageDetection detection) {
        return new LanguageFilter(project, new LanguageFilter.Judge() {
            @Override
            public @Nullable ProjectLanguage other(String text) {
                return detection.otherLanguage(text, project);
            }

            @Override
            public @Nullable ProjectLanguage otherOverall(String text) {
                return detection.otherOverall(text, project);
            }

            @Override
            public boolean inProject(String text) {
                return detection.isIn(text, project);
            }
        });
    }
}
