package local.kdt.gata.extraction.profile;

import local.kdt.gata.extraction.structure.Diagnostic;
import local.kdt.gata.extraction.structure.DocumentConventions;
import local.kdt.gata.extraction.structure.StructureBuilder;
import local.kdt.gata.extraction.structure.StructuredDocument;
import local.kdt.gata.mineru.content.ContentList;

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
