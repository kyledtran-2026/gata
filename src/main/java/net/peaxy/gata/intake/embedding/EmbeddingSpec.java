package net.peaxy.gata.intake.embedding;

import net.peaxy.gata.intake.common.util.Hashes;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Everything that shapes a stored (document) vector. Two systems whose specs have the same
 * fingerprint produce interchangeable document vectors; vectors of different fingerprints are
 * never compared. GATA-IN stores the fingerprint with every embedding space, and a release carries
 * it to GATA-CHAT.
 *
 * <p>Not part of it, because they change how vectors are requested and not what they are: the
 * served model name, URL, batch size, and the server's context limit. Also not part of it: the
 * query side ({@link QuerySpec}). The model reads an instruction on queries only, so changing a
 * query instruction never makes stored vectors incompatible.
 *
 * <p>The fingerprint names what the vectors should be; it cannot prove a server delivers them. The
 * canary check measures that.
 *
 * @param specVersion      version of the canonical form; raised when a field is added
 * @param modelId          canonical model id, for example {@code Qwen/Qwen3-Embedding-0.6B}
 * @param modelRevision    Hugging Face commit of the weights, or {@code sha256:<hex>} of the weights file
 * @param dimension        vector length the model returns
 * @param pooling          how the model turns token states into one vector
 * @param normalized       whether vectors are stored at unit length
 * @param distance         the distance searches use
 * @param documentTemplate how stored text is wrapped before embedding; holds {@code {text}} once
 * @param tokenizerSha256  SHA-256 of the model's {@code tokenizer.json}
 */
public record EmbeddingSpec(int specVersion, String modelId, String modelRevision, int dimension,
                            Pooling pooling, boolean normalized, Distance distance,
                            String documentTemplate, String tokenizerSha256) {

    public static final int SPEC_VERSION = 1;
    /** pgvector's limit for an unindexed {@code vector} value. */
    public static final int MAX_DIMENSION = 16_000;
    public static final String TEXT = "{text}";

    /** Hex characters of the fingerprint shown in names and logs, the same length as a prompt version. */
    static final int SHORT_LENGTH = 12;

    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-f]{64}");

    public enum Pooling { LAST_TOKEN, MEAN, CLS }

    /** Cosine only: GATA's indexes and searches use {@code <=>}. A new distance needs new index code. */
    public enum Distance { COSINE }

    public EmbeddingSpec {
        if (specVersion < 1 || specVersion > SPEC_VERSION) {
            throw new IllegalArgumentException("Unknown embedding spec version " + specVersion);
        }
        modelId = requireText(modelId, "modelId");
        modelRevision = requireText(modelRevision, "modelRevision");
        if (dimension < 1 || dimension > MAX_DIMENSION) {
            throw new IllegalArgumentException("dimension must be 1 to " + MAX_DIMENSION + ", not " + dimension);
        }
        Objects.requireNonNull(pooling, "pooling");
        Objects.requireNonNull(distance, "distance");
        checkDocumentTemplate(documentTemplate);
        if (tokenizerSha256 == null || !SHA256_HEX.matcher(tokenizerSha256).matches()) {
            throw new IllegalArgumentException("tokenizerSha256 must be 64 lowercase hex characters");
        }
    }

    /** The spec of the current version; what new spaces are registered with. */
    public static EmbeddingSpec of(String modelId, String modelRevision, int dimension, Pooling pooling,
                                   boolean normalized, String documentTemplate, String tokenizerSha256) {
        return new EmbeddingSpec(SPEC_VERSION, modelId, modelRevision, dimension, pooling, normalized,
                Distance.COSINE, documentTemplate, tokenizerSha256);
    }

    /** Rejects a template without exactly one {@code {text}}: text missing or embedded twice. */
    public static void checkDocumentTemplate(String template) {
        if (template == null || occurrences(template, TEXT) != 1) {
            throw new IllegalArgumentException("The document template must contain " + TEXT + " exactly once");
        }
    }

    /**
     * One field per line in a fixed order. Written by hand rather than serialized, so a Jackson
     * upgrade or a reordered record component cannot change a stored fingerprint. A new field is
     * appended at the end, with a new {@link #SPEC_VERSION}.
     */
    public String canonical() {
        return """
                specVersion=%d
                modelId=%s
                modelRevision=%s
                dimension=%d
                pooling=%s
                normalized=%b
                distance=%s
                documentTemplate=%s
                tokenizerSha256=%s
                """.formatted(specVersion, quote(modelId), quote(modelRevision), dimension, pooling,
                normalized, distance, quote(documentTemplate), quote(tokenizerSha256));
    }

    /** SHA-256 of {@link #canonical()}; Postgres checks the stored pair with the same function. */
    public String fingerprint() {
        return Hashes.sha256Hex(canonical());
    }

    public String shortFingerprint() {
        return fingerprint().substring(0, SHORT_LENGTH);
    }

    /**
     * Readable label for logs and releases: {@code qwen3-embedding-0.6b-d1024-3f9a2c1b7e44}. The
     * fingerprint part keeps two specs of one model apart (another revision, another tokenizer).
     */
    public String name() {
        String model = modelId.substring(modelId.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9.]+", "-");
        return model + "-d" + dimension + "-" + shortFingerprint();
    }

    /** Applies the document template; text is inserted last, so it is never scanned for placeholders. */
    public String documentInput(String text) {
        return documentTemplate.replace(TEXT, text);
    }

    /** JSON-style quoting, so a template holding a newline or "=" cannot run into the next line. */
    private static String quote(String s) {
        return '"' + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + '"';
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value.strip();
    }

    static int occurrences(String text, String token) {
        int count = 0;
        for (int i = text.indexOf(token); i >= 0; i = text.indexOf(token, i + token.length())) {
            count++;
        }
        return count;
    }
}
