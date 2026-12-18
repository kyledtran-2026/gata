package net.peaxy.gata.intake.enrichment.image;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.llm.LlmCallOptions;
import net.peaxy.gata.intake.llm.LlmService;
import net.peaxy.gata.intake.llm.PromptVersion;
import net.peaxy.gata.intake.llm.failure.FailedCall;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

/**
 * Describes one image with the vision model and returns structured output.
 *
 * <p>This class works on bytes and context only. It does not read the object store or the database,
 * so it can be tested and used on its own. Step 300 loads each image under
 * {@code {run prefix}mineru/images/}, builds the context from the content list, calls this, and
 * stores the result.
 *
 * <p>Images smaller than the configured minimum are skipped before any model call. MinerU extracts
 * every bullet and icon as its own file, and a vision call takes seconds. Images that are
 * decorative but large (logos, header banners) are flagged by the model through
 * {@link ImageDescription#decorative()}. Images repeated across pages can only be found by looking at
 * the whole document, so step 300 handles that, not this class.
 *
 * <p><b>Kind.</b> The prompt defines every {@link ImageKind} and has the model go through them in a
 * fixed order, taking the first that fits. Images in manuals mix kinds: a general arrangement
 * drawing with a legend, a flowchart of text boxes, an HMI screen showing a grid. Asked only for
 * "the closest category", the vision model calls all of these TABLE, and step 320 would send them to
 * table extraction. So TABLE comes late in the order, fits only a grid with nothing else in the
 * image, and the prompt says outright that a legend, parts list, or title block beside a drawing
 * leaves the image the drawing's kind. The kind is decided from what the image shows, not from the
 * caption; step 320 weighs the caption separately. The model chooses the kind after it has written
 * the description and visible text ({@link ImageDescription#FIELD_ORDER}).
 *
 * <p><b>Concurrency.</b> Model calls pass through one fair semaphore of
 * gata.enrichment.image.max-concurrent-calls permits. The limit lives here, not in step 300, because
 * this is a singleton: every run, and the test endpoint, share it, so the vision server never sees
 * more requests than it serves in parallel, and waiting images go in arrival order. Step 300 can
 * start all images of a run at once on virtual threads; the waiting is cheap. Skipped images never
 * take a permit.
 *
 * <p><b>Repetition loops.</b> Vision models, Gemma 4 among them, sometimes repeat themselves until
 * the output limit under constrained decoding. Three things bound that: the schema's length limits
 * ({@link ImageDescription}), a max-tokens of its own (gata.enrichment.image.max-tokens) just above
 * the longest answer those limits allow, and one retry when the output is cut off anyway, with a
 * new seed and a temperature of at least {@value #RETRY_MIN_TEMPERATURE}, because a loop belongs to
 * one sampling path. A second cut-off is the image's failure: {@link ImageOutcome.Failed}, with the
 * time both calls took and the tokens the last one generated, so the cost of a loop shows in
 * gata_images.
 *
 * <p><b>Callouts.</b> {@code labels} holds callouts only: a letter or number on the image that
 * points to a part ("C: power connector"). On a block diagram, whose boxes carry their own names,
 * a model may list every box there as "NAME: what it is" until the list is full, which leaves
 * {@code visibleText} nearly empty and the boxes after the last label out of both fields. So every
 * label that does not start with a callout ({@link #CALLOUT}) is moved to {@code visibleText},
 * keeping only the printed name before the model's own words, and full-text search finds it.
 *
 * <p><b>Warning icons.</b> Manuals print a WARNING, CAUTION, DANGER, or NOTE sign beside the text it
 * marks, and MinerU extracts every copy as an image. A description whose only text is one of those
 * words, with no callouts, is recorded as a decorative icon whatever the model said, so chunking
 * leaves it out; the text it marks is in the document's own text.
 */
@Service
@EnableConfigurationProperties(ImageDescriptionProperties.class)
public class ImageDescriber {

    private static final Logger LOG = LoggerFactory.getLogger(ImageDescriber.class);

