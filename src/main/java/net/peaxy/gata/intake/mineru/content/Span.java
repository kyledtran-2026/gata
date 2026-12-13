package net.peaxy.gata.intake.mineru.content;

/**
 * One run of text inside a MinerU block. MinerU emits {@code text} and {@code equation_inline}
 * spans; any other span type is read as text so new MinerU versions do not lose content.
 */
public sealed interface Span {

    String content();

    record Text(String content) implements Span {
    }

    /** Inline formula as LaTeX. In scanned manuals these are often OCR'd units or superscripts. */
    record InlineMath(String content) implements Span {
    }
}
