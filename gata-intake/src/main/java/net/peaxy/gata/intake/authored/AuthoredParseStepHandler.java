package net.peaxy.gata.intake.authored;

import net.peaxy.gata.intake.authored.sheet.CsvGrid;
import net.peaxy.gata.intake.authored.sheet.SheetContentList;
import net.peaxy.gata.intake.authored.sheet.SheetException;
import net.peaxy.gata.intake.authored.sheet.SheetGrid;
import net.peaxy.gata.intake.authored.sheet.WorkbookGrids;
import net.peaxy.gata.intake.authored.text.MarkdownContentList;
import net.peaxy.gata.intake.authored.text.PlainTextContentList;
import net.peaxy.gata.intake.common.util.FileNames;
import net.peaxy.gata.intake.extraction.profile.ContentLists;
import net.peaxy.gata.intake.ingestion.step.RunContext;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.ingestion.step.StepHandler;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import net.peaxy.gata.intake.metrics.Metrics;
import net.peaxy.gata.intake.objectstore.ObjectKeys;
import net.peaxy.gata.intake.objectstore.ObjectNotFoundException;
import net.peaxy.gata.intake.objectstore.ObjectStoreException;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.function.Function;

/**
 * Step 210: convert a file that carries its own structure into a content list in MinerU's
 * {@code content_list_v2.json} format and store it under the run's {@code text/} prefix.
 *
 * <table>
 * <caption>Formats</caption>
 * <tr><th>Extension</th><th>Converter</th></tr>
 * <tr><td>md, markdown</td><td>{@link MarkdownContentList}</td></tr>
 * <tr><td>txt</td><td>{@link PlainTextContentList}</td></tr>
 * <tr><td>csv, tsv</td><td>{@link CsvGrid}, then {@link SheetContentList}</td></tr>
 * <tr><td>xlsx, xls</td><td>{@link WorkbookGrids}, then {@link SheetContentList}</td></tr>
 * </table>
 *
 * <p>Every later step reads the list through {@link ContentLists}, which marks it AUTHORED from that
 * folder, so tables (320), chunking (400), questions (600), and embedding (700) run unchanged. The whole
 * file is one page, because it has none.
 *
 * <p><b>Sheets.</b> Each sheet's header is checked ({@link net.peaxy.gata.intake.authored.sheet.SheetTables}).
 * A sheet without a usable header is left out and named in the step details with the reason; the
 * step fails only when no sheet gives a table or text. A CSV is one sheet, so a CSV without a
 * header fails its run.
 *
 * <p><b>Re-running.</b> No model is called, so every attempt converts the file again and replaces the
 * stored list; the {@code text/} prefix is emptied first.
 *
 * <p><b>Errors.</b> Fail, because trying again cannot change the outcome: a file larger than
 * gata.authored.max-bytes or with more cells than gata.authored.max-cells, a missing source object,
 * an extension step 210 has no converter for, a file with no text or no usable sheet, broken CSV
 * quoting, and a damaged or password-protected workbook. Retry: any other object store error, and a
 * temporary file that cannot be written.
 */
@Component
public class AuthoredParseStepHandler implements StepHandler {

    private static final Logger LOG = LoggerFactory.getLogger(AuthoredParseStepHandler.class);

    static final Step STEP = Step.PARSE_AUTHORED;

    /** Extensions with a converter, as registered in gata_doctypes with step 210 in their step list. */
    static final Set<String> EXTENSIONS = Set.of("md", "markdown", "txt", "csv", "tsv", "xlsx", "xls");

    /**
     * What a file became.
     *
     * @param details     what the step log gets beyond the common entries
     * @param emptyReason why the run fails when there are no blocks
     */
    private record Conversion(String format, List<Map<String, Object>> blocks, Map<String, Object> details,
                              String emptyReason) {
    }

    private final ObjectStoreService store;
    private final JsonMapper json;
    private final AuthoredProperties props;

    public AuthoredParseStepHandler(ObjectStoreService store, JsonMapper json, AuthoredProperties props) {
        this.store = store;
        this.json = json;
        this.props = props;
    }

