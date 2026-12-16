package net.peaxy.gata.intake.llm;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.common.util.ContentTypeUtil;
import net.peaxy.gata.intake.common.util.FileNames;
import net.peaxy.gata.intake.common.util.PdfUtil;
import net.peaxy.gata.intake.embedding.EmbeddingService;
import net.peaxy.gata.intake.security.access.PlatformOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Development endpoints for seeing what the model servers return for a prompt, an image, a PDF, or
 * text to embed. Only created when gata.llm.test-endpoints=true, so they never exist in production.
 * Platform keys only.
 *
 * <p>Each endpoint calls the same {@link LlmService} and {@link EmbeddingService} methods the
 * pipeline uses, so what you see here is what ingestion gets.
 */
@RestController
@RequestMapping("/api/v1/llm-test")
@ConditionalOnBooleanProperty("gata.llm.test-endpoints")
public class LlmTestController {

    private static final Logger LOG = LoggerFactory.getLogger(LlmTestController.class);

    static final String DEFAULT_CHAT_PROMPT = "Reply with one short sentence that names the model you are.";
    static final String DEFAULT_IMAGE_PROMPT = "Describe this image. Transcribe any text, labels, tables, and numbers.";
    static final String DEFAULT_PAGE_PROMPT =
            "This is one page of a technical document. Transcribe its text, tables, numbers, and dates, "
                    + "then list the key findings.";
    /** Vision calls take seconds per page, so a request covers a few pages unless asked for more. */
    static final int MAX_PAGES_LIMIT = 50;

    record ChatRequest(String systemPrompt, String userMessage) {
    }

    record TextResult(String result, long durationMs) {
    }

    record ImageResult(String filename, String contentType, int bytes, String result, long durationMs) {
    }

    /** Either {@code result} or {@code error} is set, so one bad page does not hide the others. */
    record PageResult(int page, int imageBytes, String result, String error, long durationMs) {
    }

    record PdfResult(String filename, int pageCount, int firstPage, List<PageResult> pages, long durationMs) {
    }

    /** The first few values of each vector, enough to see that they differ and are not all zero. */
    record EmbedResult(String model, int dimension, List<VectorSummary> vectors, long durationMs) {
    }

    record VectorSummary(String text, int length, double norm, float[] head) {
    }

    record EmbedRequest(List<String> texts, boolean query, String instruction) {
    }

    private final LlmService llm;
    private final EmbeddingService embeddings;

    public LlmTestController(LlmService llm, EmbeddingService embeddings) {
        this.llm = llm;
        this.embeddings = embeddings;
    }

    @PlatformOnly
    @PostMapping("/chat")
    public TextResult chat(@RequestBody ChatRequest request) {
        long start = System.nanoTime();
        String user = request.userMessage() == null || request.userMessage().isBlank()
                ? DEFAULT_CHAT_PROMPT : request.userMessage();
        return new TextResult(llm.chat(request.systemPrompt(), user), elapsedMs(start));
    }

    @PlatformOnly
    @PostMapping(value = "/describe-image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ImageResult describeImage(@RequestPart("file") MultipartFile file,
                                     @RequestParam(defaultValue = "") String systemPrompt,
                                     @RequestParam(defaultValue = DEFAULT_IMAGE_PROMPT) String userPrompt)
            throws IOException {
        long start = System.nanoTime();
        byte[] bytes = file.getBytes();
        String contentType = imageContentType(file);
        String result = llm.describeImage(systemPrompt, userPrompt, bytes, contentType);
        return new ImageResult(file.getOriginalFilename(), contentType, bytes.length, result, elapsedMs(start));
    }

