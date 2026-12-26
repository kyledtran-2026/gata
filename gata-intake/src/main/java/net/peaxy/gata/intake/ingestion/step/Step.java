package net.peaxy.gata.intake.ingestion.step;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Every pipeline step, in pipeline order: the one place Java names a step and says what it is.
 *
 * <p>A step has three names, each for its own job:
 * <ul>
 * <li>the <b>id</b> (400) is what the database stores and orders by: step lists, the run's current
 *     step, the hold point, the step log. Ids leave gaps, so a step can go between two others
 *     without renumbering, and the hundreds digit is the {@link Phase};</li>
 * <li>the <b>code</b> ({@code chunk}) is the stable name, as in {@code gata_ingestion_steps.code}:
 *     what configuration, request parameters, and the enum catalog use;</li>
 * <li>the <b>constant</b> ({@code CHUNK}) is what Java code uses.</li>
 * </ul>
 *
 * <p>The rows of {@code gata_ingestion_steps} (V1_10__seed_data.sql, V1_19 for step 205, V1_28
 * for step 215, and V1_31 for step 650) must match this enum by id and code: {@code StepTest} checks
 * those migrations in the build, and {@code StepCatalogVerifier} checks the database at startup.
 * Constants are declared in id order, so {@link #compareTo} is pipeline order too.
 *
 * <p>In JSON a step is its id ({@code "currentStep": 400}), so payloads keep the number people
 * match with step lists, and responses name the code beside it where a person reads it. Reading
 * JSON, and converting request parameters and configuration, accepts the id or the code.
 * {@link #toString()} is {@code "400 (chunk)"}, the form logs and error messages use.
 *
 * <p>Catalogued without columns: step columns hold the id and are checked by their foreign key to
 * {@code gata_ingestion_steps}, not by a {@code CHECK} list.
 */
@Catalogued(name = "step",
        description = "A pipeline step. Stored and sent as its id (attributes.id); the code is its stable name.")
public enum Step implements CodedValue {

    UPLOAD(100, "upload", Phase.INTAKE, null, "Upload",
            "File stored in the object store and registered"),
    PARSE_MINERU(200, "parse_mineru", Phase.PARSING, ModelService.MINERU, "Parsing (MinerU)",
            "Document parsed by MinerU 4 (PDF, image, Word, PowerPoint, OpenDocument, RTF, EPUB, HTML) and its output stored"),
    REREAD_TEXT(205, "reread_text", Phase.PARSING, null, "Text read again",
            "Text of MinerU's blocks read again from the PDF's text layer where the letters match and the word breaks are better"),
    PARSE_AUTHORED(210, "parse_authored", Phase.PARSING, null, "Parsing (authored file)",
            "Markdown, text, CSV, or spreadsheet converted to a content list"),
    CHECK_LANGUAGE(215, "check_language", Phase.PARSING, null, "Language check",
            "Document checked for text in the project's language, before any model step works on it"),
    DESCRIBE_IMAGES(300, "describe_images", Phase.ENRICHMENT, ModelService.VISION, "Image descriptions",
            "Images described by the vision model and stored in gata_images"),
    REREAD_TABLE_PAGES(310, "reread_table_pages", Phase.ENRICHMENT, ModelService.VISION, "Table pages read again",
            "Table pages without usable MinerU rows read again by the vision model"),
    EXTRACT_TABLES(320, "extract_tables", Phase.ENRICHMENT, ModelService.CHAT, "Tables",
            "Tables classified, normalized, described by the chat model, and stored in gata_tables"),
    CHUNK(400, "chunk", Phase.CHUNKING, null, "Chunking",
            "Document split into retrieval chunks; an uploaded image becomes a FIGURE chunk of its description"),
    CONTEXT_LINES(500, "context_lines", Phase.POST_CHUNKING, ModelService.CHAT, "Context lines",
            "Context lines: one model-written sentence per chunk placing it in its document, added to the chunk header"),
    QUESTIONS(600, "questions", Phase.POST_CHUNKING, ModelService.CHAT, "Questions",
            "Hypothetical questions written for each chunk by the chat model (HyPE)"),
    DOCUMENT_FACETS(650, "document_facets", Phase.POST_CHUNKING, ModelService.CHAT, "Document facets",
            "What the document covers (make, models, components, years, type), proposed by the chat model and checked against the text"),
    EMBED(700, "embed", Phase.INDEXING, ModelService.EMBEDDING, "Embedding",
            "Chunks embedded into every ACTIVE or BUILDING embedding space after a canary check"),
    COMPLETED(1000, "completed", Phase.DONE, null, "Completed",
            "Processing completed");

    // Built after the constants, as static fields of an enum are. toMap refuses a duplicate key, so
    // two steps with one id or code fail when the class loads, before anything can use them.
    private static final Map<Integer, Step> BY_ID =
            Arrays.stream(values()).collect(Collectors.toUnmodifiableMap(Step::id, Function.identity()));
    private static final Map<String, Step> BY_CODE =
            Arrays.stream(values()).collect(Collectors.toUnmodifiableMap(Step::code, Function.identity()));

    private final int id;
    private final String code;
    private final Phase phase;
    private final @Nullable ModelService service;
    private final String label;
    private final String description;

    Step(int id, String code, Phase phase, @Nullable ModelService service, String label, String description) {
        this.id = id;
        this.code = code;
        this.phase = phase;
        this.service = service;
        this.label = label;
        this.description = description;
    }

    /** The id the database stores: {@code gata_ingestion_steps.id}. */
    @JsonValue
    public int id() {
        return id;
    }

    /** The stable name: {@code gata_ingestion_steps.code}. */
    @Override
    public String code() {
        return code;
    }

    public Phase phase() {
        return phase;
    }

    /** The outside service the step calls; null for steps that call none (upload, authored parsing, the language check, chunking). */
    public @Nullable ModelService service() {
        return service;
    }

    @Override
    public String label() {
        return label;
    }

    /** What the step does, as in {@code gata_ingestion_steps.description}. */
    @Override
    public String description() {
        return description;
    }

    /** {@code id}, {@code phase} and {@code service} (null when none), for the enum catalog. */
    @Override
    public Map<String, Object> attributes() {
        // LinkedHashMap, because Map.of refuses the null service and has no order.
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("id", id);
        attributes.put("phase", phase.code());
        attributes.put("service", service == null ? null : service.code());
        return Collections.unmodifiableMap(attributes);
    }

    /** True when this step comes before {@code other} in the pipeline. */
    public boolean isBefore(Step other) {
        return id < other.id;
    }

    /** True when this step comes after {@code other} in the pipeline. */
    public boolean isAfter(Step other) {
        return id > other.id;
    }

    /** {@code "400 (chunk)"}: the id people match with step lists, and the name that says what it is. */
    @Override
    public String toString() {
        return id + " (" + code + ")";
    }

    // ---------------------------------------------------------------- lookups

    /** First step of every step list ({@code gata_first_step()} in SQL). */
    public static Step first() {
        return UPLOAD;
    }

    /** Last step of every step list ({@code gata_last_step()} in SQL); a run is complete standing on it, DONE. */
    public static Step last() {
        return COMPLETED;
    }

    /**
     * The ids of {@code steps}, in the given order: for SQL, where steps are integers
     * ({@code current_step = ANY (CAST(:steps AS integer[]))}).
     */
    public static List<Integer> ids(Collection<Step> steps) {
        return steps.stream().map(Step::id).toList();
    }

    /** The step with this id, if there is one. */
    public static Optional<Step> find(int id) {
        return Optional.ofNullable(BY_ID.get(id));
    }

    /**
     * The step with this id. For ids read from the database, where an unknown id means the catalog
     * and the enum disagree, which {@code StepCatalogVerifier} stops at startup.
     *
     * @throws IllegalArgumentException for an unknown id
     */
    public static Step of(int id) {
        Step step = BY_ID.get(id);
        if (step == null) {
            throw new IllegalArgumentException("Unknown step id " + id + "; known steps: " + known());
        }
        return step;
    }

    /**
     * The step with this code, exactly as stored ({@code parse_mineru}).
     *
     * @throws IllegalArgumentException for an unknown code
     */
    public static Step ofCode(String code) {
        Step step = BY_CODE.get(code);
        if (step == null) {
            throw new IllegalArgumentException("Unknown step code '" + code + "'; known steps: " + known());
        }
        return step;
    }

    /**
     * A step as a person or a configuration file writes it: an id ({@code 400}) or a code in any
     * letter case ({@code chunk}, {@code CHUNK}), with surrounding spaces ignored. The constant
     * name is the code in capitals, so it is accepted as well. Dashes stand for underscores
     * ({@code parse-mineru}): Spring Boot drops underscores from map keys in configuration, so a
     * step keyed in YAML is written that way.
     *
     * @throws IllegalArgumentException for anything else, naming the known steps
     */
    public static Step parse(String text) {
        String value = text.strip();
        if (!value.isEmpty() && value.chars().allMatch(Character::isDigit)) {
            // Up to 9 digits always fits in an int; a longer number cannot be a step anyway.
            if (value.length() > 9) {
                throw new IllegalArgumentException("Unknown step id " + value + "; known steps: " + known());
            }
            return of(Integer.parseInt(value));
        }
        Step step = BY_CODE.get(value.toLowerCase(Locale.ROOT).replace('-', '_'));
        if (step == null) {
            throw new IllegalArgumentException("Unknown step '" + text + "'; use an id or a code: " + known());
        }
        return step;
    }

    /**
     * Jackson's way in: a JSON number is an id, a JSON string is anything {@link #parse} takes.
     * Delegating, so Jackson hands over the value as read rather than matching constant names.
     */
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    static Step fromJson(@Nullable Object value) {
        return switch (value) {
            case null -> throw new IllegalArgumentException("A step is required; known steps: " + known());
            case Integer id -> of(id);
            case String text -> parse(text);
            default -> throw new IllegalArgumentException(
                    "A step is an id or a code, not " + value + "; known steps: " + known());
        };
    }

    private static String known() {
        return Arrays.stream(values()).map(Step::toString).collect(Collectors.joining(", "));
    }
}
