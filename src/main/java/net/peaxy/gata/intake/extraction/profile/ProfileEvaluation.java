package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.extraction.structure.Diagnostic;
import net.peaxy.gata.intake.extraction.structure.DocumentConventions;
import net.peaxy.gata.intake.extraction.structure.StructureBuilder;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.mineru.content.ContentList;

/** A document built with one profile's conventions, and how well that went. */
public record ProfileEvaluation(StructuredDocument document, ProfileScore score) {

    public static ProfileEvaluation of(ContentList list, DocumentConventions conventions) {
        StructuredDocument doc = StructureBuilder.build(list, conventions);
        long issues = doc.diagnostics().stream()
                .filter(d -> d.code() == Diagnostic.Code.NUMBERING_OUT_OF_SEQUENCE)
                .count();
        return new ProfileEvaluation(doc, ProfileScore.of(doc, list.pages().size(), issues));
    }
}
