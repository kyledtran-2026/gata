package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.common.util.FileNames;
import net.peaxy.gata.intake.common.util.StringCleaner;
import net.peaxy.gata.intake.embedding.EmbeddingProperties;
import net.peaxy.gata.intake.embedding.EmbeddingSpec;
import net.peaxy.gata.intake.embedding.token.HuggingFaceTokenCounter;
import net.peaxy.gata.intake.extraction.profile.ContentLists;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileResolver;
import net.peaxy.gata.intake.extraction.structure.Diagnostic;
import net.peaxy.gata.intake.extraction.structure.SplitWord;
import net.peaxy.gata.intake.extraction.structure.StructureBuilder;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.ingestion.step.RunContext;
import net.peaxy.gata.intake.ingestion.step.StepHandler;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import net.peaxy.gata.intake.ingestion.worker.RunRepository;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ContentListException;
import net.peaxy.gata.intake.objectstore.ObjectStoreException;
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
 * chunks and stored tables come from the same structure. Building it also:
 * <ul>
 * <li>rejoins words broken by a hyphen at a line end ({@code TextRepair}), with the project's
 *     split-word decisions ahead of the vocabulary rules; the forms found and what was done with
 *     each are stored in gata_run_split_words for review;</li>
 * <li>names chapters and appendices whose heading is only a label ({@code SectionNamer}); the
 *     names are listed in the step's details.</li>
 * </ul>
 * The section tree is stored in gata_sections ({@link SectionRows}), the references in each chunk's
 * text (sections, tables, figures, other volumes) in gata_chunk_references ({@link ReferenceFinder}),
 * and the document's printed id on the run, so other documents' references to it resolve.
 * Tables come from step 27 and image descriptions from step 25. Chunk sizes come from the
 * profile's chunking rules, capped by the embedding model's input limit, and tokens are counted
 * with the model's own tokenizer.
 *
 * <p>No model is called, so every attempt rebuilds all of the run's chunks. A missing or unreadable
 * content list fails the step (step 20 or 21 finished, retrying changes nothing); an object store
 * error is a Retry.
 */
