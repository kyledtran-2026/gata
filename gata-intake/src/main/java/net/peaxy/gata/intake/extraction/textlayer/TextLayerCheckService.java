package net.peaxy.gata.intake.extraction.textlayer;

import net.peaxy.gata.intake.extraction.profile.ContentLists;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.ParsedDocument;
import net.peaxy.gata.intake.extraction.table.TableClassificationRepository;
import net.peaxy.gata.intake.extraction.table.TableClassificationRepository.SourceFile;
import net.peaxy.gata.intake.extraction.textlayer.TextSourceComparison.Verdict;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.objectstore.ObjectNotFoundException;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Compares MinerU's text of each block with PDFBox's reading of the source PDF inside the same box,
 * for a person to judge the text layer as a source before or after step {@code reread_text} (205).
 *
 * <p>Read-only: it reads the document's latest parsed run and its source file, and stores nothing.
 * Like table classification's probe, it downloads the source PDF once per request. MinerU's text is
 * read as MinerU delivered it ({@link ContentLists#loadOriginal}), so the check shows the same
 * comparison whether or not step 205 has run. Blocks are read and decided by {@link BlockReadings},
 * the code the step uses, so {@code replace} is exactly what the step does.
 */
@Service
public class TextLayerCheckService {

    private static final Logger LOG = LoggerFactory.getLogger(TextLayerCheckService.class);

    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 500;

    /**
     * @param blocks       blocks compared
     * @param settled      blocks whose text step reread_text (205) replaces with PDFBox's
     * @param mineruSpaced blocks letter-spaced in MinerU's text
     * @param pdfboxSpaced blocks letter-spaced in PDFBox's text
     * @param withFormulas blocks not compared because MinerU read an inline formula
     * @param withoutBox   blocks not compared because MinerU gave no box
     */
    public record Summary(int blocks, Map<Verdict, Integer> verdicts, int settled, int mineruSpaced,
                          int pdfboxSpaced, int withFormulas, int withoutBox) {
    }

    /**
     * One block.
     *
     * @param page    1-based, as a PDF viewer counts
     * @param replace step reread_text (205) puts PDFBox's text in place of MinerU's
     */
    public record BlockCheck(int elementIndex, int page, String kind, Verdict verdict, String mineru,
                             String pdfbox, boolean mineruSpaced, boolean pdfboxSpaced, boolean replace) {
    }

    /**
     * @param fromPage  first page checked, 1-based
     * @param toPage    last page checked, 1-based
     * @param truncated more blocks matched than {@code limit}; the summary still counts all of them
     */
    public record TextLayerCheck(UUID documentId, String filename, UUID runId, int pageCount, int fromPage,
                                 int toPage, Summary summary, List<BlockCheck> blocks, boolean truncated) {
    }

    private final ExtractionProfileRepository documents;
    private final TableClassificationRepository sources;
    private final ContentLists contentLists;
    private final ObjectStoreService store;

    public TextLayerCheckService(ExtractionProfileRepository documents, TableClassificationRepository sources,
                                 ContentLists contentLists, ObjectStoreService store) {
        this.documents = documents;
        this.sources = sources;
        this.contentLists = contentLists;
        this.store = store;
    }

    public TextLayerCheck check(UUID documentId, @Nullable Integer fromPage, @Nullable Integer toPage,
                                @Nullable String verdict, @Nullable Integer limit) {
        Verdict filter = parseVerdict(verdict);
        int max = limit == null ? DEFAULT_LIMIT : limit;
        if (max < 1 || max > MAX_LIMIT) {
            throw badRequest("limit must be between 1 and " + MAX_LIMIT);
        }
        if (fromPage != null && fromPage < 1 || toPage != null && toPage < 1) {
            throw badRequest("fromPage and toPage are 1-based page numbers, as a PDF viewer counts them");
        }
        if (fromPage != null && toPage != null && toPage < fromPage) {
            throw badRequest("toPage must not be before fromPage");
        }
        documents.documentProject(documentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Document " + documentId + " not found"));
        ParsedDocument doc = documents.parsedDocument(documentId)
                .orElseThrow(() -> conflict("Document " + documentId + " has not been parsed yet"));
        SourceFile source = sources.source(doc.runId()).filter(SourceFile::isPdf)
                .orElseThrow(() -> conflict("Document " + documentId + " is not a PDF; only a PDF has a text layer"));
        ContentList list = contentLists.loadOriginal(doc.runPrefix())
                .filter(l -> !l.authored())
                .orElseThrow(() -> conflict("MinerU output of document " + documentId + " is no longer stored"));

        Path pdf = null;
        try {
            pdf = Files.createTempFile("gata-text-layer-", ".pdf");
            store.download(source.key(), pdf);
            try (TextLayerReader reader = TextLayerReader.open(pdf)) {
                int first = fromPage == null ? 1 : fromPage;
                int last = Math.min(toPage == null ? reader.pageCount() : toPage, reader.pageCount());
                return compare(doc, list, reader, first, last, filter, max);
            }
        } catch (IOException | ObjectNotFoundException e) {
            LOG.warn("Document {}: source PDF not readable for the text-layer check: {}", documentId, e.getMessage());
            throw conflict("The source PDF of document " + documentId + " could not be read: " + e.getMessage());
        } finally {
            deleteQuietly(pdf);
        }
    }

    private TextLayerCheck compare(ParsedDocument doc, ContentList list, TextLayerReader reader, int first, int last,
                                   @Nullable Verdict filter, int max) throws IOException {
        List<BlockCheck> shown = new ArrayList<>();
        boolean[] truncated = {false};
        BlockReadings.Counts counts = BlockReadings.read(list, reader, first - 1, last - 1, () -> true, r -> {
            if (filter != null && filter != r.verdict()) {
                return;
            }
            if (shown.size() < max) {
                shown.add(new BlockCheck(r.elementIndex(), r.pageIdx() + 1, r.candidate().kind(), r.verdict(),
                        r.candidate().text(), r.second(), r.mineruSpaced(), r.secondSpaced(), r.replace()));
            } else {
                truncated[0] = true;
            }
        });
        Summary summary = new Summary(counts.blocks(), counts.verdicts(), counts.replaced(), counts.mineruSpaced(),
                counts.secondSpaced(), counts.withFormulas(), counts.withoutBox());
        LOG.info("Text-layer check of document {} pages {}-{}: {}", doc.documentId(), first, last, summary);
        return new TextLayerCheck(doc.documentId(), doc.filename(), doc.runId(), reader.pageCount(), first, last,
                summary, List.copyOf(shown), truncated[0]);
    }

    private static @Nullable Verdict parseVerdict(@Nullable String verdict) {
        if (verdict == null || verdict.isBlank()) {
            return null;
        }
        try {
            return Verdict.parse(verdict);
        } catch (IllegalArgumentException e) {
            throw badRequest(e.getMessage());
        }
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    private static ResponseStatusException conflict(String reason) {
        return new ResponseStatusException(HttpStatus.CONFLICT, reason);
    }

    private static void deleteQuietly(@Nullable Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            LOG.warn("Temporary file {} not deleted: {}", file, e.getMessage());
        }
    }
}
