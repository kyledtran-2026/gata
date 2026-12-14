package net.peaxy.gata.core.release;

import net.peaxy.gata.core.embedding.Canary;
import net.peaxy.gata.core.embedding.EmbeddingSpec;
import net.peaxy.gata.core.embedding.QuerySpec;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * The embedding space of a release: what the stored vectors are, and how GATA-CHAT must make query
 * vectors to compare with them.
 *
 * <p>The spec is carried as its fields rather than its canonical text, and the fingerprint is
 * checked against it here, so a manifest whose spec and fingerprint disagree does not load. A
 * reader in another language recomputes the fingerprint with the canonical form documented on
 * {@link EmbeddingSpec#canonical()}.
 *
 * @param name              readable label, as gata_embedding_spaces.name
 * @param fingerprint       SHA-256 of the spec's canonical form: the space's identity
 * @param queryTemplate     the model's query format; filled with the project's instruction
 * @param canaryInstruction the instruction the QUERY canaries were embedded with
 * @param minCanaryCosine   every canary must reach this cosine on the loading install's server
 */
public record SpaceInfo(String name, String fingerprint, EmbeddingSpec spec, String queryTemplate,
                        String canaryInstruction, VectorEncoding vectorEncoding, List<CanaryEntry> canaries,
                        double minCanaryCosine) {

    public SpaceInfo {
        Require.text(name, "name");
        Require.sha256(fingerprint, "fingerprint");
        Require.nonNull(spec, "spec");
        if (!fingerprint.equals(spec.fingerprint())) {
            throw new IllegalArgumentException("The space's fingerprint " + fingerprint
                    + " is not that of its spec (" + spec.fingerprint() + ")");
        }
        // Both checked by QuerySpec: one {query}, at most one {instruction}, and an instruction where one is needed.
        new QuerySpec(queryTemplate, canaryInstruction);
        Require.nonNull(vectorEncoding, "vectorEncoding");
        canaries = Require.list(canaries);
        if (canaries.isEmpty()) {
            throw new IllegalArgumentException("A space needs canaries; without them a loader cannot check its server");
        }
        for (int i = 0; i < canaries.size(); i++) {
            CanaryEntry c = canaries.get(i);
            if (c.canaryNo() != i + 1) {
                throw new IllegalArgumentException("Canaries must be numbered 1.." + canaries.size() + " in order");
            }
            if (c.vector().length != spec.dimension()) {
                throw new IllegalArgumentException("Canary " + c.canaryNo() + " has " + c.vector().length
                        + " values; the space has " + spec.dimension());
            }
        }
        if (!(minCanaryCosine > 0 && minCanaryCosine <= 1)) {
            throw new IllegalArgumentException("minCanaryCosine must be in (0, 1], not " + minCanaryCosine);
        }
    }

    /** The space as GATA-IN registered it; the fingerprint and name come from the spec. */
    public static SpaceInfo of(EmbeddingSpec spec, String queryTemplate, String canaryInstruction,
                               List<Canary> canaries, double minCanaryCosine) {
        return new SpaceInfo(spec.name(), spec.fingerprint(), spec, queryTemplate, canaryInstruction,
                VectorEncoding.FLOAT16_LE, canaries.stream().map(CanaryEntry::of).toList(), minCanaryCosine);
    }

    public int dimension() {
        return spec.dimension();
    }

    /** How this project's queries become model input; GATA-CHAT logs its {@code sha256()} with each query. */
    public QuerySpec querySpec(String projectInstruction) {
        return new QuerySpec(queryTemplate, projectInstruction);
    }

    /** The query format the QUERY canaries were made with. */
    public QuerySpec canaryQuerySpec() {
        return new QuerySpec(queryTemplate, canaryInstruction);
    }

    /** The canaries as core's canary check takes them, with their reference vectors. */
    public List<Canary> toCanaries() {
        List<Canary> out = new ArrayList<>(canaries.size());
        canaries.forEach(c -> out.add(c.toCanary()));
        return out;
    }

    /**
     * One canary. The reference vector is base64 of float32 little-endian values rather than a
     * JSON number array: a loader compares at cosine 0.995 and above, so the reference must reach
     * it bit for bit, which decimal text only does with careful parsers, and it is a quarter of
     * the size.
     *
     * @param reference base64 of the vector's float32 values, little-endian
     */
    public record CanaryEntry(int canaryNo, Canary.Role role, String text, String reference) {

        public CanaryEntry {
            Require.positive(canaryNo, "canaryNo");
            Require.nonNull(role, "role");
            Require.text(text, "text");
            Require.text(reference, "reference");
            decode(reference);
        }

        public static CanaryEntry of(Canary canary) {
            return new CanaryEntry(canary.canaryNo(), canary.role(), canary.text(), encode(canary.reference()));
        }

        public float[] vector() {
            return decode(reference);
        }

        public Canary toCanary() {
            return new Canary(canaryNo, role, text, vector());
        }

        static String encode(float[] v) {
            ByteBuffer b = ByteBuffer.allocate(v.length * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
            for (float f : v) {
                b.putFloat(f);
            }
            return Base64.getEncoder().encodeToString(b.array());
        }

        static float[] decode(String base64) {
            byte[] bytes;
            try {
                bytes = Base64.getDecoder().decode(base64);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("A canary reference is not base64", e);
            }
            if (bytes.length == 0 || bytes.length % Float.BYTES != 0) {
                throw new IllegalArgumentException("A canary reference must hold whole float32 values, not "
                        + bytes.length + " bytes");
            }
            ByteBuffer b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            float[] v = new float[bytes.length / Float.BYTES];
            for (int i = 0; i < v.length; i++) {
                v[i] = b.getFloat();
                if (!Float.isFinite(v[i])) {
                    throw new IllegalArgumentException("A canary reference holds a value that is not finite");
                }
            }
            return v;
        }
    }
}
