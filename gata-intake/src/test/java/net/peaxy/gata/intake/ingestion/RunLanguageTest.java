package net.peaxy.gata.intake.ingestion;

import net.peaxy.gata.intake.extraction.language.ProjectLanguage;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsRepository;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import net.peaxy.gata.intake.ingestion.step.Step;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * When a run takes its project's language, against the real schema. Every test runs in a transaction
 * that is rolled back, so the worker never sees the runs.
 */
@Tag("integration")
@SpringBootTest
@Transactional
class RunLanguageTest {

    @Autowired
    JdbcClient jdbc;
    @Autowired
    IngestionRepository ingestion;
    @Autowired
    RunRefreshRepository refreshes;
    @Autowired
    IngestionSettingsRepository settings;

    private UUID project;
    private UUID version;

    @BeforeEach
    void createDocument() {
        String tag = HexFormat.of().toHexDigits(ThreadLocalRandom.current().nextInt());
        UUID customer = jdbc.sql("INSERT INTO gata_customers (name, object_name) VALUES (:n, :o) RETURNING id")
                .param("n", "Peterbilt Trucks " + tag).param("o", "peterbilt-" + tag)
                .query(UUID.class).single();
        project = jdbc.sql("INSERT INTO gata_projects (customer_id, name, object_name) VALUES (:c, 'Service Manuals', :o) RETURNING id")
                .param("c", customer).param("o", "service-" + tag)
                .query(UUID.class).single();
        UUID source = ingestion.ensureUploadSource(project);
        ingestion.insertDocumentIfAbsent(project, source, "steer-axle.pdf", "Steer-Axle.pdf", "pdf", "steer-axle");
        UUID document = ingestion.documentIdByExternalId(source, "steer-axle.pdf").orElseThrow();
        version = ingestion.insertVersion(document, 1, "a".repeat(64), 1, "application/pdf", "run-language-test/source",
                "token", null, "{}").id();
    }

    @Test
    void aProjectWithoutSettingsIsEnglish() {
        assertThat(settings.language(project)).isEqualTo(ProjectLanguage.ENGLISH);
        assertThat(languageOf(newRun())).isEqualTo("en");
    }

    @Test
    void aRowWithoutALanguageIsEnglish() {
        settings.saveHold(project, Step.PARSE_MINERU);

        assertThat(settings.language(project)).isEqualTo(ProjectLanguage.ENGLISH);
        assertThat(languageOf(newRun())).isEqualTo("en");
    }

    @Test
    void aRunKeepsTheLanguageItWasCreatedWith() {
        settings.saveLanguage(project, ProjectLanguage.FRENCH);
        UUID run = newRun();
        settings.saveLanguage(project, ProjectLanguage.SPANISH);

        assertThat(settings.language(project)).isEqualTo(ProjectLanguage.SPANISH);
        assertThat(languageOf(run)).isEqualTo("fr");
    }

    @Test
    void theHoldAndTheLanguageAreSavedApart() {
        settings.saveHold(project, Step.PARSE_MINERU);
        settings.saveLanguage(project, ProjectLanguage.FRENCH);
        assertThat(settings.find(project).holdAfterStep()).isEqualTo(Step.PARSE_MINERU);

        settings.saveHold(project, null);
        assertThat(settings.language(project)).isEqualTo(ProjectLanguage.FRENCH);
    }

    @Test
    void aRefreshUpToChunkingTakesTheProjectsLanguage() {
        UUID run = newRun();
        settings.saveLanguage(project, ProjectLanguage.FRENCH);

        assertThat(refreshes.request(run, Step.CHUNK, Refresh.Mode.STALE)).isTrue();

        assertThat(languageOf(run)).isEqualTo("fr");
    }

    @Test
    void aRefreshAfterChunkingKeepsTheLanguageOfTheChunks() {
        UUID run = newRun();
        settings.saveLanguage(project, ProjectLanguage.FRENCH);

        assertThat(refreshes.request(run, Step.QUESTIONS, Refresh.Mode.STALE)).isTrue();

        assertThat(languageOf(run)).isEqualTo("en");
    }

    private UUID newRun() {
        return ingestion.insertRun(version, 1, "pdf", "run-language-test/").id();
    }

    private String languageOf(UUID run) {
        return jdbc.sql("SELECT language FROM gata_ingestion_runs WHERE id = :id").param("id", run)
                .query(String.class).single();
    }
}
