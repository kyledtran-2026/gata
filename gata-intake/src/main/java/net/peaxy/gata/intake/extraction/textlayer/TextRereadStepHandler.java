package net.peaxy.gata.intake.extraction.textlayer;

import net.peaxy.gata.intake.extraction.profile.ContentLists;
import net.peaxy.gata.intake.extraction.textlayer.TextSourceComparison.Verdict;
import net.peaxy.gata.intake.ingestion.step.RunContext;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.ingestion.step.StepHandler;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ContentListException;
import net.peaxy.gata.intake.mineru.content.TextReplacements;
import net.peaxy.gata.intake.mineru.content.TextReplacements.Replacement;
import net.peaxy.gata.intake.objectstore.ObjectNotFoundException;
import net.peaxy.gata.intake.objectstore.ObjectStoreException;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.Closeable;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Step {@code reread_text} (205): reads each text block of MinerU's output again from the source
 * PDF's text layer and stores the texts that replace MinerU's ({@link TextReplacements}).
 *
 * <p>Some PDFs place glyphs one at a time, and MinerU's reading of them breaks words apart
 * ("e ng i n e sta rti ng"). PDFBox reads the same characters and places word breaks from glyph
 * positions. Where both readings have the same letters, only the breaks differ, so PDFBox's text can
 * stand in without changing a character ({@link BlockReadings} decides). {@link ContentLists#load}
 * applies the replacements, so steps 300 to 400 read the corrected text with the same element
 * indexes, and MinerU's output stays as delivered.
 *
 * <p>Optional, for PDFs only. A source that cannot be opened as a PDF fails the step, which then
 * counts as skipped: the run goes on with MinerU's text. Every attempt removes the run's earlier
 * replacements first, so a run never mixes two attempts.
 */
@Component
public class TextRereadStepHandler implements StepHandler {

    private static final Logger LOG = LoggerFactory.getLogger(TextRereadStepHandler.class);

    /** Opens a source file for reading; {@link TextLayerReader#open} in the application. */
    @FunctionalInterface
    interface Opener {
        PdfPages open(Path pdf) throws IOException;
    }

    /** A {@link PageReader} over an open file. */
    interface PdfPages extends PageReader, Closeable {
        int pageCount();
    }

    private final ContentLists contentLists;
    private final ObjectStoreService store;
    private final JsonMapper json;
    private final Opener opener;

    @Autowired
    public TextRereadStepHandler(ContentLists contentLists, ObjectStoreService store, JsonMapper json) {
        this(contentLists, store, json, pdf -> {
            TextLayerReader reader = TextLayerReader.open(pdf);
            return new PdfPages() {
                @Override
                public int pageCount() {
                    return reader.pageCount();
                }

                @Override
                public Map<Integer, String> read(int pageIdx, Map<Integer, BBox> boxes)
                        throws IOException {
                    return reader.read(pageIdx, boxes);
                }

                @Override
                public void close() throws IOException {
                    reader.close();
                }
            };
        });
    }

    TextRereadStepHandler(ContentLists contentLists, ObjectStoreService store, JsonMapper json, Opener opener) {
        this.contentLists = contentLists;
        this.store = store;
        this.json = json;
        this.opener = opener;
    }

    @Override
    public Step step() {
        return Step.REREAD_TEXT;
    }

    @Override
    public StepResult execute(RunContext ctx) {
        if (!"pdf".equals(ctx.fileExt().toLowerCase(Locale.ROOT))) {
            // Only PDFs have this step in their step list; a type changed later still finishes cleanly.
            return StepResult.done(Map.of("skipped", "not a PDF"));
        }
        Optional<ContentList> list;
        try {
            store.deletePrefix(TextReplacements.folder(ctx.runPrefix()));
            list = contentLists.loadOriginal(ctx.runPrefix());
        } catch (ObjectStoreException | UncheckedIOException e) {
            return StepResult.retry("Object store: " + e.getMessage());
        } catch (ContentListException e) {
            return StepResult.fail("MinerU output not readable: " + e.getMessage());
        }
        if (list.isEmpty() || list.get().authored()) {
            return StepResult.fail("No MinerU output is stored for the run");
        }

        Path pdf = null;
        try {
            pdf = Files.createTempFile("gata-reread-", ".pdf");
            store.download(ctx.sourceKey(), pdf);
        } catch (ObjectNotFoundException e) {
            deleteQuietly(pdf);
            return StepResult.fail("Source file " + ctx.sourceKey() + " is not stored");
        } catch (ObjectStoreException | IOException e) {
            deleteQuietly(pdf);
            return StepResult.retry("Downloading the source PDF failed: " + e.getMessage());
        }

        List<Replacement> replacements = new ArrayList<>();
        BlockReadings.Counts counts;
        int pages;
        try (PdfPages reader = opener.open(pdf)) {
            pages = reader.pageCount();
            counts = BlockReadings.read(list.get(), reader, 0, pages - 1, ctx.leaseHeld(), r -> {
                if (r.replace()) {
                    replacements.add(new Replacement(r.elementIndex(), r.second()));
                }
            });
        } catch (IOException e) {
            // The file is the same on every attempt: a PDF PDFBox cannot read stays unreadable.
            return StepResult.fail("Source PDF not readable: " + e.getMessage());
        } finally {
            deleteQuietly(pdf);
        }

        try {
            if (!replacements.isEmpty()) {
                byte[] body = json.writeValueAsBytes(new TextReplacements(TextReplacements.VERSION, "PDFBOX", replacements));
                store.putBytes(TextReplacements.key(ctx.runPrefix()), body, "application/json");
            }
        } catch (ObjectStoreException e) {
            return StepResult.retry("Storing the replacements failed: " + e.getMessage());
        }
        LOG.info("Run {}: text layer read again, {} of {} blocks replaced ({} letter-spaced in MinerU's text, {} in PDFBox's)",
                ctx.runId(), counts.replaced(), counts.blocks(), counts.mineruSpaced(), counts.secondSpaced());
        return StepResult.done(details(counts, pages));
    }

    static Map<String, Object> details(BlockReadings.Counts counts, int pages) {
        Map<String, Object> verdicts = new LinkedHashMap<>();
        for (Verdict v : Verdict.values()) {
            verdicts.put(v.code(), counts.verdicts().getOrDefault(v, 0));
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("pages", pages);
        details.put("blocks", counts.blocks());
        details.put("replaced", counts.replaced());
        details.put("verdicts", verdicts);
        details.put("mineruSpaced", counts.mineruSpaced());
        details.put("pdfboxSpaced", counts.secondSpaced());
        details.put("withFormulas", counts.withFormulas());
        details.put("withoutBox", counts.withoutBox());
        return details;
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
