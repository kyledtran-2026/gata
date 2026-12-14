package net.peaxy.gata.core.release;

/** How the {@code vectors/*.f16} entries store values. */
public enum VectorEncoding {
    /**
     * IEEE-754 binary16, little-endian, row by row, no header. Half the size of float32; the HNSW
     * indexes already search at this precision ({@code halfvec}), so ranking does not change.
     */
    FLOAT16_LE(2);

    private final int bytesPerValue;

    VectorEncoding(int bytesPerValue) {
        this.bytesPerValue = bytesPerValue;
    }

    public int bytesPerValue() {
        return bytesPerValue;
    }

    /** Size of a vector file holding {@code count} vectors of {@code dimension} values. */
    public long fileSize(long count, int dimension) {
        return count * dimension * bytesPerValue;
    }
}
