package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.core.release.ChunkKind;
import net.peaxy.gata.intake.common.util.ContentTypeUtil;
import net.peaxy.gata.intake.common.util.StringCleaner;
import net.peaxy.gata.intake.embedding.EmbeddingProperties;
import net.peaxy.gata.core.embedding.EmbeddingSpec;
import net.peaxy.gata.intake.embedding.token.HuggingFaceTokenCounter;
import net.peaxy.gata.intake.extraction.language.LanguageFilterSource;
import net.peaxy.gata.intake.extraction.language.ProjectLanguage;
import net.peaxy.gata.intake.extraction.profile.ContentLists;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileResolver;
import net.peaxy.gata.intake.extraction.profile.OutlineAgreement;
import net.peaxy.gata.intake.extraction.profile.ProfileScore;
import net.peaxy.gata.intake.extraction.structure.AcronymHarvester;
import net.peaxy.gata.intake.extraction.structure.Diagnostic;
import net.peaxy.gata.intake.extraction.structure.GarbleReport;
import net.peaxy.gata.intake.extraction.structure.LetterSpacingRepair;
import net.peaxy.gata.intake.extraction.structure.SplitWord;
import net.peaxy.gata.intake.extraction.structure.StructureBuilder;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.ingestion.settings.DocumentSubjectRepository;
import net.peaxy.gata.intake.ingestion.step.RunContext;
import net.peaxy.gata.intake.ingestion.step.StepHandler;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import net.peaxy.gata.intake.ingestion.worker.RunRepository;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ContentListException;
import net.peaxy.gata.intake.objectstore.ObjectStoreException;
import org.jspecify.annotations.Nullable;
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
import net.peaxy.gata.intake.ingestion.step.Step;

/**
 * Step 400: split the run's document into retrieval chunks and store them in gata_chunks.
 *
 * <p>The structure is built with the run's extraction profile, the one steps 310 and 320 recorded, so
 * chunks and stored tables come from the same structure. Building it also:
 * <ul>
 * <li>leaves out what is in another language than the run's ({@link LanguageFilterSource}); what was
 *     left out is listed in the step's details. A document with nothing in the run's language fails
 *     the step: it is in the wrong project;</li>
 * <li>removes the spaces a PDF's text layer put inside words ({@code LetterSpacingRepair}), with the
 *     spelling dictionary and the project's words; the clauses repaired, found ambiguous or left
 *     unresolved are stored in gata_run_spaced_clauses for review;</li>
 * <li>rejoins words broken by a hyphen at a line end ({@code TextRepair}), with the project's
 *     split-word decisions ahead of the vocabulary rules; the forms found and what was done with
 *     each are stored in gata_run_split_words for review;</li>
 * <li>names chapters and appendices whose heading is only a label ({@code SectionNamer}); the
 *     names are listed in the step's details.</li>
 * </ul>
 * From the built structure the step also harvests the acronyms the document defines
 * ({@link AcronymHarvester}, gata_run_terms) and reports text that still reads as garble after every
 * repair, with the dictionary's suggestions ({@link GarbleReporter}, gata_run_garbled_words). Both are
 * reports: neither changes chunk text.
 * The section tree is stored in gata_sections ({@link SectionRows}), the references in each chunk's
 * text (sections, tables, figures, other volumes) in gata_chunk_references ({@link ReferenceFinder}),
 * and the document's printed id on the run, so other documents' references to it resolve.
 * Tables come from step 320 and image descriptions from step 300. Chunk sizes come from the
 * profile's chunking rules, capped by the embedding model's input limit, and tokens are counted
 * with the model's own tokenizer. Every chunk's header starts with what the document is about
 * ({@link DocumentLine}); the line is in the step's details.
 *
 * <p><b>Fit.</b> The structure chunked is measured as recommendations and learning sessions measure
 * a profile ({@link ProfileScore}, {@link OutlineAgreement}), and the measures are recorded on the
 * run, so a project's fit is reported from its runs and a drop in fit can suggest a learning
 * session (claude/extraction-learning-plan.md, stage 9). Recording is best effort: the fit is a
 * report, not a result of the step, and a lost lease is caught by the check that follows it.
 *
 * <p>An uploaded image (png, jpg) has no MinerU output: its step 300 description becomes its chunk
 * ({@link #uploadedImage}). It has no structure, so no fit is recorded.
 *
 * <p>No model is called, so every attempt rebuilds all of the run's chunks. A missing or unreadable
 * content list fails the step (step 200 or 210 finished, retrying changes nothing); an object store
 * error is a Retry.
 */
