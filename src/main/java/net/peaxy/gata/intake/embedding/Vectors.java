package net.peaxy.gata.intake.embedding;

/**
 * Vectors in pgvector's text form ({@code [0.1,-0.2,...]}), so JdbcClient can write and read
 * {@code vector} columns with a cast and no driver type registration:
 * {@code CAST(:embedding AS vector)} to write, {@code embedding::text} to read.
 *
 * <p>{@link Float#toString} prints the shortest decimal that reads back as the same float, so a
 * vector survives the round trip exactly; canary references depend on that.
 */
public final class Vectors {

    private Vectors() {
    }

    public static String literal(float[] v) {
        StringBuilder out = new StringBuilder(v.length * 12 + 2).append('[');
        for (int i = 0; i < v.length; i++) {
            if (i > 0) {
                out.append(',');
            }
            if (!Float.isFinite(v[i])) {
                throw new IllegalArgumentException("Value " + i + " is not finite: " + v[i]);
            }
            out.append(v[i]);
        }
        return out.append(']').toString();
    }

    public static float[] parse(String text) {
        String s = text.strip();
        if (s.length() < 2 || s.charAt(0) != '[' || s.charAt(s.length() - 1) != ']') {
            throw new IllegalArgumentException("Not a vector: " + (s.length() > 40 ? s.substring(0, 40) + "..." : s));
        }
        String body = s.substring(1, s.length() - 1).strip();
        if (body.isEmpty()) {
            return new float[0];
        }
        String[] parts = body.split(",");
        float[] v = new float[parts.length];
        for (int i = 0; i < parts.length; i++) {
            v[i] = Float.parseFloat(parts[i].strip());
        }
        return v;
    }

    /** Cosine similarity in double precision; vectors of different lengths are a programming error. */
    public static double cosine(float[] a, float[] b) {
        if (a.length != b.length) {
            throw new IllegalArgumentException("Vectors of " + a.length + " and " + b.length + " dimensions");
        }
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            na += (double) a[i] * a[i];
            nb += (double) b[i] * b[i];
        }
        if (na == 0 || nb == 0) {
            return 0;
        }
        return dot / Math.sqrt(na * nb);
    }
}
