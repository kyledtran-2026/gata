package net.peaxy.gata.intake.ingestion.settings;

import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsRepository.DocumentRef;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

/**
 * A document's subject. Step 400 reads it when it writes chunk headers, so a change applies the next
 * time that step runs for the document, for example with a refresh from step 400; chunks already
 * written keep their headers.
 */
@Service
public class DocumentSubjectService {

    private static final Logger LOG = LoggerFactory.getLogger(DocumentSubjectService.class);

    /** The column's length. A subject is in front of every chunk, so a sentence would crowd the text out. */
    static final int MAX_LENGTH = 200;

    /** @param subject null when the document has none */
    public record DocumentSubject(UUID documentId, UUID projectId, @Nullable String subject) {
    }

    private final IngestionSettingsRepository documents;
    private final DocumentSubjectRepository subjects;

    public DocumentSubjectService(IngestionSettingsRepository documents, DocumentSubjectRepository subjects) {
        this.documents = documents;
        this.subjects = subjects;
    }

    @Transactional(readOnly = true)
    public DocumentSubject get(UUID documentId) {
        DocumentRef doc = document(documentId);
        return new DocumentSubject(doc.documentId(), doc.projectId(), subjects.find(documentId));
    }

    @Transactional
    public DocumentSubject set(UUID documentId, @Nullable String subject) {
        String clean = clean(subject);
        DocumentRef doc = document(documentId);
        subjects.save(documentId, clean);
        LOG.info("Document {}: subject \"{}\"", documentId, clean);
        return new DocumentSubject(doc.documentId(), doc.projectId(), clean);
    }

    @Transactional
    public void clear(UUID documentId) {
        document(documentId);
        subjects.save(documentId, null);
        LOG.info("Document {}: subject removed", documentId);
    }

    /** One line, single spaces. Blank is refused, because it would silently mean "remove", which DELETE says plainly. */
    static String clean(@Nullable String subject) {
        String clean = subject == null ? "" : subject.strip().replaceAll("\\s+", " ");
        if (clean.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "subject is required; DELETE removes the document's subject");
        }
        if (clean.length() > MAX_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "subject is longer than " + MAX_LENGTH + " characters");
        }
        return clean;
    }

    private DocumentRef document(UUID documentId) {
        return documents.findDocument(documentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Document " + documentId + " not found"));
    }
}