    /**
     * Renders the PDF's pages to PNG and sends each to the vision model separately, which is how a
     * page-image approach to ingestion would see the document.
     */
    @PlatformOnly
    @PostMapping(value = "/analyze-pdf", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public PdfResult analyzePdf(@RequestPart("file") MultipartFile file,
                                @RequestParam(defaultValue = "") String systemPrompt,
                                @RequestParam(defaultValue = DEFAULT_PAGE_PROMPT) String userPrompt,
                                @RequestParam(defaultValue = "1") int firstPage,
                                @RequestParam(defaultValue = "5") int maxPages,
                                @RequestParam(defaultValue = "150") float dpi,
                                @RequestParam(defaultValue = "false") boolean grayscale) throws IOException {
        if (!"pdf".equals(FileNames.extension(file.getOriginalFilename()))
                && !"application/pdf".equals(file.getContentType())) {
            throw new IllegalArgumentException("Not a PDF: " + file.getOriginalFilename());
        }
        if (maxPages < 1 || maxPages > MAX_PAGES_LIMIT) {
            throw new IllegalArgumentException("maxPages must be 1.." + MAX_PAGES_LIMIT);
        }
        if (dpi < 72 || dpi > 300) {
            throw new IllegalArgumentException("dpi must be 72..300");
        }
        long start = System.nanoTime();
        // PDFBox needs random access, so the upload goes to a temp file first.
        Path pdf = Files.createTempFile("gata-llm-test-", ".pdf");
        try {
            file.transferTo(pdf);
            List<PageResult> pages = new ArrayList<>();
            int pageCount = PdfUtil.renderPages(pdf, firstPage, maxPages, dpi, grayscale,
                    page -> pages.add(describePage(page, systemPrompt, userPrompt)));
            LOG.info("analyze-pdf {}: {} of {} pages in {} ms",
                    file.getOriginalFilename(), pages.size(), pageCount, elapsedMs(start));
            return new PdfResult(file.getOriginalFilename(), pageCount, firstPage, pages, elapsedMs(start));
        } finally {
            Files.deleteIfExists(pdf);
        }
    }

    @PlatformOnly
    @PostMapping("/embed")
    public EmbedResult embed(@RequestBody EmbedRequest request) {
        if (request.texts() == null || request.texts().isEmpty()) {
            throw new IllegalArgumentException("texts is empty");
        }
        long start = System.nanoTime();
        List<float[]> vectors = request.query()
                ? embeddings.embedQueries(embeddings.querySpec(request.instruction()), request.texts())
                : embeddings.embedDocuments(request.texts());
        List<VectorSummary> summaries = new ArrayList<>();
        for (int i = 0; i < vectors.size(); i++) {
            float[] v = vectors.get(i);
            double sum = 0;
            for (float x : v) {
                sum += (double) x * x;
            }
            summaries.add(new VectorSummary(request.texts().get(i), v.length, Math.sqrt(sum),
                    Arrays.copyOf(v, Math.min(8, v.length))));
        }
        return new EmbedResult(embeddings.model(), embeddings.dimension(), summaries, elapsedMs(start));
    }

    @PlatformOnly
    @GetMapping("/health")
    public String health() {
        return "LLM test endpoints enabled: POST /chat, /describe-image, /analyze-pdf, /embed";
    }

    @ExceptionHandler(LlmException.Unavailable.class)
    ProblemDetail unavailable(LlmException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }

    @ExceptionHandler(LlmException.Rejected.class)
    ProblemDetail rejected(LlmException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, e.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    /**
     * A rejected page is recorded and the next page is tried. An unavailable server is not: every
     * remaining page would wait through the same retries, so the request fails with 503 at once.
     */
    private PageResult describePage(PdfUtil.PageImage page, String systemPrompt, String userPrompt) {
        long start = System.nanoTime();
        try {
            String result = llm.describeImage(systemPrompt, userPrompt, page.png(), "image/png");
            return new PageResult(page.pageNumber(), page.png().length, result, null, elapsedMs(start));
        } catch (LlmException.Rejected | IllegalArgumentException e) {
            LOG.warn("analyze-pdf page {} failed: {}", page.pageNumber(), e.getMessage());
            return new PageResult(page.pageNumber(), page.png().length, null, e.getMessage(), elapsedMs(start));
        }
    }

    /** Browsers and curl often send application/octet-stream, so fall back to the file extension. */
    private static String imageContentType(MultipartFile file) {
        String type = file.getContentType();
        return ContentTypeUtil.isImage(type) ? type : ContentTypeUtil.fromFilename(file.getOriginalFilename());
    }

    private static long elapsedMs(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
