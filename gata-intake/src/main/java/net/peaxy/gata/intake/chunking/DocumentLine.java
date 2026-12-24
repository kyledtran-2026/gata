package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.structure.StructuredDocument;

/**
 * The first line of every chunk header of a document, as step 400 writes it, for other packages
 * that chunk a document the same way (the baseline indexes).
 */
public final class DocumentLine {

    private DocumentLine() {
    }

    /** The printed id and title, either alone when the other is missing, else the file name. */
    public static String of(StructuredDocument doc, String originalFilename) {
        return ChunkingStepHandler.documentLine(doc, originalFilename);
    }
}
