package net.peaxy.gata.chat.onprem.store;

import org.jspecify.annotations.Nullable;
import org.postgresql.PGConnection;
import org.postgresql.copy.PGCopyOutputStream;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Fills a table through Postgres' binary COPY. Most of a release is vectors, and in binary they go
 * from the package's float16 to the column's without being printed and parsed as decimal text.
 *
 * <p>Records are streamed, so a release of any size loads with a few buffers of memory.
 */
final class BinaryCopy {

    /** Writes one record's columns, in the order they were named. */
    @FunctionalInterface
    interface Row<T> {
        void write(BinaryCopy out, T record) throws IOException;
    }

    private static final byte[] SIGNATURE = {'P', 'G', 'C', 'O', 'P', 'Y', '\n', (byte) 0xff, '\r', '\n', 0};
    private static final Instant POSTGRES_EPOCH = Instant.parse("2000-01-01T00:00:00Z");
    private static final int TEXT_OID = 25;
    private static final int NULL = -1;
    private static final int BUFFER_BYTES = 256 * 1024;

    private final DataOutputStream out;

    private BinaryCopy(DataOutputStream out) {
        this.out = out;
    }

    /**
     * Copies every record and returns how many rows Postgres stored. The table must have been created
     * in the same transaction: FREEZE then writes rows that need no later vacuum.
     */
    static <T> long copy(Connection connection, String table, List<String> columns, Stream<T> records, Row<T> row)
            throws SQLException, IOException {
        String sql = "COPY " + table + " (" + String.join(", ", columns) + ") FROM STDIN (FORMAT binary, FREEZE)";
        PGCopyOutputStream target = new PGCopyOutputStream(connection.unwrap(PGConnection.class), sql, BUFFER_BYTES);
        try {
            DataOutputStream out = new DataOutputStream(target);
            out.write(SIGNATURE);
            out.writeInt(0); // flags
            out.writeInt(0); // no header extension
            BinaryCopy writer = new BinaryCopy(out);
            for (Iterator<T> it = records.iterator(); it.hasNext(); ) {
                out.writeShort(columns.size());
                row.write(writer, it.next());
            }
            out.writeShort(-1); // end of data
            return target.endCopy();
        } finally {
            // Still active only after a failure; the connection is unusable until the copy is cancelled.
            if (target.isActive()) {
                target.cancelCopy();
            }
        }
    }

    BinaryCopy uuid(@Nullable UUID value) throws IOException {
        if (value == null) {
            return none();
        }
        out.writeInt(2 * Long.BYTES);
        out.writeLong(value.getMostSignificantBits());
        out.writeLong(value.getLeastSignificantBits());
        return this;
    }

    BinaryCopy integer(@Nullable Integer value) throws IOException {
        if (value == null) {
            return none();
        }
        out.writeInt(Integer.BYTES);
        out.writeInt(value);
        return this;
    }

    BinaryCopy bool(boolean value) throws IOException {
        out.writeInt(1);
        out.writeByte(value ? 1 : 0);
        return this;
    }

    BinaryCopy text(@Nullable String value) throws IOException {
        return value == null ? none() : bytes(value.getBytes(StandardCharsets.UTF_8));
    }

    /** A timestamptz: microseconds since 2000. */
    BinaryCopy instant(@Nullable Instant value) throws IOException {
        if (value == null) {
            return none();
        }
        out.writeInt(Long.BYTES);
        out.writeLong(ChronoUnit.MICROS.between(POSTGRES_EPOCH, value));
        return this;
    }

    /** A text[] without nulls: dimensions, null flag, element type, then length, lower bound and elements. */
    BinaryCopy texts(List<String> values) throws IOException {
        List<byte[]> elements = values.stream().map(v -> v.getBytes(StandardCharsets.UTF_8)).toList();
        int dimensions = elements.isEmpty() ? 0 : 1; // an empty array has none
        int size = elements.stream().mapToInt(e -> Integer.BYTES + e.length).sum();
        out.writeInt((3 + 2 * dimensions) * Integer.BYTES + size);
        out.writeInt(dimensions);
        out.writeInt(0);
        out.writeInt(TEXT_OID);
        if (dimensions > 0) {
            out.writeInt(elements.size());
            out.writeInt(1);
            for (byte[] e : elements) {
                bytes(e);
            }
        }
        return this;
    }

    /** pgvector's halfvec: dimension, an unused short, then the values as float16, all big-endian. */
    BinaryCopy halfvec(float[] vector) throws IOException {
        byte[] bytes = new byte[(2 + vector.length) * Short.BYTES];
        bytes[0] = (byte) (vector.length >> 8);
        bytes[1] = (byte) vector.length;
        int at = 2 * Short.BYTES;
        for (float value : vector) {
            short half = Float.floatToFloat16(value);
            bytes[at++] = (byte) (half >> 8);
            bytes[at++] = (byte) half;
        }
        return bytes(bytes);
    }

    private BinaryCopy bytes(byte[] value) throws IOException {
        out.writeInt(value.length);
        out.write(value);
        return this;
    }

    private BinaryCopy none() throws IOException {
        out.writeInt(NULL);
        return this;
    }
}