    static final String SYSTEM_PROMPT = """
            You describe images taken from technical documents such as equipment manuals, datasheets, \
            specifications, and contracts. Your output is stored and searched, so people can find the \
            image by what it shows.

            Rules:
            - Describe only what is visible in the image.
            - Use the document context to choose the right names and terms, but do not add facts from \
            the context that the image does not show. The context may be incomplete or about a nearby \
            image.
            - Copy part numbers, model numbers, values, and units exactly. If text is too small or blurry \
            to read, say it is unreadable instead of guessing.
            - Write in the language of the text in the image, or English if there is none.
            """;

    private static final String USER_PROMPT = """
            Document context (may be incomplete; use it for terms only):
            - Document: %s
            - Section: %s
            - Page: %s
            - Caption: %s
            - Text near the image:
            %s

            Return JSON with these fields, in this order:
            - title: a short label for the image, at most 12 words. For one sheet of a figure with \
            several sheets, include the sheet as the caption gives it ("Sheet 2 of 5").
            - description: 2 to 6 sentences (at most 1200 characters) on what the image shows and what \
            it is for, such as the components and how they connect, what a chart compares, or the step \
            a figure illustrates. One sentence is enough for a logo, icon, or ornament.
            - visibleText: all legible text in the image, including the text inside boxes, nodes, \
            legends, and title blocks, in reading order, one item per line, at most 1500 characters; \
            when there is more, keep part numbers, values, and names. Each item once. Empty string if \
            there is none.
            - labels: only callout letters or numbers that point to a part, each with what it points \
            to, for example "C: power connector" or "7: brake solenoid", at most 40. A box or node \
            with its own text is not a callout; its text belongs in visibleText. Empty list when the \
            image has no callouts.
            - kind: what the image as a whole shows. Go down this list and take the first that fits:
              1. ICON_OR_LOGO: a logo, icon, bullet, or ornament, or a sign that only says WARNING, \
            CAUTION, DANGER, or NOTE.
              2. SCREENSHOT: a software screen, HMI touchscreen, web page, or device display, even when \
            the screen shows a list or a grid of values.
              3. SCHEMATIC: a wiring diagram or circuit schematic, with electrical symbols, wires, or \
            wire and terminal numbers.
              4. DIAGRAM: shapes or boxes joined by lines or arrows, such as a block diagram, \
            flowchart, or state diagram; also an exploded view or assembly illustration.
              5. DRAWING: an engineering or arrangement drawing of equipment or a space, such as a \
            plan, elevation, section, outline, or general arrangement, with or without dimensions.
              6. CHART: values plotted on axes, such as a line graph, bar chart, or curve.
              7. PHOTO: a photograph.
              8. TABLE: a grid of rows and columns of text or numbers that makes up the whole image, \
            read across a row and down a column. Small icons, button pictures, or symbols inside the \
            cells are part of the table. Not when the grid sits beside or on a drawing, diagram, \
            photo, or screen.
              9. TEXT: paragraphs or lines of text with no grid, such as a scanned page or a label.
              10. OTHER: none of these.
            A legend, key, parts list, or title block printed beside a drawing, diagram, or screen does \
            not make the image a TABLE: choose the kind of the drawing, diagram, or screen, and keep the \
            table's text in visibleText. Boxes of text joined by lines or arrows are a DIAGRAM, not a \
            TABLE, even when the boxes line up in rows.
            - decorative: true for logos, icons, bullets, separators, page ornaments, and blank or \
            nearly blank images that carry no technical information. A sign or symbol that only says \
            WARNING, CAUTION, DANGER, or NOTE is decorative: the text it marks is printed beside it.
            """;

    /**
     * Fingerprint of the prompts and the response schema, reported by GET /api/v1/version. It
     * changes whenever any of them changes (see {@link PromptVersion}). Declared after the prompts,
     * because static fields are initialized in textual order.
     */
    public static final String PROMPT_VERSION = PromptVersion.of(SYSTEM_PROMPT, USER_PROMPT, ImageDescription.SCHEMA.schema());

    private static final String NONE = "(none)";

