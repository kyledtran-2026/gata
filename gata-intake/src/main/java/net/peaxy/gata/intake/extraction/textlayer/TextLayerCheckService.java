package net.peaxy.gata.intake.extraction.textlayer;

import net.peaxy.gata.intake.extraction.profile.ContentLists;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.ParsedDocument;
import net.peaxy.gata.intake.extraction.table.TableClassificationRepository;
import net.peaxy.gata.intake.extraction.table.TableClassificationRepository.SourceFile;
import net.peaxy.gata.intake.extraction.textlayer.TextSourceComparison.Verdict;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.RichText;
import net.peaxy.gata.intake.mineru.content.Span;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Compares MinerU's text of each block with PDFBox's reading of the source PDF inside the same box,
 * for a person to judge whether the text layer is a better source before any step uses it.
 *
 * <p>Read-only: it reads the document's latest parsed run and its source file, and stores nothing.
 * Like table classification's probe, it downloads the source PDF once per request.
 *
 * <p>Blocks read: paragraphs, titles, index entries, and page furniture (headers, footers, page
 * numbers). A list has one box for several items, and tables, images, equations and code have their
 * own readers, so they are not read here. A block with an inline formula is counted, not compared:
 * MinerU wrote the formula as LaTeX, which no text layer holds.
 */
@Service
public class TextLayerCheckService {

    private static final Logger LOG = LoggerFactory.getLogger(TextLayerCheckService.class);

    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 500;

    /**
     * @param blocks           blocks compared
     * @param settled          SAME or SPACING with PDFBox's text not letter-spaced: what a re-read would take
     * @param mineruSpaced     blocks letter-spaced in MinerU's text
     * @param pdfboxSpaced     blocks letter-spaced in PDFBox's text
     * @param withFormulas     blocks not compared because MinerU read an inline formula
     * @param withoutBox       blocks not compared because MinerU gave no box
     */
    public record Summary(int blocks, Map<Verdict, Integer> verdicts, int settled, int mineruSpaced,
                          int pdfboxSpaced, int withFormulas, int withoutBox) {
    }

    /**
     * One block.
     *
     * @param page 1-based, as a PDF viewer counts
     */
    public record BlockCheck(int elementIndex, int page, String kind, Verdict verdict, String mineru,
                             String pdfbox, boolean mineruSpaced, boolean pdfboxSpaced) {
    }

    /**
     * @param fromPage  first page checked, 1-based
     * @param toPage    last page checked, 1-based
     * @param truncated more blocks matched than {@code limit}; the summary still counts all of them
     */
    public record TextLayerCheck(UUID documentId, String filename, UUID runId, int pageCount, int fromPage,
                                 int toPage, Summary summary, List<BlockCheck> blocks, boolean truncated) {
    }

    /** A block worth reading, with MinerU's text. */
    record Candidate(ElementRef ref, String kind, String text, boolean formula) {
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
        ContentList list = contentLists.load(doc.runPrefix())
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
        Map<Verdict, Integer> verdicts = new LinkedHashMap<>();
        for (Verdict v : Verdict.values()) {
            verdicts.put(v, 0);
        }
        int blocks = 0;
        int settled = 0;
        int mineruSpaced = 0;
        int pdfboxSpaced = 0;
        int formulas = 0;
        int withoutBox = 0;
        List<BlockCheck> shown = new ArrayList<>();
        boolean truncated = false;

        for (ContentList.Page page : list.pages()) {
            if (page.pageIdx() + 1 < first || page.pageIdx() + 1 > last) {
                continue;
            }
            Map<Integer, Candidate> candidates = new LinkedHashMap<>();
            for (Block block : page.blocks()) {
                Optional<Candidate> c = candidate(block);
                if (c.isEmpty()) {
                    continue;
                }
                if (c.get().formula()) {
                    formulas++;
                } else if (c.get().ref().bbox().equals(BBox.NONE)) {
                    withoutBox++;
                } else {
                    candidates.put(c.get().ref().elementIndex(), c.get());
                }
            }
            Map<Integer, String> read = reader.read(page.pageIdx(), candidates.values().stream()
                    .collect(Collectors.toMap(c -> c.ref().elementIndex(), c -> c.ref().bbox(), (a, b) -> a, LinkedHashMap::new)));
            for (Candidate c : candidates.values()) {
                String pdfbox = read.getOrDefault(c.ref().elementIndex(), "");
                Verdict verdict = TextSourceComparison.compare(c.text(), pdfbox);
                boolean before = TextSourceComparison.letterSpaced(c.text());
                boolean after = TextSourceComparison.letterSpaced(pdfbox);
                blocks++;
                verdicts.merge(verdict, 1, Integer::sum);
                mineruSpaced += before ? 1 : 0;
                pdfboxSpaced += after ? 1 : 0;
                if ((verdict == Verdict.SAME || verdict == Verdict.SPACING) && !after) {
                    settled++;
                }
                if (filter == null || filter == verdict) {
                    if (shown.size() < max) {
                        shown.add(new BlockCheck(c.ref().elementIndex(), page.pageIdx() + 1, c.kind(), verdict, c.text(),
                                pdfbox, before, after));
                    } else {
                        truncated = true;
                    }
                }
            }
        }
        Summary summary = new Summary(blocks, verdicts, settled, mineruSpaced, pdfboxSpaced, formulas, withoutBox);
        LOG.info("Text-layer check of document {} pages {}-{}: {}", doc.documentId(), first, last, summary);
        return new TextLayerCheck(doc.documentId(), doc.filename(), doc.runId(), reader.pageCount(), first, last,
                summary, List.copyOf(shown), truncated);
    }

    /** The blocks this check reads, with their kind as MinerU names it; others are left out. */
    static Optional<Candidate> candidate(Block block) {
        return switch (block) {
            case Block.Paragraph p -> of(p.ref(), "paragraph", List.of(p.text()));
            case Block.Title t -> of(t.ref(), "title", List.of(t.text()));
            case Block.IndexBlock i -> of(i.ref(), "index", i.entries());
            case Block.PageFurniture f -> of(f.ref(), f.kind().name().toLowerCase(Locale.ROOT), List.of(f.text()));
            case Block.ListBlock l -> Optional.empty();
            case Block.Table t -> Optional.empty();
            case Block.Image i -> Optional.empty();
            case Block.Chart c -> Optional.empty();
            case Block.Equation e -> Optional.empty();
            case Block.Code c -> Optional.empty();
            case Block.Seal s -> Optional.empty();
            case Block.Unknown u -> Optional.empty();
        };
    }

    private static Optional<Candidate> of(ElementRef ref, String kind, List<RichText> texts) {
        boolean formula = texts.stream().flatMap(t -> t.spans().stream()).anyMatch(s -> s instanceof Span.InlineMath);
        String text = texts.stream().map(RichText::plain).filter(s -> !s.isBlank()).collect(Collectors.joining(" "));
        return text.isBlank() ? Optional.empty() : Optional.of(new Candidate(ref, kind, text, formula));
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
