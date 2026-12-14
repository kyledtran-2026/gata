package net.peaxy.gata.core.release;

import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Iterator;
import java.util.NoSuchElementException;

/**
 * Vectors as {@link VectorEncoding#FLOAT16_LE}: IEEE-754 binary16, little-endian, row by row, no
 * header. Conversion uses {@link Float#floatToFloat16} and {@link Float#float16ToFloat} (round to
 * nearest even), so it needs no library and matches what numpy's {@code float16} and pgvector's
 * {@code halfvec} produce.
 *
 * <p>{@link Writer} and {@link Reader} stream in blocks of {@value #BLOCK_VECTORS} vectors, so a
 * vector file of hundreds of megabytes never sits in memory. {@link VectorFile} reads single rows
 * of an extracted file by position, which is how a loader fetches the vectors of a few hits.
 */
public final class VectorCodec {

    /** Bytes per value. */
    public static final int BYTES = VectorEncoding.FLOAT16_LE.bytesPerValue();
    /** Largest finite binary16 value; anything beyond becomes infinity and is refused. */
    public static final float MAX_VALUE = 65504f;
    static final int BLOCK_VECTORS = 256;

    private VectorCodec() {
    }

    /** Encodes one vector into {@code out} at its position. */
    public static void encode(float[] vector, ByteBuffer out) {
        ByteBuffer le = out.order() == ByteOrder.LITTLE_ENDIAN ? out : out.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int start = le.position();
        for (int i = 0; i < vector.length; i++) {
            float f = vector[i];
            // NaN and infinity carry no meaning in an embedding, and a value past 65504 would turn into one.
            if (!Float.isFinite(f) || Math.abs(f) > MAX_VALUE) {
                throw new IllegalArgumentException("Value " + i + " cannot be stored as float16: " + f);
            }
            le.putShort(Float.floatToFloat16(f));
        }
        if (le != out) {
            out.position(start + vector.length * BYTES);
        }
    }

    public static byte[] encode(float[] vector) {
        ByteBuffer b = ByteBuffer.allocate(vector.length * BYTES).order(ByteOrder.LITTLE_ENDIAN);
        encode(vector, b);
        return b.array();
    }

    /**
     * Decodes {@code dimension} values from {@code in} at its position.
     *
     * @throws IllegalArgumentException when a value is NaN or infinite: a corrupt or foreign file
     */
    public static float[] decode(ByteBuffer in, int dimension) {
        ByteBuffer le = in.order() == ByteOrder.LITTLE_ENDIAN ? in : in.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int start = le.position();
        float[] v = new float[dimension];
        for (int i = 0; i < dimension; i++) {
            v[i] = Float.float16ToFloat(le.getShort());
            if (!Float.isFinite(v[i])) {
                throw new IllegalArgumentException("Value " + i + " is not finite");
            }
        }
        if (le != in) {
            in.position(start + dimension * BYTES);
        }
        return v;
    }

    public static float[] decode(byte[] bytes, int dimension) {
        if (bytes.length != dimension * BYTES) {
            throw new IllegalArgumentException(bytes.length + " bytes do not hold " + dimension + " float16 values");
        }
        return decode(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN), dimension);
    }

    /** Euclidean length; a normalized vector read back from float16 is within about 1e-3 of 1. */
    public static double norm(float[] v) {
        double sum = 0;
        for (float f : v) {
            sum += (double) f * f;
        }
        return Math.sqrt(sum);
    }

    /** Writes vectors of one dimension to a stream, a block at a time. Does not close the stream. */
    public static final class Writer {

        private final OutputStream out;
        private final int dimension;
        private final ByteBuffer block;
        private long count;

        public Writer(OutputStream out, int dimension) {
            this.out = out;
            this.dimension = Require.positive(dimension, "dimension");
            this.block = ByteBuffer.allocate(BLOCK_VECTORS * dimension * BYTES).order(ByteOrder.LITTLE_ENDIAN);
        }

        public void write(float[] vector) throws IOException {
            if (vector.length != dimension) {
                throw new IllegalArgumentException("Vector " + count + " has " + vector.length
                        + " values; the file holds " + dimension);
            }
            if (block.remaining() < dimension * BYTES) {
                flush();
            }
            encode(vector, block);
            count++;
        }

        /** Writes the buffered vectors; called by the owner before it closes the stream. */
        public void flush() throws IOException {
            out.write(block.array(), 0, block.position());
            block.clear();
        }

        public long count() {
            return count;
        }
    }

    /** Reads vectors of one dimension from a stream until it ends. Does not close the stream. */
    public static final class Reader implements Iterator<float[]> {

        private final InputStream in;
        private final int dimension;
        private final byte[] row;
        private long index;
        private boolean ended;
        private boolean peeked;

        public Reader(InputStream in, int dimension) {
            this.in = in;
            this.dimension = Require.positive(dimension, "dimension");
            this.row = new byte[dimension * BYTES];
        }

        @Override
        public boolean hasNext() {
            if (!peeked && !ended) {
                peeked = readRow();
                ended = !peeked;
            }
            return peeked;
        }

        @Override
        public float[] next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            peeked = false;
            try {
                return decode(ByteBuffer.wrap(row).order(ByteOrder.LITTLE_ENDIAN), dimension);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Vector " + index + ": " + e.getMessage(), e);
            } finally {
                index++;
            }
        }

        /** Vectors returned so far. */
        public long count() {
            return index;
        }

        /** True when a whole row was read; false at a clean end; a partial row is a broken file. */
        private boolean readRow() {
            try {
                int n = in.readNBytes(row, 0, row.length);
                if (n == 0) {
                    return false;
                }
                if (n < row.length) {
                    throw new UncheckedIOException(new EOFException("Vector " + index + " is cut off after "
                            + n + " of " + row.length + " bytes"));
                }
                return true;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    /**
     * Random access to the rows of an extracted vector file, by position: a loader reads only the
     * vectors of the hits it ranks. Reads go through a positional channel, so concurrent callers
     * need no lock.
     */
    public static final class VectorFile implements Closeable {

        private final FileChannel channel;
        private final int dimension;
        private final long count;

        public VectorFile(Path file, int dimension) throws IOException {
            this.dimension = Require.positive(dimension, "dimension");
            this.channel = FileChannel.open(file, StandardOpenOption.READ);
            long size = channel.size();
            long rowBytes = (long) dimension * BYTES;
            if (size % rowBytes != 0) {
                channel.close();
                throw new IOException(file + " holds " + size + " bytes, not whole vectors of " + dimension + " values");
            }
            this.count = size / rowBytes;
        }

        public long count() {
            return count;
        }

        public int dimension() {
            return dimension;
        }

        public float[] get(long row) throws IOException {
            if (row < 0 || row >= count) {
                throw new IndexOutOfBoundsException("Row " + row + " of " + count);
            }
            ByteBuffer b = ByteBuffer.allocate(dimension * BYTES).order(ByteOrder.LITTLE_ENDIAN);
            long position = row * dimension * BYTES;
            while (b.hasRemaining()) {
                int n = channel.read(b, position + b.position());
                if (n < 0) {
                    throw new EOFException("Row " + row + " is cut off");
                }
            }
            b.flip();
            return decode(b, dimension);
        }

        @Override
        public void close() throws IOException {
            channel.close();
        }
    }
}