    /** Temperature floor of the retry after a cut-off: greedy decoding would take the same path again. */
    static final double RETRY_MIN_TEMPERATURE = 0.7;

    /**
     * A callout: a number ("7", "12A"), a letter ("C"), or a letter and digits ("A1"), optionally in
     * parentheses, then a separator and what it points to.
     */
    static final Pattern CALLOUT = Pattern.compile("^\\(?(?:\\d{1,3}[A-Za-z]?|[A-Za-z]\\d{0,2})\\)?\\s*[:.)\\-–]\\s*\\S.*");
    /** Where the model's own words start after a printed name: "NAME: what it is", "NAME points to ...". */
    private static final Pattern EXPLANATION = Pattern.compile("\\s*(?::\\s|\\s[-–]\\s|\\bpoints? to\\b).*$",
            Pattern.CASE_INSENSITIVE);
    /** Upper bound of visibleText once moved labels are added: the schema's limit plus room for them. */
    static final int MAX_VISIBLE_TEXT_WITH_LABELS = 3000;

    /** Words a warning sign carries; an image whose only text is one of them is an icon. */
    private static final Set<String> ADMONITION_WORDS = Set.of("WARNING", "CAUTION", "DANGER", "NOTE");

    private final LlmService llm;
    private final ImageDescriptionProperties props;
    /** Fair, so images are described in the order they started waiting, across runs. */
    private final Semaphore calls;

    public ImageDescriber(LlmService llm, ImageDescriptionProperties props) {
        this.llm = llm;
        this.props = props;
        this.calls = new Semaphore(props.maxConcurrentCalls(), true);
    }

    /**
     * @param image    image bytes as stored by MinerU (usually JPEG) or uploaded
     * @param mimeType for example image/jpeg; sent to the model in the data URL
     * @param context  what the document says around the image; {@link ImageContext#none()} if unknown
     * @return the description; {@link ImageOutcome.Failed} when the model's answer is unusable
     * @throws LlmException.Unavailable when the model server is unavailable
     * @throws IllegalArgumentException when the content type is not an image or the image is empty or too large
     * @throws CancellationException    when the thread is interrupted while waiting for a permit, as step 300
     *                                  does when it stops the remaining images
     */
    public ImageOutcome describe(byte[] image, String mimeType, ImageContext context) {
        Optional<ImageSize> size = ImageSize.read(image);
        if (size.isPresent() && tooSmall(size.get())) {
            LOG.debug("Skipping {}x{} image: below {}x{}", size.get().width(), size.get().height(),
                    props.minWidth(), props.minHeight());
            return new ImageOutcome.Skipped(ImageOutcome.SkipReason.TOO_SMALL, size.get());
        }
        // Unknown size (for example WebP) is not a reason to skip: the model can still read it.
        try {
            calls.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Interrupted while waiting for a vision call");
        }
        try {
            // Timed after the permit, so durationMs is the model's time, not time spent queued.
            long start = System.nanoTime();
            String prompt = userPrompt(context);
            LlmCallOptions options = LlmCallOptions.maxTokens(props.maxTokens());
            ImageDescription description;
            // Every call that fails is kept, the cut-off and its retry alike: they failed differently.
            List<FailedCall> failed = new ArrayList<>(2);
            try {
                try {
                    description = llm.describeImageJson(SYSTEM_PROMPT, prompt, image, mimeType,
                            ImageDescription.SCHEMA, ImageDescription.class, options);
                } catch (LlmException.Truncated cutOff) {
                    FailedCall.add(failed, cutOff);
                    LOG.info("Image description cut off at {} tokens; retrying with another seed", props.maxTokens());
                    try {
                        description = llm.describeImageJson(SYSTEM_PROMPT, prompt, image, mimeType,
                                ImageDescription.SCHEMA, ImageDescription.class,
                                options.retry(ThreadLocalRandom.current().nextInt(Integer.MAX_VALUE), RETRY_MIN_TEMPERATURE));
                    } catch (LlmException.Truncated again) {
                        FailedCall.add(failed, again);
                        throw new LlmException.Truncated(again.getMessage() + " (also after a retry with another seed)",
                                again.outputTokens());
                    }
                }
            } catch (LlmException.Rejected unusable) {
                if (!(unusable instanceof LlmException.Truncated)) {
                    FailedCall.add(failed, unusable);
                }
                long durationMs = (System.nanoTime() - start) / 1_000_000;
                Integer tokens = unusable instanceof LlmException.Truncated t ? t.outputTokens() : null;
                return new ImageOutcome.Failed(unusable.getMessage(), size.orElse(null), llm.visionModel(), durationMs,
                        tokens, failed);
            }
            description = admonitionIcon(calloutsOnly(description));
            long durationMs = (System.nanoTime() - start) / 1_000_000;
            LOG.debug("Described image as {} (decorative={}) in {} ms", description.kind(), description.decorative(), durationMs);
            return new ImageOutcome.Described(description, size.orElse(null), llm.visionModel(), durationMs);
        } finally {
            calls.release();
        }
    }

