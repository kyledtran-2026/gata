package net.peaxy.gata.intake.ingestion.settings;

import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsRepository.DocumentRef;
import net.peaxy.gata.intake.mineru.MineruProperties;
import net.peaxy.gata.intake.mineru.MineruProperties.ParseOptions;
import net.peaxy.gata.intake.mineru.ParseOverride;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

/**
 * A document's own MinerU parse options.
 *
 * <p>The override is read by step 200 when it submits the document, so it applies to the next
 * parse: a new run ({@code POST …/documents?incrementRun=true}) or a refresh from step 200. Runs
 * already parsed keep their text; each run records what it was submitted with. Documents that
 * step 200 does not parse (Markdown, text, CSV and spreadsheets, read by step 210) are accepted
 * and unaffected, so an override can be set before a document's type is settled.
 */
@Service
public class DocumentParseOptionsService {

    private static final Logger LOG = LoggerFactory.getLogger(DocumentParseOptionsService.class);

    /**
     * @param override  the document's own values; a null field follows the configuration
     * @param effective what the next submission sends: the configuration with the override applied
     */
    public record DocumentParseOptions(UUID documentId, UUID projectId, ParseOverride override,
                                       ParseOptions effective) {
    }

    private final IngestionSettingsRepository documents;
    private final DocumentParseOptionsRepository options;
    private final MineruProperties mineru;

    public DocumentParseOptionsService(IngestionSettingsRepository documents, DocumentParseOptionsRepository options,
                                       MineruProperties mineru) {
        this.documents = documents;
        this.options = options;
        this.mineru = mineru;
    }

    @Transactional(readOnly = true)
    public DocumentParseOptions get(UUID documentId) {
        DocumentRef doc = document(documentId);
        return response(doc, options.override(documentId));
    }

    /**
     * Replaces the override with the request: a field left out or null follows the configuration.
     * A request with neither field is refused, because it would silently mean "remove", which DELETE
     * says plainly.
     */
    @Transactional
    public DocumentParseOptions set(UUID documentId, ParseOverride request) {
        if (request == null || request.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Set ocrMode (AUTO, TXT, OCR) or tier (FLASH, BASIC, STANDARD, ADVANCED); "
                            + "DELETE removes the document's parse options");
        }
        DocumentRef doc = document(documentId);
        options.save(documentId, request);
        LOG.info("Document {}: parse options ocrMode {}, tier {}", documentId, request.ocrMode(), request.tier());
        return response(doc, request);
    }

    /** Removes the override, so the configured options apply to the document's next parse. */
    @Transactional
    public void clear(UUID documentId) {
        document(documentId);
        options.save(documentId, ParseOverride.NONE);
        LOG.info("Document {}: parse options removed", documentId);
    }

    private DocumentRef document(UUID documentId) {
        return documents.findDocument(documentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Document " + documentId + " not found"));
    }

    private DocumentParseOptions response(DocumentRef doc, ParseOverride override) {
        return new DocumentParseOptions(doc.documentId(), doc.projectId(), override,
                mineru.parseOptions().withOverride(override));
    }
}
