package net.peaxy.gata.intake.security;

/**
 * What a key may do: read, or read and write. Each endpoint declares the level it needs; the HTTP
 * method does not decide it, because search and evaluate are POST and only read.
 */
public enum Level {

    READ,
    WRITE;

    /** Whether a key with this level may perform an operation that needs {@code needed}. */
    public boolean covers(Level needed) {
        return this == WRITE || needed == READ;
    }
}
