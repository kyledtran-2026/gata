package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.intake.mineru.content.ElementRef;
import org.jspecify.annotations.Nullable;

/**
 * Something about the MinerU output a person may want to check. Building never fails on content;
 * it records what it could not interpret and carries on.
 */
public record Diagnostic(Code code, String message, @Nullable ElementRef ref) {

    public enum Code {
        /** A table page has no rows in the output; only its image exists. */
        TABLE_NOT_EXTRACTED,
        /**
         * A numbered heading did not fit the open chapter (a bound-in manual's own numbering); it was
         * kept as an unnumbered heading or, without a usable title, as body text.
         */
        NUMBERING_OUT_OF_SEQUENCE,
        /** A chapter or appendix was opened from page labels because its heading was not recognized. */
        SECTION_FROM_PAGE_LABEL,
        /**
         * A chapter or appendix whose heading was only its label was named from the contents or its
         * running header ({@link SectionNamer}); the message says which.
         */
        SECTION_NAMED,
        /** A block type this version does not know; its text was kept as body text. */
        UNKNOWN_BLOCK
    }
}
