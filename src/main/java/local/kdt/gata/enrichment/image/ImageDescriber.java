package local.kdt.gata.enrichment.image;

import local.kdt.gata.llm.LlmService;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * Describes one image with the vision model and returns structured output.
 *
 * <p>This class works on bytes and context only. It does not read the object store or the database,
 * so it can be tested and used on its own. Step 50 loads each image under
 * {@code {run prefix}mineru/images/}, builds the context from the content list, calls this, and
 * stores the result.
 *
 * <p>Images smaller than the configured minimum are skipped before any model call. MinerU extracts
 * every bullet and icon as its own file, and a vision call takes seconds. Images that are
 * decorative but large (logos, header banners) are flagged by the model through
 * {@link ImageDescription#decorative()}. Images repeated across pages can only be found by looking at
 * the whole document, so step 50 handles that, not this class.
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

            Return JSON with:
            - kind: the closest category.
            - decorative: true for logos, icons, bullets, separators, page ornaments, and blank or \
            nearly blank images that carry no technical information.
            - title: a short label for the image, at most 12 words.
            - description: 2 to 6 sentences on what the image shows and what it is for, such as the \
            components and how they connect, what a chart compares, or the step a figure illustrates. \
            One sentence is enough when decorative is true.
            - visibleText: all legible text, labels, numbers, and units, in reading order, one item per \
            line. Empty string if there is none.
            - labels: each callout letter or number with what it points to, for example \
            "C: power connector". Empty list if there are none.
            """;

    private static final String NONE = "(none)";

    private final LlmService llm;
    private final ImageDescriptionProperties props;

    public ImageDescriber(LlmService llm, ImageDescriptionProperties props) {
        this.llm = llm;
        this.props = props;
    }

    /**
     * @param image    image bytes as stored by MinerU (usually JPEG) or uploaded
     * @param mimeType for example image/jpeg; sent to the model in the data URL
     * @param context  what the document says around the image; {@link ImageContext#none()} if unknown
     * @throws local.kdt.gata.llm.LlmException  when the model server is unavailable or its answer is unusable
     * @throws IllegalArgumentException when the content type is not an image or the image is empty or too large
     */
    public ImageOutcome describe(byte[] image, String mimeType, ImageContext context) {
        Optional<ImageSize> size = ImageSize.read(image);
        if (size.isPresent() && tooSmall(size.get())) {
            LOG.debug("Skipping {}x{} image: below {}x{}", size.get().width(), size.get().height(),
                    props.minWidth(), props.minHeight());
            return new ImageOutcome.Skipped(ImageOutcome.SkipReason.TOO_SMALL, size.get());
        }
        // Unknown size (for example WebP) is not a reason to skip: the model can still read it.
        long start = System.nanoTime();
        ImageDescription description = llm.describeImageJson(SYSTEM_PROMPT, userPrompt(context), image, mimeType,
                ImageDescription.SCHEMA, ImageDescription.class);
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        LOG.debug("Described image as {} (decorative={}) in {} ms", description.kind(), description.decorative(), durationMs);
        return new ImageOutcome.Described(description, size.orElse(null), llm.visionModel(), durationMs);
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