    /** Vision model descriptions are written with now, to compare with the model stored on a row. */
    public String model() {
        return llm.visionModel();
    }

    /**
     * The description with labels that are not callouts moved to visibleText: the printed name
     * before the model's explanation, added as a line unless visibleText already has it. Callouts
     * stay in labels in their order.
     */
    static ImageDescription calloutsOnly(ImageDescription d) {
        List<String> callouts = new ArrayList<>();
        StringBuilder text = new StringBuilder(d.visibleText());
        String seen = d.visibleText().toLowerCase(Locale.ROOT);
        for (String label : d.labels()) {
            if (CALLOUT.matcher(label).matches()) {
                callouts.add(label);
                continue;
            }
            String name = EXPLANATION.matcher(label).replaceFirst("").strip();
            if (name.isEmpty() || seen.contains(name.toLowerCase(Locale.ROOT))
                    || text.length() + name.length() + 1 > MAX_VISIBLE_TEXT_WITH_LABELS) {
                continue;
            }
            text.append(text.isEmpty() ? "" : "\n").append(name);
            seen = seen + "\n" + name.toLowerCase(Locale.ROOT);
        }
        if (callouts.size() == d.labels().size()) {
            return d;
        }
        return new ImageDescription(d.kind(), d.decorative(), d.title(), d.description(), text.toString(), callouts);
    }

    /**
     * A description whose only text is WARNING, CAUTION, DANGER, or NOTE and that has no callouts,
     * as a decorative icon; any other description unchanged.
     */
    static ImageDescription admonitionIcon(ImageDescription d) {
        String text = d.visibleText().replaceAll("[^A-Za-z]", "").toUpperCase(Locale.ROOT);
        if (!d.labels().isEmpty() || !ADMONITION_WORDS.contains(text) || d.decorative() && d.kind() == ImageKind.ICON_OR_LOGO) {
            return d;
        }
        return new ImageDescription(ImageKind.ICON_OR_LOGO, true, d.title(), d.description(), d.visibleText(), d.labels());
    }

    private boolean tooSmall(ImageSize size) {
        return size.width() < props.minWidth() || size.height() < props.minHeight();
    }

    String userPrompt(ImageContext context) {
        ImageContext c = context == null ? ImageContext.none() : context;
        return USER_PROMPT.formatted(
                orNone(c.documentTitle()),
                orNone(c.sectionPath()),
                c.page() == null ? NONE : c.page().toString(),
                orNone(c.caption()),
                orNone(truncate(c.nearbyText(), props.maxContextChars())));
    }

    private static String orNone(@Nullable String s) {
        return s == null || s.isBlank() ? NONE : s.strip();
    }

    /** Cuts at the last space before the limit, so the prompt never ends in half a word or part number. */
    static @Nullable String truncate(@Nullable String s, int max) {
        if (s == null || s.length() <= max) {
            return s;
        }
        int cut = s.lastIndexOf(' ', max);
        return (cut > max / 2 ? s.substring(0, cut) : s.substring(0, max)) + " ...";
    }
}
