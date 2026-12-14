package net.peaxy.gata.intake.common.util;

/**
 * Which character normalizations {@link StringCleaner} applies on top of its fixed cleaning
 * (invisible characters, ligatures, line endings, non-breaking spaces). Each one only maps
 * characters that look alike to the plain form people type and search for; none changes a value.
 *
 * @param hyphens hyphen look-alikes become the ASCII hyphen-minus: hyphen U+2010, non-breaking
 *                hyphen U+2011, figure dash U+2012, minus sign U+2212, small and fullwidth
 *                hyphen-minus U+FE63 and U+FF0D. "MS51957‑28" printed with a non-breaking hyphen
 *                then matches a search for "MS51957-28", and a word broken at a line end with one
 *                is seen by the split-word repair. En and em dashes are left alone: an en dash
 *                marks a range ("95–110") and an em dash a break in a sentence.
 * @param spaces  typographic spaces become a plain space: en, em, thin, hair, figure, and
 *                punctuation spaces U+2000 to U+200A, the medium mathematical space U+205F, the
 *                ogham space U+1680, and the ideographic space U+3000. Java's {@code \s} and the
 *                tokenizer's word splitting do not all treat them as spaces.
 * @param nfc     Unicode canonical composition (NFC): a letter followed by a combining accent
 *                becomes the one precomposed character ("e" + U+0301 becomes "é"), so both
 *                spellings of a word match. It also maps the ohm sign U+2126 to Ω and the
 *                angstrom sign U+212B to Å, which Unicode defines as the same characters. NFKC
 *                is not used, because it also turns "m²" into "m2" and "½" into "1⁄2".
 */
public record TextNormalization(boolean hyphens, boolean spaces, boolean nfc) {

    /** Everything on: what GATA applies unless configured otherwise. */
    public static final TextNormalization DEFAULT = new TextNormalization(true, true, true);

    /** Only the fixed cleaning. */
    public static final TextNormalization NONE = new TextNormalization(false, false, false);
}
