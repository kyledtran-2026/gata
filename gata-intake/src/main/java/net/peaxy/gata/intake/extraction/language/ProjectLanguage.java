package net.peaxy.gata.intake.extraction.language;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The language of a project's documents. One per project: a project serves one audience, and a
 * customer that needs two languages has two projects.
 *
 * <p>The code is the ISO 639-1 code, which is what language detectors report and what the database
 * and the API carry. A project that has chosen none is {@link #DEFAULT}.
 *
 * <p>Adding a language takes a constant here and a migration that extends the {@code CHECK} of both
 * columns; {@code CodedValueVerifier} compares them at startup.
 */
@Catalogued(name = "projectLanguage", description = "The language of a project's documents.",
        columns = {"gata_project_ingestion_settings.language", "gata_ingestion_runs.language"})
public enum ProjectLanguage implements CodedValue {

    ENGLISH("en", "English", "Documents in English; the default."),
    FRENCH("fr", "French", "Documents in French."),
    SPANISH("es", "Spanish", "Documents in Spanish."),
    GERMAN("de", "German", "Documents in German."),
    ITALIAN("it", "Italian", "Documents in Italian."),
    PORTUGUESE("pt", "Portuguese", "Documents in Portuguese.");

    /** The language of a project that has chosen none, and of a run that recorded none. */
    public static final ProjectLanguage DEFAULT = ENGLISH;

    private static final Map<String, ProjectLanguage> BY_CODE =
            Arrays.stream(values()).collect(Collectors.toUnmodifiableMap(ProjectLanguage::code, Function.identity()));

    private final String code;
    private final String label;
    private final String description;

    ProjectLanguage(String code, String label, String description) {
        this.code = code;
        this.label = label;
        this.description = description;
    }

    /** The ISO 639-1 code, as stored and sent. */
    @JsonValue
    @Override
    public String code() {
        return code;
    }

    @Override
    public String label() {
        return label;
    }

    @Override
    public String description() {
        return description;
    }

    /**
     * A language as a person writes it: the code in any letter case, surrounding spaces ignored.
     * Also reads the stored code. Regional forms ({@code en-US}) are refused rather than shortened,
     * so nobody expects a difference GATA does not make.
     *
     * @throws IllegalArgumentException for anything else, naming the supported codes
     */
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static ProjectLanguage parse(String text) {
        ProjectLanguage language = BY_CODE.get(text.strip().toLowerCase(Locale.ROOT));
        if (language == null) {
            throw new IllegalArgumentException("Unknown language '" + text + "'; supported languages: "
                    + Arrays.stream(values()).map(l -> l.code + " (" + l.label + ")").collect(Collectors.joining(", ")));
        }
        return language;
    }
}