@Component
public class ChunkingStepHandler implements StepHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ChunkingStepHandler.class);

    static final int STEP_ID = 30;

    private final ContentLists contentLists;
    private final ExtractionProfileResolver resolver;
    private final RunRepository runs;
    private final ChunkSourceRepository sources;
    private final ChunkRepository chunks;
    private final SplitWordRepository splitWords;
    private final SplitWordDecisionRepository splitWordDecisions;
    private final ChunkReferenceRepository references;
    private final SectionRepository sections;
    private final HuggingFaceTokenCounter tokens;
    private final EmbeddingProperties embedding;

    public ChunkingStepHandler(ContentLists contentLists, ExtractionProfileResolver resolver, RunRepository runs,
                               ChunkSourceRepository sources, ChunkRepository chunks, SplitWordRepository splitWords,
                               SplitWordDecisionRepository splitWordDecisions, ChunkReferenceRepository references,
                               SectionRepository sections, HuggingFaceTokenCounter tokens, EmbeddingProperties embedding) {
        this.contentLists = contentLists;
        this.resolver = resolver;
        this.runs = runs;
        this.sources = sources;
        this.chunks = chunks;
        this.splitWords = splitWords;
        this.splitWordDecisions = splitWordDecisions;
        this.references = references;
        this.sections = sections;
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
                return StepResult.fail("Content list not found under " + ctx.runPrefix());
            }
            list = loaded.get();
        } catch (ContentListException e) {
            return StepResult.fail("Content list is not readable: " + e.getMessage());
        } catch (ObjectStoreException | UncheckedIOException e) {
            return StepResult.retry("Reading the content list failed: " + e.getMessage());
        }

        // Steps 26 and 27 record the profile; a run whose step list leaves both out records it here.
        ExtractionProfileResolver.Resolved resolved = resolver.forRun(ctx.runId(), list);
        if (resolved.source() != ExtractionProfileResolver.Source.RUN
                && !runs.setExtractionProfile(ctx.runId(), ctx.workerId(), resolved.profile().id())) {
            throw new CancellationException("Lease lost");
        }
        StructuredDocument doc = StructureBuilder.build(list, resolved.conventions(),
                splitWordDecisions.forDocument(ctx.documentId()));
        ChunkSettings settings = ChunkSettings.of(resolved.conventions().profile().chunking(), budget());
        String documentLine = documentLine(doc, ctx.originalFilename());

        List<ChunkDraft> drafts = Chunker.chunk(doc, documentLine, sources.load(ctx.runId()), settings, tokens);
        if (!ctx.leaseHeld().getAsBoolean()) {
            throw new CancellationException("Lease lost");
        }
        int stored = chunks.replace(ctx.runId(), drafts, tokens.sha256(), Chunker.VERSION);
        int sectionCount = sections.replace(ctx.runId(), SectionRows.of(doc, drafts));
        splitWords.replace(ctx.runId(), doc.splitWords());
        // Replacing the chunks deleted their references; the new ones join the new chunks by ordinal.
        Map<Integer, List<ReferenceFinder.Reference>> refs = findReferences(doc, drafts);
        references.insert(ctx.runId(), refs);
        references.setPrintedDocumentId(ctx.runId(), doc.documentId());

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
        details.put("splitWords", splitWordSummary(doc.splitWords()));
        details.put("sections", sectionCount);
        details.put("references", referenceSummary(refs));
        details.put("sectionsNamed", doc.diagnostics().stream()
                .filter(d -> d.code() == Diagnostic.Code.SECTION_NAMED).map(Diagnostic::message).toList());
        // The settings the text was cleaned with: chunk text depends on them, and the chunker version does not say.
        details.put("textNormalization", StringCleaner.normalization());
        details.put("profile", resolved.profile().name() + " v" + resolved.profile().version());
        details.put("chunker", Chunker.VERSION);
        details.put("durationMs", (System.nanoTime() - start) / 1_000_000);
        LOG.info("Run {}: {} chunks {} (tokens {}-{}, avg {}), split words {}, profile {}", ctx.runId(), stored, kinds,
                details.get("tokensMin"), details.get("tokensMax"), details.get("tokensAvg"), details.get("splitWords"),
                details.get("profile"));
        return StepResult.done(details);
    }

    /** Each chunk's references, by ordinal; chunks without any are left out. */
    static Map<Integer, List<ReferenceFinder.Reference>> findReferences(StructuredDocument doc, List<ChunkDraft> drafts) {
        ReferenceFinder finder = ReferenceFinder.of(doc);
        Map<Integer, List<ReferenceFinder.Reference>> out = new LinkedHashMap<>();
        for (ChunkDraft d : drafts) {
            List<ReferenceFinder.Reference> found = finder.find(d.text(), d.sectionNo());
            if (!found.isEmpty()) {
                out.put(d.ordinal(), found);
            }
        }
        return out;
    }

    /** Per kind: references found and how many resolve within the document (documents resolve at read time). */
    static Map<String, Object> referenceSummary(Map<Integer, List<ReferenceFinder.Reference>> refs) {
        Map<String, Object> summary = new LinkedHashMap<>();
        for (ReferenceFinder.Kind kind : ReferenceFinder.Kind.values()) {
            List<ReferenceFinder.Reference> of = refs.values().stream().flatMap(List::stream)
                    .filter(r -> r.kind() == kind).toList();
            summary.put(kind.name().toLowerCase(), kind == ReferenceFinder.Kind.DOCUMENT ? of.size()
                    : Map.of("found", of.size(), "resolved", of.stream().filter(r -> r.targetSectionNo() != null).count()));
        }
        return summary;
    }

    /** Forms per decision, and how many occurrences were joined: "joined 412 of 37 forms". */
    static Map<String, Object> splitWordSummary(List<SplitWord> words) {
        Map<String, Object> summary = new LinkedHashMap<>();
        for (SplitWord.Decision d : SplitWord.Decision.values()) {
            summary.put(d.name().toLowerCase(), words.stream().filter(w -> w.decision() == d).count());
        }
        summary.put("joinedOccurrences", words.stream().filter(w -> w.decision() == SplitWord.Decision.JOIN)
                .mapToInt(SplitWord::occurrences).sum());
        return summary;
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
