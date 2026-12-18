package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.ParsedDocument;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileResolver;
import net.peaxy.gata.intake.extraction.profile.ContentLists;
import net.peaxy.gata.intake.extraction.structure.StructureBuilder;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.table.TableCandidate.Part;
import net.peaxy.gata.intake.extraction.table.TableClassificationRepository.SourceFile;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.objectstore.ObjectKeys;
import net.peaxy.gata.intake.objectstore.ObjectNotFoundException;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Classifies the tables of parsed documents for a person to review before table extraction is
 * built per category: one document in detail, or totals over a project's sample.
 *
 * <p>The structure is built with the profile the run would use ({@link ExtractionProfileResolver#forRun}),
 * so continuation tables are joined exactly as chunking will join them.
 *
 * <p>With {@code probe}, every page that needs re-extraction is checked further: the source PDF for
 * a text layer inside the table's box ({@link PdfTextLayerProbe}) and MinerU's table image for the
 * direction of its text ({@link OrientationProbe}). Probing downloads the source PDF once per
 * document, so it is off by default. Like the profile recommendation, this runs in the request.
 */
@Service
public class TableClassificationService {

    private static final Logger LOG = LoggerFactory.getLogger(TableClassificationService.class);

    static final int DEFAULT_SAMPLE = 10;
    static final int MAX_SAMPLE = 50;

    /**
     * One document's tables.
     *
     * @param profile name and version of the extraction profile the structure was built with
     */
    public record DocumentResult(UUID documentId, String filename, UUID runId, String profile,
                                 TableClassification classification) {
    }

    /** One document's totals, for the project view. */
    public record DocumentTotals(UUID documentId, String filename, UUID runId, String profile,
                                 TableClassification.Summary summary, List<String> notes) {
    }

    public record ProjectResult(UUID projectId, List<DocumentTotals> documents, TableClassification.Summary totals,
                                List<String> notes) {
    }

    private final ExtractionProfileRepository documents;
    private final ContentLists contentLists;
    private final ExtractionProfileResolver resolver;
    private final TableClassificationRepository repository;
    private final ObjectStoreService store;

    public TableClassificationService(ExtractionProfileRepository documents, ContentLists contentLists,
                                      ExtractionProfileResolver resolver, TableClassificationRepository repository,
                                      ObjectStoreService store) {
        this.documents = documents;
        this.contentLists = contentLists;
        this.resolver = resolver;
        this.repository = repository;
        this.store = store;
    }

    public DocumentResult document(UUID documentId, boolean probe) {
        documents.documentProject(documentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Document " + documentId + " not found"));
        ParsedDocument doc = documents.parsedDocument(documentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Document " + documentId + " has not been parsed yet"));
        return classify(doc, probe)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "MinerU output of document " + documentId + " is no longer stored"));
    }

    public ProjectResult project(UUID projectId, @Nullable Integer sampleSize, boolean probe) {
        documents.projectCustomer(projectId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found"));
        int n = Math.clamp(sampleSize == null ? DEFAULT_SAMPLE : sampleSize, 1, MAX_SAMPLE);
        List<ParsedDocument> parsed = documents.parsedDocuments(projectId, n);
        if (parsed.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "No document of project " + projectId + " has been parsed yet");
        }
        List<DocumentTotals> totals = new ArrayList<>();
        List<List<String>> notes = new ArrayList<>();
        TableClassification.Summary sum = TableClassification.Summary.EMPTY;
        for (ParsedDocument doc : parsed) {
            // One content list in memory at a time; they can be tens of megabytes.
            Optional<DocumentResult> result = classify(doc, probe);
            if (result.isEmpty()) {
                continue; // output removed since parsing; the sample just gets smaller
            }
            TableClassification c = result.get().classification();
            totals.add(new DocumentTotals(doc.documentId(), doc.filename(), doc.runId(), result.get().profile(),
                    c.summary(), c.notes()));
            notes.add(c.notes());
            sum = sum.plus(c.summary());
        }
        return new ProjectResult(projectId, totals, sum, TableClassification.distinct(notes));
    }

    private Optional<DocumentResult> classify(ParsedDocument doc, boolean probe) {
        Optional<ContentList> list = contentLists.load(doc.runPrefix());
        if (list.isEmpty()) {
            return Optional.empty();
        }
        ExtractionProfileResolver.Resolved resolved = resolver.forRun(doc.runId(), list.get());
        StructuredDocument structure = StructureBuilder.build(list.get(), resolved.conventions());
        TableClassification c = TableClassifier.classify(list.get(), structure, repository.imageHints(doc.runId()),
                repository.imagesDescribed(doc.runId()));
        if (probe) {
            c = probe(doc, c);
        }
        String profile = resolved.profile().name() + " v" + resolved.profile().version();
        return Optional.of(new DocumentResult(doc.documentId(), doc.filename(), doc.runId(), profile, c));
    }

    // ---------------------------------------------------------------- probing

    private TableClassification probe(ParsedDocument doc, TableClassification c) {
        List<Part> parts = c.tables().stream().flatMap(t -> t.partsToExtract().stream()).toList();
        if (parts.isEmpty()) {
            return c;
        }
        String mineruPrefix = ObjectKeys.mineruPrefix(doc.runPrefix());
        Map<Integer, PartProbe> results = new HashMap<>();
        Path pdf = null;
        PdfTextLayerProbe textLayer = null;
        String textLayerError = null;
        try {
            Optional<SourceFile> source = repository.source(doc.runId());
            if (source.isPresent() && source.get().isPdf()) {
                pdf = Files.createTempFile("gata-table-probe-", ".pdf");
                store.download(source.get().key(), pdf);
                textLayer = PdfTextLayerProbe.open(pdf);
            } else {
                textLayerError = "source is not a PDF";
            }
        } catch (IOException | ObjectNotFoundException e) {
            LOG.warn("Run {}: source PDF not readable for the text-layer probe: {}", doc.runId(), e.getMessage());
            textLayerError = "source PDF not readable: " + e.getMessage();
        }
        try {
            for (Part p : parts) {
                results.put(p.elementIndex(), probeOne(p, mineruPrefix, textLayer, textLayerError));
            }
        } finally {
            close(textLayer, pdf);
        }
        return c.withProbes(p -> results.get(p.elementIndex()));
    }

    /** Problems with this part alone are reported in the probe's error, so one bad image does not hide the rest. */
    private PartProbe probeOne(Part p, String mineruPrefix, @Nullable PdfTextLayerProbe textLayer,
                               @Nullable String textLayerError) {
        List<String> errors = new ArrayList<>();
        if (textLayerError != null) {
            errors.add(textLayerError);
        }
        PdfTextLayerProbe.Result text = PdfTextLayerProbe.Result.UNKNOWN;
        if (textLayer != null) {
            try {
                text = textLayer.measure(p.pageIdx(), p.bbox());
            } catch (IOException e) {
                errors.add("text layer of page " + p.pageLabel() + " not readable: " + e.getMessage());
            }
        }
        OrientationProbe.Result orientation = new OrientationProbe.Result(PartProbe.Orientation.UNKNOWN, 0, 0);
        String path = p.imagePath();
        if (path == null || path.startsWith("/") || path.contains("..") || path.contains("\\")) {
            errors.add("no usable image path: " + path); // same rule as step 300: never leave the run's prefix
        } else {
            try (InputStream in = store.open(mineruPrefix + path.strip())) {
                BufferedImage image = ImageIO.read(in);
                if (image == null) {
                    errors.add("image format not readable: " + path);
                } else {
                    orientation = OrientationProbe.measure(image);
                }
            } catch (ObjectNotFoundException e) {
                errors.add("image not found: " + path);
            } catch (IOException e) {
                errors.add("image not readable: " + e.getMessage());
            }
        }
        return new PartProbe(text.layer(), text.characters(), orientation.orientation(), orientation.horizontalPairs(),
                orientation.verticalPairs(), errors.isEmpty() ? null : String.join("; ", errors));
    }

    private static void close(@Nullable PdfTextLayerProbe textLayer, @Nullable Path pdf) {
        if (textLayer != null) {
            try {
                textLayer.close();
            } catch (IOException e) {
                LOG.debug("Closing the probe PDF failed", e);
            }
        }
        if (pdf != null) {
            try {
                Files.deleteIfExists(pdf);
            } catch (IOException e) {
                LOG.warn("Temporary file {} not deleted: {}", pdf, e.getMessage());
            }
        }
    }
}