@Component
public class ChunkingStepHandler implements StepHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ChunkingStepHandler.class);

    static final Step STEP = Step.CHUNK;

    private final ContentLists contentLists;
    private final ExtractionProfileResolver resolver;
    private final RunRepository runs;
    private final ChunkSourceRepository sources;
    private final ChunkRepository chunks;
    private final SplitWordRepository splitWords;
    private final SpacedClauseRepository spacedClauses;
    private final TextRepairInputSource repairInputs;
    private final LanguageFilterSource languageFilters;
    private final RunTermRepository runTerms;
    private final ChunkReferenceRepository references;
    private final SectionRepository sections;
    private final DocumentSubjectRepository subjects;
    private final HuggingFaceTokenCounter tokens;
    private final EmbeddingProperties embedding;
    private final GarbleReporter garbleReporter;
    private final GarbledWordRepository garbledWords;

    public ChunkingStepHandler(ContentLists contentLists, ExtractionProfileResolver resolver, RunRepository runs,
                               ChunkSourceRepository sources, ChunkRepository chunks, SplitWordRepository splitWords,
                               SpacedClauseRepository spacedClauses, TextRepairInputSource repairInputs,
                               LanguageFilterSource languageFilters, RunTermRepository runTerms,
                               GarbleReporter garbleReporter,
                               GarbledWordRepository garbledWords,
                               ChunkReferenceRepository references, SectionRepository sections,
                               DocumentSubjectRepository subjects,
                               HuggingFaceTokenCounter tokens, EmbeddingProperties embedding) {
        this.contentLists = contentLists;
        this.resolver = resolver;
        this.runs = runs;
        this.sources = sources;
        this.chunks = chunks;
        this.splitWords = splitWords;
        this.spacedClauses = spacedClauses;
        this.repairInputs = repairInputs;
        this.languageFilters = languageFilters;
        this.runTerms = runTerms;
        this.references = references;
        this.sections = sections;
        this.subjects = subjects;
        this.tokens = tokens;
        this.embedding = embedding;
        this.garbleReporter = garbleReporter;
        this.garbledWords = garbledWords;
    }

    @Override
    public Step step() {
        return STEP;
    }

    @Override
    public StepResult execute(RunContext ctx) {
        long start = System.nanoTime();
        // Decided by the upload's type, as step 300 decides it, so both steps agree on what the run is.
        if (ContentTypeUtil.isImage(ctx.sourceContentType())) {
            return uploadedImage(ctx, start);
        }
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

        // Steps 310 and 320 record the profile; a run whose step list leaves both out records it here.
        ExtractionProfileResolver.Resolved resolved = resolver.forRun(ctx.runId(), list);
        recordProfile(ctx, resolved);
        StructuredDocument doc = StructureBuilder.build(list, resolved.conventions(),
                repairInputs.forDocument(ctx.documentId()), languageFilters.forRun(ctx.runId()));
        ProjectLanguage other = doc.language().documentInOtherLanguage();
        if (other != null) {
            return StepResult.fail("Document is " + other.code() + ", project is " + doc.language().project().code());
        }
        ChunkSettings settings = ChunkSettings.of(resolved.conventions().profile().chunking(), budget());
        String documentLine = DocumentLine.of(doc, ctx.originalFilename(), subjects.find(ctx.documentId()));

        List<ChunkDraft> drafts = Chunker.chunk(doc, documentLine, sources.load(ctx.runId()), settings, tokens);
        Fit fit = fit(doc, list.pages().size());
        List<AcronymHarvester.Term> terms = AcronymHarvester.harvest(doc.root());
        // Before the lease check: the suggestions take up to gata.garble-report.time-limit per word, and
        // a lost lease must not write rows after them.
        GarbleReport.Result garble = garbleReporter.report(doc.root(), ctx.documentId());
        runs.setExtractionFit(ctx.runId(), ctx.workerId(), fit.score(), fit.agreement());
        if (!ctx.leaseHeld().getAsBoolean()) {
            throw new CancellationException("Lease lost");
        }
        int stored = chunks.replace(ctx.runId(), drafts, tokens.sha256(), Chunker.VERSION);
        int sectionCount = sections.replace(ctx.runId(), SectionRows.of(doc, drafts));
        splitWords.replace(ctx.runId(), doc.splitWords());
        spacedClauses.replace(ctx.runId(), doc.spacedClauses());
        runTerms.replace(ctx.runId(), terms);
        garbledWords.replace(ctx.runId(), garble.words());
        // Replacing the chunks deleted their references; the new ones join the new chunks by ordinal.
        Map<Integer, List<ReferenceFinder.Reference>> refs = findReferences(doc, drafts);
        references.insert(ctx.runId(), refs);
        references.setPrintedDocumentId(ctx.runId(), doc.documentId());

        Map<String, Object> details = sizeDetails(drafts, stored, settings);
        details.put("documentLine", documentLine);
        details.put("language", doc.language().details());
        details.put("letterSpacing", letterSpacingSummary(doc.letterSpacing(), repairInputs.describe()));
        details.put("splitWords", splitWordSummary(doc.splitWords()));
        details.put("terms", termSummary(terms));
        details.put("garbled", garbleReporter.details(garble));
        details.put("sections", sectionCount);
        details.put("references", referenceSummary(refs));
        details.put("sectionsNamed", doc.diagnostics().stream()
                .filter(d -> d.code() == Diagnostic.Code.SECTION_NAMED).map(Diagnostic::message).toList());
        // The settings the text was cleaned with: chunk text depends on them, and the chunker version does not say.
        details.put("textNormalization", StringCleaner.normalization());
        details.put("profile", resolved.profile().name() + " v" + resolved.profile().version());
        details.put("extractionScore", round(fit.score()));
        details.put("extractionAgreement", fit.agreement() == null ? null : round(fit.agreement()));
        details.put("chunker", Chunker.VERSION);
        details.put("durationMs", (System.nanoTime() - start) / 1_000_000);
        LOG.info("Run {}: \"{}\", {} chunks {} (tokens {}-{}, avg {}), letter spacing {}, split words {}, terms {}, "
                        + "garbled {}, profile {} (score {}, agreement {})",
                ctx.runId(), documentLine, stored, details.get("kinds"), details.get("tokensMin"), details.get("tokensMax"),
                details.get("tokensAvg"), details.get("letterSpacing"), details.get("splitWords"), details.get("terms"),
                details.get("garbled"), details.get("profile"), details.get("extractionScore"),
                details.get("extractionAgreement"));
        return StepResult.done(details);
    }

    /**
     * How well the profile structured the document.
     *
     * @param agreement null when the document has neither page labels nor contents to measure against
     */
    record Fit(double score, @Nullable Double agreement) {
    }

    /**
     * The structure chunked, measured as {@code ProfileEvaluation} measures one: the score with its
     * penalty for numbers that did not fit their chapter, and the outline agreement.
     */
    static Fit fit(StructuredDocument doc, int pages) {
        long outOfSequence = doc.diagnostics().stream()
                .filter(d -> d.code() == Diagnostic.Code.NUMBERING_OUT_OF_SEQUENCE)
                .count();
        return new Fit(ProfileScore.of(doc, pages, outOfSequence).score(), OutlineAgreement.of(doc).overall());
    }

    /** Three decimals, enough to compare runs and short in the step's details. */
    static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }

    /**
     * An uploaded image: no MinerU output, so no content list and no structure. Step 300 described
     * the file itself as element 0, and that description becomes the run's FIGURE chunk (more than
     * one only if it is longer than a chunk), worded as a document's figure would be. The image is
     * then found by search, and steps 600 and 700 give it questions and vectors like any chunk; the
     * view gata_chunk_images links the chunk to the image as DESCRIBES, so a hit brings the picture.
     *
     * <p>The run records its extraction profile here, because step 600 reads its question settings
     * from it: the document's own profile, else the project's pinned one, else built-in generic
     * ({@link ExtractionProfileResolver#forUploadedImage}). Its chunking rules size the chunk.
     *
     * <p>An image step 300 skipped, judged decorative, or failed to describe gets no chunk, as a
     * document's figure would not. The step is still done, with the reason in its details: a failed
     * description is retried by a FAILED refresh from step 300, which runs this step again.
     */
    private StepResult uploadedImage(RunContext ctx, long start) {
        ExtractionProfileResolver.Resolved resolved = resolver.forUploadedImage(ctx.runId());
        recordProfile(ctx, resolved);
        ChunkSettings settings = ChunkSettings.of(resolved.conventions().profile().chunking(), budget());
        String documentLine = DocumentLine.ofImage(ctx.originalFilename(), subjects.find(ctx.documentId()));

        Optional<ChunkSources.UploadedImage> image = sources.uploadedImage(ctx.runId());
        List<ChunkDraft> drafts = image.map(ChunkSources.UploadedImage::described)
                .map(d -> Chunker.uploadedImage(documentLine, d, settings, tokens))
                .orElse(List.of());
        if (!ctx.leaseHeld().getAsBoolean()) {
            throw new CancellationException("Lease lost");
        }
        // An empty list still replaces: a refresh that finds the image decorative removes the earlier chunk.
        int stored = chunks.replace(ctx.runId(), drafts, tokens.sha256(), Chunker.VERSION);
        int sectionCount = sections.replace(ctx.runId(), SectionRows.of(Chunker.uploadedImageDocument(), drafts));

        String noChunk = image.isEmpty() ? "step 300 wrote no row for the image" : image.get().noChunkReason();
        Map<String, Object> details = sizeDetails(drafts, stored, settings);
        details.put("documentLine", documentLine);
        details.put("uploadedImage", image.map(ChunkSources.UploadedImage::status).orElse("NONE"));
        if (noChunk != null) {
            details.put("noChunk", noChunk);
        }
        details.put("sections", sectionCount);
        details.put("profile", resolved.profile().name() + " v" + resolved.profile().version());
        details.put("profileSource", resolved.source().name());
        details.put("chunker", Chunker.VERSION);
        details.put("durationMs", (System.nanoTime() - start) / 1_000_000);
        if (noChunk == null) {
            LOG.info("Run {}: uploaded image, {} FIGURE chunk(s) (tokens {}-{}), profile {} ({})", ctx.runId(), stored,
                    details.get("tokensMin"), details.get("tokensMax"), details.get("profile"), resolved.source());
        } else {
            LOG.warn("Run {}: uploaded image gets no chunk and will not be found by search: {}", ctx.runId(), noChunk);
        }
        return StepResult.done(details);
    }

    /** Records the resolved profile on the run unless it is already the recorded one. */
    private void recordProfile(RunContext ctx, ExtractionProfileResolver.Resolved resolved) {
        if (resolved.source() != ExtractionProfileResolver.Source.RUN
                && !runs.setExtractionProfile(ctx.runId(), ctx.workerId(), resolved.profile().id())) {
            throw new CancellationException("Lease lost");
        }
    }

    /** Count, kinds, and token sizes of the chunks, the details every step 400 attempt reports. */
    static Map<String, Object> sizeDetails(List<ChunkDraft> drafts, int stored, ChunkSettings settings) {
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
        return details;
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

    /**
     * What the letter-spacing repair did: whether the document as a whole is letter-spaced, how many
     * text fields it repaired and how many it left alone as French or Spanish, and the clauses per
     * outcome ({@code decided}: the project's stored reading was used). {@code dictionary} is "off"
     * when the repair is switched off.
     */
    static Map<String, Object> letterSpacingSummary(LetterSpacingRepair.Summary s, String dictionary) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("dictionary", dictionary);
        summary.put("documentSpaced", s.documentSpaced());
        summary.put("textsRepaired", s.gated());
        summary.put("textsOtherLanguage", s.otherLanguage());
        summary.put("documentWords", s.documentWords());
        summary.put("repaired", s.repaired());
        summary.put("ambiguous", s.ambiguous());
        summary.put("unresolved", s.unresolved());
        summary.put("decided", s.decided());
        return summary;
    }

    /** Acronym pairs harvested, distinct short forms, and pairs from abbreviation tables. */
    static Map<String, Object> termSummary(List<AcronymHarvester.Term> terms) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("pairs", terms.size());
        summary.put("shortForms", terms.stream().map(AcronymHarvester.Term::shortForm).distinct().count());
        summary.put("fromTables", terms.stream().filter(t -> t.source() == AcronymHarvester.Source.TABLE).count());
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
     * EmbeddingSpace.budget, from configuration, because step 700 embeds with the configured model.
     */
    int budget() {
        String templateText = embedding.documentTemplate().replace(EmbeddingSpec.TEXT, "");
        return embedding.maxInputTokens() - embedding.specialTokens() - tokens.count(templateText);
    }

    /** The line of a document without a subject. */
    static String documentLine(StructuredDocument doc, String originalFilename) {
        return DocumentLine.of(doc, originalFilename, null);
    }
}
