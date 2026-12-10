package local.kdt.gata.chunking;

import local.kdt.gata.common.util.FileNames;
import local.kdt.gata.embedding.EmbeddingProperties;
import local.kdt.gata.embedding.EmbeddingSpec;
import local.kdt.gata.embedding.token.HuggingFaceTokenCounter;
import local.kdt.gata.extraction.profile.ExtractionProfileResolver;
import local.kdt.gata.extraction.profile.MineruContentLists;
import local.kdt.gata.extraction.structure.StructureBuilder;
import local.kdt.gata.extraction.structure.StructuredDocument;
import local.kdt.gata.ingestion.step.RunContext;
import local.kdt.gata.ingestion.step.StepHandler;
import local.kdt.gata.ingestion.step.StepResult;
import local.kdt.gata.ingestion.worker.RunRepository;
import local.kdt.gata.mineru.content.ContentList;
import local.kdt.gata.mineru.content.ContentListException;
import local.kdt.gata.objectstore.ObjectStoreException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.UncheckedIOException;
import java.util.EnumMap;
import java.util.IntSummaryStatistics;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;

/**
 * Step 30: split the run's document into retrieval chunks and store them in gata_chunks.
 *
 * <p>The structure is built with the run's extraction profile, the one steps 26 and 27 recorded, so
 * chunks and stored tables come from the same structure. Tables come from step 27 and image
 * descriptions from step 25. Chunk sizes come from the profile's chunking rules, capped by the
 * embedding model's input limit, and tokens are counted with the model's own tokenizer.
 *
 * <p>No model is called, so every attempt rebuilds all of the run's chunks. A missing or unreadable
 * content list fails the step (step 20 finished, retrying changes nothing); an object store error
 * is a Retry.
 */
@Component
public class ChunkingStepHandler implements StepHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ChunkingStepHandler.class);

    static final int STEP_ID = 30;

    private final MineruContentLists contentLists;
    private final ExtractionProfileResolver resolver;
    private final RunRepository runs;
    private final ChunkSourceRepository sources;
    private final ChunkRepository chunks;
    private final HuggingFaceTokenCounter tokens;
    private final EmbeddingProperties embedding;

    public ChunkingStepHandler(MineruContentLists contentLists, ExtractionProfileResolver resolver, RunRepository runs,
                               ChunkSourceRepository sources, ChunkRepository chunks, HuggingFaceTokenCounter tokens,
                               EmbeddingProperties embedding) {
        this.contentLists = contentLists;
        this.resolver = resolver;
        this.runs = runs;
        this.sources = sources;
        this.chunks = chunks;
        this.tokens = tokens;
        this.embedding = embedding;
    }

    @Override
    public int stepId() {
        return STEP_ID;
    }

    @Override
    public StepResult execute(RunContext ctx) {
        long start = System.nanoTime();
        ContentList list;
        try {
            Optional<ContentList> loaded = contentLists.load(ctx.runPrefix());
            if (loaded.isEmpty()) {
                return StepResult.fail("MinerU content list not found under " + ctx.runPrefix());
            }
            list = loaded.get();
        } catch (ContentListException e) {
            return StepResult.fail("MinerU content list is not readable: " + e.getMessage());
        } catch (ObjectStoreException | UncheckedIOException e) {
            return StepResult.retry("Reading the MinerU content list failed: " + e.getMessage());
        }

        // Steps 26 and 27 record the profile; a run whose step list leaves both out records it here.
        ExtractionProfileResolver.Resolved resolved = resolver.forRun(ctx.runId(), list);
        if (resolved.source() != ExtractionProfileResolver.Source.RUN
                && !runs.setExtractionProfile(ctx.runId(), ctx.workerId(), resolved.profile().id())) {
            throw new CancellationException("Lease lost");
        }
        StructuredDocument doc = StructureBuilder.build(list, resolved.conventions());
        ChunkSettings settings = ChunkSettings.of(resolved.conventions().profile().chunking(), budget());
        String documentLine = documentLine(doc, ctx.originalFilename());

        List<ChunkDraft> drafts = Chunker.chunk(doc, documentLine, sources.load(ctx.runId()), settings, tokens);
        if (!ctx.leaseHeld().getAsBoolean()) {
            throw new CancellationException("Lease lost");
        }
        int stored = chunks.replace(ctx.runId(), drafts, tokens.sha256(), Chunker.VERSION);

        Map<ChunkKind, Integer> kinds = new EnumMap<>(ChunkKind.class);
        drafts.forEach(d -> kinds.merge(d.kind(), 1, Integer::sum));
        IntSummaryStatistics sizes = drafts.stream().mapToInt(ChunkDraft::tokenCount).summaryStatistics();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("chunks", stored);
        details.put("kinds", kinds);
        details.put("tokensMin", drafts.isEmpty() ? 0 : sizes.getMin());
        details.put("tokensAvg", Math.round(sizes.getAverage()));
        details.put("tokensMax", drafts.isEmpty() ? 0 : sizes.getMax());
        details.put("maxTokens", settings.maxTokens());
        details.put("targetTokens", settings.targetTokens());
        details.put("profile", resolved.profile().name() + " v" + resolved.profile().version());
        details.put("chunker", Chunker.VERSION);
        details.put("durationMs", (System.nanoTime() - start) / 1_000_000);
        LOG.info("Run {}: {} chunks {} (tokens {}-{}, avg {}), profile {}", ctx.runId(), stored, kinds,
                details.get("tokensMin"), details.get("tokensMax"), details.get("tokensAvg"), details.get("profile"));
        return StepResult.done(details);
    }

    /**
     * Tokens a chunk's embedded text may have with the configured model: its input limit, less the
     * special tokens it adds and the document template's own text. The same arithmetic as
     * EmbeddingSpace.budget, from configuration, because step 70 embeds with the configured model.
     */
    int budget() {
        String templateText = embedding.documentTemplate().replace(EmbeddingSpec.TEXT, "");
        return embedding.maxInputTokens() - embedding.specialTokens() - tokens.count(templateText);
    }

    /**
     * "SG818-SZ-MMM-030 Platform Maintenance Manual": the id printed on most pages and the title,
     * either alone when the other is missing or already contains it, else the file name.
     */
    static String documentLine(StructuredDocument doc, String originalFilename) {
        String id = doc.documentId() == null ? "" : doc.documentId().strip();
        String title = doc.title() == null ? "" : doc.title().strip();
        if (id.isEmpty() && title.isEmpty()) {
            return FileNames.stem(originalFilename);
        }
        if (id.isEmpty() || title.contains(id)) {
            return title;
        }
        if (title.isEmpty()) {
            return id;
        }
        return id + " " + title;
    }
}