    public Step step() {
        return STEP;
    }
    @Override
    public StepResult execute(RunContext ctx) {
        long start = System.nanoTime();
        String ext = ctx.fileExt();
        if (!EXTENSIONS.contains(ext)) {
            return StepResult.fail("Step 210 has no converter for ." + ext + "; its step list should use MinerU (step 200) instead");
        }
        long limit = props.maxBytes().toBytes();
        if (ctx.sourceSize() > limit) {
            return StepResult.fail("%s is %,d bytes; step 210 reads files up to %,d bytes (gata.authored.max-bytes)"
                    .formatted(ctx.originalFilename(), ctx.sourceSize(), limit));
        }

        byte[] bytes;
        try (InputStream in = store.open(ctx.sourceKey())) {
            bytes = in.readAllBytes();
        } catch (ObjectNotFoundException e) {
            return StepResult.fail("Source file is missing: " + ctx.sourceKey());
        } catch (ObjectStoreException | IOException e) {
            return StepResult.retry("Reading the source file failed: " + e.getMessage());
        }

        Conversion conversion;
        try {
            conversion = convert(ext, bytes, ctx);
        } catch (SheetException e) {
            return StepResult.fail(switch (e) {
                case SheetException.TooLarge t -> ctx.originalFilename() + ": " + t.getMessage();
                case SheetException.Unreadable u -> ctx.originalFilename() + ": " + u.getMessage();
                case SheetException.Protected p -> ctx.originalFilename() + ": " + p.getMessage();
            });
        } catch (IOException e) {
            return StepResult.retry("Writing the workbook to a temporary file failed: " + e.getMessage());
        }
        if (conversion.blocks().isEmpty()) {
            return StepResult.fail(conversion.emptyReason());
        }

        if (!ctx.leaseHeld().getAsBoolean()) {
            throw new CancellationException("Lease lost");
        }
        String prefix = ObjectKeys.textPrefix(ctx.runPrefix());
        String key = prefix + ctx.documentObjectName() + ContentLists.SUFFIX;
        try {
            store.deletePrefix(prefix);
            // One page: the file has none, and page 0 keeps element indexes in file order.
            store.putBytes(key, json.writeValueAsBytes(List.of(conversion.blocks())), "application/json");
        } catch (ObjectStoreException e) {
            return StepResult.retry("Storing the content list failed: " + e.getMessage());
        }

        Map<String, Integer> kinds = new TreeMap<>();
        conversion.blocks().forEach(b -> kinds.merge((String) b.get("type"), 1, Integer::sum));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("format", conversion.format());
        details.putAll(conversion.details());
        details.put("blocks", conversion.blocks().size());
        details.put("kinds", kinds);
        details.put("contentList", key);
        details.put("durationMs", (System.nanoTime() - start) / 1_000_000);
        LOG.info("Run {}: {} ({}) converted to {} blocks {} {}", ctx.runId(), ctx.originalFilename(),
                conversion.format(), conversion.blocks().size(), kinds, conversion.details());
        return StepResult.done(details);
    }

    private Conversion convert(String ext, byte[] bytes, RunContext ctx) throws IOException {
        String file = FileNames.stem(ctx.originalFilename());
        return switch (ext) {
            case "md", "markdown" -> text("markdown", bytes, MarkdownContentList::blocks, ctx);
            case "txt" -> text("text", bytes, PlainTextContentList::blocks, ctx);
            case "csv", "tsv" -> {
                Decoded decoded = Decoded.of(bytes);
                SheetGrid grid = CsvGrid.read(decoded.text(), ext.equals("tsv") ? '\t' : null, props.maxCells());
                Conversion c = sheets(ext, List.of(grid), file, ctx);
                Map<String, Object> details = new LinkedHashMap<>(c.details());
                details.put("charset", decoded.charset());
                yield new Conversion(c.format(), c.blocks(), details, c.emptyReason());
            }
            case "xlsx", "xls" -> sheets(ext, workbook(bytes, ext), file, ctx);
            default -> throw new IllegalStateException("No converter for ." + ext); // EXTENSIONS was checked
        };
    }

    private static Conversion text(String format, byte[] bytes, Function<String, List<Map<String, Object>>> converter,
                                   RunContext ctx) {
        Decoded decoded = Decoded.of(bytes);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("charset", decoded.charset());
        details.put("characters", decoded.text().length());
        return new Conversion(format, converter.apply(decoded.text()), details, ctx.originalFilename() + " has no text");
    }

    private static Conversion sheets(String format, List<SheetGrid> grids, String file, RunContext ctx) {
        SheetContentList.Result r = SheetContentList.blocks(grids, file);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("sheets", grids.size());
        details.put("tables", r.tables());
        if (!r.skipped().isEmpty()) {
            details.put("skipped", r.skipped());
        }
        if (!r.untyped().isEmpty()) {
            details.put("untyped", r.untyped()); // header accepted without a check: no numbers or dates to compare
        }
        String why = r.skipped().isEmpty() ? "it has no data"
                : String.join("; ", r.skipped().entrySet().stream().map(e -> e.getKey() + ": " + e.getValue()).toList());
        return new Conversion(format, r.blocks(), details,
                ctx.originalFilename() + " has no table with a usable header: " + why);
    }

    /** POI reads a workbook's zip entries in place from a file, instead of buffering a stream whole. */
    private List<SheetGrid> workbook(byte[] bytes, String ext) throws IOException {
        Path temp = Files.createTempFile("gata-step21-", "." + ext);
        try {
            Files.write(temp, bytes);
            return WorkbookGrids.read(temp, props.maxCells());
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
