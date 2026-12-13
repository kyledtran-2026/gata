package net.peaxy.gata.intake.search;

/** Which retrieval a search uses. */
public enum SearchMode {
    /** Nearest vectors in the ACTIVE embedding space. */
    VECTOR,
    /** English full text over header and text, plus part numbers and codes by substring. */
    KEYWORD,
    /** Both, fused by reciprocal rank: what retrieval should use unless one is being measured alone. */
    HYBRID
}
