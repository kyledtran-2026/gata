package net.peaxy.gata.core.release;

import net.peaxy.gata.core.embedding.Vectors;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VectorCodecTest {

    private static final int DIM = 1024;

    @Test
    void bytesAreLittleEndianBinary16() {
        // 1.0 = 0x3C00, -2.0 = 0xC000, 0.5 = 0x3800, 65504 = 0x7BFF
        assertArrayEquals(new byte[]{0x00, 0x3C, 0x00, (byte) 0xC0, 0x00, 0x38, (byte) 0xFF, 0x7B},
                VectorCodec.encode(new float[]{1.0f, -2.0f, 0.5f, 65504f}));
        float[] back = VectorCodec.decode(new byte[]{0x00, 0x3C, 0x00, (byte) 0xC0}, 2);
        assertEquals(1.0f, back[0]);
        assertEquals(-2.0f, back[1]);
    }

    @Test
    void unitVectorsSurviveCloselyEnoughToRankTheSame() {
        Random random = new Random(42);
        for (int n = 0; n < 50; n++) {
            float[] v = unit(random);
            float[] back = VectorCodec.decode(VectorCodec.encode(v), DIM);
            double maxError = 0;
            for (int i = 0; i < DIM; i++) {
                maxError = Math.max(maxError, Math.abs(v[i] - back[i]));
            }
            assertTrue(maxError < 1e-3, "max error " + maxError);
            assertTrue(Vectors.cosine(v, back) >= 0.9999, "cosine " + Vectors.cosine(v, back));
            assertEquals(1.0, VectorCodec.norm(back), 1e-3);
        }
    }

    @Test
    void refusesWhatFloat16CannotHold() {
        assertThrows(IllegalArgumentException.class, () -> VectorCodec.encode(new float[]{Float.NaN}));
        assertThrows(IllegalArgumentException.class, () -> VectorCodec.encode(new float[]{Float.POSITIVE_INFINITY}));
        assertThrows(IllegalArgumentException.class, () -> VectorCodec.encode(new float[]{70000f}), "overflows to infinity");
        // 0x7C00 is +infinity, 0x7E00 a NaN: a corrupt file, not a vector.
        assertThrows(IllegalArgumentException.class, () -> VectorCodec.decode(new byte[]{0x00, 0x7C}, 1));
        assertThrows(IllegalArgumentException.class, () -> VectorCodec.decode(new byte[]{0x00, 0x7E}, 1));
        assertThrows(IllegalArgumentException.class, () -> VectorCodec.decode(new byte[3], 2), "length");
    }

    @Test
    void streamsMoreVectorsThanOneBlock() throws IOException {
        Random random = new Random(7);
        List<float[]> vectors = new ArrayList<>();
        for (int i = 0; i < VectorCodec.BLOCK_VECTORS * 2 + 3; i++) {
            vectors.add(unit(random));
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        VectorCodec.Writer writer = new VectorCodec.Writer(bytes, DIM);
        for (float[] v : vectors) {
            writer.write(v);
        }
        writer.flush();
        assertEquals(vectors.size(), writer.count());
        assertEquals(VectorEncoding.FLOAT16_LE.fileSize(vectors.size(), DIM), bytes.size());

        VectorCodec.Reader reader = new VectorCodec.Reader(new ByteArrayInputStream(bytes.toByteArray()), DIM);
        int i = 0;
        while (reader.hasNext()) {
            assertArrayEquals(VectorCodec.decode(VectorCodec.encode(vectors.get(i)), DIM), reader.next());
            i++;
        }
        assertEquals(vectors.size(), i);
        assertEquals(vectors.size(), reader.count());
        assertFalse(reader.hasNext(), "stays at the end");
    }

    @Test
    void aCutOffFileIsNotAShorterOne() {
        byte[] bytes = Arrays.copyOf(VectorCodec.encode(new float[]{1, 0, 0, 0}), 7);
        VectorCodec.Reader reader = new VectorCodec.Reader(new ByteArrayInputStream(bytes), 4);
        assertThrows(UncheckedIOException.class, reader::hasNext);
    }

    @Test
    void writerRefusesAnotherDimension() {
        VectorCodec.Writer writer = new VectorCodec.Writer(new ByteArrayOutputStream(), 4);
        assertThrows(IllegalArgumentException.class, () -> writer.write(new float[3]));
    }

    @Test
    void vectorFileReadsRowsByPosition() throws IOException {
        Path file = Files.createTempFile("vectors", ".f16");
        try {
            float[][] rows = {{1, 0, 0, 0}, {0, 1, 0, 0}, {0, 0, 0.5f, -0.5f}};
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            for (float[] r : rows) {
                bytes.write(VectorCodec.encode(r));
            }
            Files.write(file, bytes.toByteArray());
            try (VectorCodec.VectorFile vf = new VectorCodec.VectorFile(file, 4)) {
                assertEquals(3, vf.count());
                assertArrayEquals(rows[2], vf.get(2));
                assertArrayEquals(rows[0], vf.get(0));
                assertThrows(IndexOutOfBoundsException.class, () -> vf.get(3));
            }
            Files.write(file, Arrays.copyOf(bytes.toByteArray(), 23));
            assertThrows(IOException.class, () -> new VectorCodec.VectorFile(file, 4).close());
        } finally {
            Files.deleteIfExists(file);
        }
    }

    static float[] unit(Random random) {
        float[] v = new float[DIM];
        double sum = 0;
        for (int i = 0; i < DIM; i++) {
            v[i] = (float) random.nextGaussian();
            sum += (double) v[i] * v[i];
        }
        float scale = (float) (1 / Math.sqrt(sum));
        for (int i = 0; i < DIM; i++) {
            v[i] *= scale;
        }
        return v;
    }
}
