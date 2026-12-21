package net.peaxy.gata.intake.mineru;

import com.fasterxml.jackson.annotation.JsonCreator;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * MinerU settings ({@code gata.mineru.*}): the MinerU 4 API servers that parse documents.
 *
 * <p>In {@link Mode#ROUTER} mode every call goes to {@code routerUrl}. In {@link Mode#INSTANCES}
 * mode GATA picks one of {@code instances} for each submission and sends every later call for
 * that task to the same instance, because a MinerU API server keeps its task records in memory.
 *
 * <p>Durations use Spring's format ({@code 10s}, {@code 45m}), so units are explicit in YAML.
 */
@Validated
@ConfigurationProperties("gata.mineru")
public record MineruProperties(
        @NotNull @DefaultValue("instances") Mode mode,
        URI routerUrl,
        @DefaultValue List<URI> instances,
        /* Time to open a TCP connection. */
        @NotNull @DefaultValue("10s") Duration connectTimeout,
        /* Time to send a request and receive the response headers. Must cover uploading the largest file. */
        @NotNull @DefaultValue("180s") Duration readTimeout,
        /* Time allowed for a /v1/health call when choosing an instance. */
        @NotNull @DefaultValue("3s") Duration healthTimeout,
        @NotNull @DefaultValue("5s") Duration pollInterval,
        /* Longest a single parse may take before the task is abandoned and submitted again. */
        @NotNull @DefaultValue("45m") Duration taskTimeout,
        /* How long polling a running task rides out a server that does not answer before the attempt
           gives up. Longer than a MinerU restart: at the standard tier, loading models and warming up
           vLLM takes about three minutes. */
        @NotNull @DefaultValue("10m") Duration unreachableGrace,
        @Valid @DefaultValue ParseOptions parseOptions) {

    public enum Mode { ROUTER, INSTANCES }

    /**
     * MinerU 4 quality tiers for PDFs and images. Office, OpenDocument, EPUB, HTML and CSV files are
     * always parsed natively at the flash tier, whatever is requested.
     *
     * <p>Stored as the constant name; sent to MinerU in lower case ({@link #value()}).
     */
    @Catalogued(name = "parseTier", description = "MinerU quality tier requested for parsing a PDF or an image.",
            columns = {"gata_documents.parse_tier", "gata_ingestion_runs.parse_tier"})
    public enum Tier implements CodedValue {
        FLASH("Flash", "Native PDF text, no models: fast, but no OCR and no table structure from images."),
        BASIC("Basic", "Small models for OCR, formulas and tables; runs on a CPU."),
        STANDARD("Standard", "Small models plus the vision-language model for complex layouts; MinerU's default."),
        ADVANCED("Advanced", "More inference compute for difficult documents.");

        private final String label;
        private final String description;

        Tier(String label, String description) {
            this.label = label;
            this.description = description;
        }

        /** The form MinerU's API takes. */
        public String value() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** Any case, as people type it and as MinerU writes it ("standard", "STANDARD"). */
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public static Tier parse(String text) {
            return MineruProperties.parse(Tier.class, text, "tier");
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return description;
        }
    }

    /**
     * Where MinerU takes a PDF's text from. Stored as the constant name; sent to MinerU in lower case
     * ({@link #value()}).
     */
    @Catalogued(name = "parseOcrMode", description = "Where MinerU takes a PDF's text from when parsing it.",
            columns = {"gata_documents.parse_ocr_mode", "gata_ingestion_runs.parse_ocr_mode"})
    public enum OcrMode implements CodedValue {
        AUTO("Automatic", "MinerU chooses per page between the PDF's text layer and OCR."),
        TXT("Text layer", "Text comes from the PDF's own text layer; no OCR."),
        OCR("OCR", "Text is recognized from the rendered pages; the PDF's text layer is ignored.");

        private final String label;
        private final String description;

        OcrMode(String label, String description) {
            this.label = label;
            this.description = description;
        }

        /** The form MinerU's API takes. */
        public String value() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** Any case, as people type it and as the configuration writes it ("ocr", "OCR"). */
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public static OcrMode parse(String text) {
            return MineruProperties.parse(OcrMode.class, text, "ocrMode");
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return description;
        }
    }

    /**
     * Fields sent with every {@code POST /v1/tasks}.
     *
     * @param tier    requested tier; null lets the server choose its best available tier (standard,
     *                then basic, then flash). A tier the server does not offer is rejected, and the
     *                run fails at step 200 with MinerU's message.
     * @param ocrMode MinerU's {@code ocr_mode}
     */
    public record ParseOptions(@Nullable Tier tier, @NotNull @DefaultValue("auto") OcrMode ocrMode) {

        public ParseOptions {
            Objects.requireNonNull(ocrMode, "ocrMode");
        }

        /**
         * These options with a document's own values in place of the configured ones. A null field of
         * the override keeps the configured value, so an override cannot ask for "no tier" when the
         * deployment configures one: the deployment's tier is what its MinerU servers offer.
         */
        public ParseOptions withOverride(ParseOverride override) {
            return new ParseOptions(override.tier() != null ? override.tier() : tier,
                    override.ocrMode() != null ? override.ocrMode() : ocrMode);
        }
    }

    public MineruProperties {
        Objects.requireNonNull(mode, "gata.mineru.mode is required");
        // ${MINERU_ROUTER_URL:} binds to an empty URI rather than null.
        routerUrl = routerUrl == null || routerUrl.toString().isBlank() ? null : withoutTrailingSlash(routerUrl);
        // Trailing slashes are removed so the URL stored on a run always matches the configured one.
        instances = instances == null ? List.of() : instances.stream()
                .filter(u -> u != null && !u.toString().isBlank())
                .map(MineruProperties::withoutTrailingSlash)
                .distinct()
                .toList();
        switch (mode) {
            case ROUTER -> {
                if (routerUrl == null) {
                    throw new IllegalArgumentException("gata.mineru.router-url is required when gata.mineru.mode is router");
                }
            }
            case INSTANCES -> {
                if (instances.isEmpty()) {
                    throw new IllegalArgumentException("gata.mineru.instances needs at least one URL when gata.mineru.mode is instances");
                }
            }
        }
        requirePositive(pollInterval, "poll-interval");
        requirePositive(taskTimeout, "task-timeout");
        requirePositive(unreachableGrace, "unreachable-grace");
    }

    /** The parsing servers: the router, or every instance. */
    public List<URI> baseUrls() {
        return mode == Mode.ROUTER ? List.of(routerUrl) : instances;
    }

    /**
     * A constant by name in any case. Unknown text is an {@link IllegalArgumentException} naming the
     * values, which a request body turns into a 400 that says what to send.
     */
    private static <E extends Enum<E>> E parse(Class<E> type, @Nullable String text, String what) {
        String known = Arrays.stream(type.getEnumConstants()).map(Enum::name).collect(Collectors.joining(", "));
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException(what + " must be one of " + known);
        }
        try {
            return Enum.valueOf(type, text.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown " + what + " '" + text + "'; use one of " + known);
        }
    }

    private static URI withoutTrailingSlash(URI uri) {
        String s = uri.toString();
        return s.endsWith("/") ? URI.create(s.substring(0, s.length() - 1)) : uri;
    }

    private static void requirePositive(Duration d, String name) {
        if (d == null || d.isZero() || d.isNegative()) {
            throw new IllegalArgumentException("gata.mineru." + name + " must be positive");
        }
    }
}
