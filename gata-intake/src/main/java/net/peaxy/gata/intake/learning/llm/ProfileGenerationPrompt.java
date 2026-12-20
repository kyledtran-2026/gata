package net.peaxy.gata.intake.learning.llm;

import net.peaxy.gata.intake.llm.JsonSchema;
import net.peaxy.gata.intake.llm.PromptVersion;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * What the chat model is asked when it writes a profile (claude/extraction-learning-plan.md,
 * section 5): the system prompt with the format reference, the first message, the repair message
 * and the round message, and the response schema.
 *
 * <p>Model servers keep no conversation, so every call is the system prompt and one user message.
 * A repair or a later round repeats the first message, which holds everything about the documents,
 * and adds the previous answer and what to change: the model always sees the documents it is
 * writing for, not only its own last attempt.
 *
 * <p>Text from the documents (the baseline YAML, sample lines) is fenced or put on one line, so a
 * heading that reads like an instruction is still read as a heading.
 */
public final class ProfileGenerationPrompt {

    /** The profile reference, on the classpath beside the built-in profiles. */
    static final String FORMAT_RESOURCE = "learning/profile-format.md";
    static final String FORMAT = load(FORMAT_RESOURCE);

    /** The one {@code %s}: the format reference. */
    static final String SYSTEM_PROMPT = """
            You write extraction profiles: the rules that turn a parsed technical document into a tree \
            of sections. You are given one family of documents, the profile that fits them best so far, \
            how the documents came out with it, and sample lines that could be headings. Write the \
            structure of a profile that finds this family's headings better.

            Rules:
            - Base every rule on headings you see in the samples. Do not add rules for numbering that \
            does not appear.
            - A rule must match headings and not body text. Numbered steps, list items, part numbers, \
            references to figures and tables, and sentences that start with a number are not headings.
            - Keep what works in the current profile and change what the feedback shows is wrong: \
            missed headings, empty headings (text taken for a heading), numbers out of sequence, one \
            section holding much of the text.
            - Order the rules from the most specific to the most general; the first rule that matches \
            a line decides.
            - Give each rule and body-title pattern a short reason that names the headings it is for, \
            with one example from the samples.
            - Describe the document family in one sentence.

            %s""";

    /**
     * {@code %d} training documents; the current profile's name and YAML; how each document came
     * out; the shape counts; the samples.
     */
    static final String FIRST_MESSAGE = """
            The documents: %d training samples of one family.

            The current profile, %s:
            <<<
            %s
            >>>

            How each document came out with it:
            %s

            Lines that could be headings, by shape (title blocks, paragraphs that start with it, examples):
            %s

            Sample lines in document order. [found] means the current profile made the line a heading, \
            [missed] means it did not. Not every line is a heading.
            %s

            Write the structure of the profile.""";

    /** The first message; the previous answer as YAML; its problems. */
    static final String REPAIR_MESSAGE = """
            %s

            Your previous answer:
            <<<
            %s
            >>>

            It is not a valid profile:
            %s

            Correct these problems and write the whole structure again.""";

    /**
     * The first message; the previous profile as YAML; the scores so far; how each document came
     * out with it; the lines it still missed.
     */
    static final String ROUND_MESSAGE = """
            %s

            Your previous profile:
            <<<
            %s
            >>>

            Mean score on the training documents (0 to 1, higher is better):
            %s

            How each document came out with your previous profile:
            %s

            Sample lines it did not make headings (some are body text and should stay so):
            %s

            Improve the profile: find the headings it missed without taking body text for headings. \
            Write the whole structure again.""";

    /** Longest free-text field values; patterns as long as ProfileParser accepts. */
    static final int MAX_PATTERN = 500;
    static final int MAX_TEXT = 300;
    static final int MAX_RULES = 12;
    static final int MAX_BODY_TITLES = 4;

    /**
     * Everything the first message is made of.
     *
     * @param documents     training documents the feedback and samples come from
     * @param baselineYaml  the current profile as stored
     * @param baseline      each training document built with the current profile
     * @param samples       sample lines, found or missed by the current profile
     */
    public record Context(int documents, String baselineName, String baselineYaml, List<StructureFeedback> baseline,
                          List<HeadingSamples.Shape> shapes, List<HeadingSamples.Sample> samples) {

        public Context {
            baseline = List.copyOf(baseline);
            shapes = List.copyOf(shapes);
            samples = List.copyOf(samples);
        }
    }

    /** A scored round, for the round message's score history. */
    public record Scored(String label, double score) {
    }

    private ProfileGenerationPrompt() {
    }

    public static String system() {
        return SYSTEM_PROMPT.formatted(FORMAT);
    }

    public static String first(Context c) {
        return FIRST_MESSAGE.formatted(c.documents(), c.baselineName(), c.baselineYaml().strip(),
                feedback(c.baseline()), shapes(c.shapes()), samples(c.samples()));
    }

    /**
     * @param previous the previous answer's profile as YAML
     * @param problems ProfileParser's problems with it
     */
    public static String repair(Context c, String previous, List<String> problems) {
        return REPAIR_MESSAGE.formatted(first(c), previous.strip(),
                problems.stream().map(p -> "- " + oneLine(p)).collect(Collectors.joining("\n")));
    }

    /**
     * @param previous the previous round's profile as YAML
     * @param scores   the current profile's score, then each round's, in order
     * @param feedback each training document built with the previous profile
     * @param missed   sample lines the previous profile did not make headings
     */
    public static String round(Context c, String previous, List<Scored> scores, List<StructureFeedback> feedback,
                               List<HeadingSamples.Sample> missed) {
        return ROUND_MESSAGE.formatted(first(c), previous.strip(),
                scores.stream().map(s -> "- %s: %s".formatted(s.label(), number(s.score())))
                        .collect(Collectors.joining("\n")),
                feedback(feedback), missed.isEmpty() ? "(none)" : samples(missed));
    }

    /**
     * The response schema: {@link ProfileAnswer}'s fields in its order, every key required (strict
     * mode), null where a field may be absent, and every enumerated field limited to its values.
     */
    public static JsonSchema schema() {
        // As ProfileParser accepts them: a depth from 1, an offset from 0, both up to 12.
        Map<String, Object> depth = JsonSchema.ordered("type", List.of("integer", "null"), "minimum", 1, "maximum", 12);
        Map<String, Object> offset = JsonSchema.ordered("type", List.of("integer", "null"), "minimum", 0, "maximum", 12);
        Map<String, Object> rule = JsonSchema.ordered(
                "type", "object",
                "additionalProperties", false,
                "required", List.of("name", "why", "kind", "in", "pattern", "depth", "depthOffset", "runIn", "heading",
                        "numberMap"),
                "properties", JsonSchema.ordered(
                        "name", text(40),
                        "why", text(MAX_TEXT),
                        "kind", Map.of("type", "string", "enum", List.of("CHAPTER", "APPENDIX", "SECTION", "NUMBERED",
                                "TITLED")),
                        "in", Map.of("type", "array", "minItems", 1, "maxItems", 2,
                                "items", Map.of("type", "string", "enum", List.of("TITLE", "PARAGRAPH"))),
                        "pattern", text(MAX_PATTERN),
                        "depth", depth,
                        "depthOffset", offset,
                        "runIn", Map.of("type", "boolean"),
                        "heading", text(120),
                        "numberMap", Map.of("type", "array", "maxItems", 4, "items", JsonSchema.ordered(
                                "type", "object",
                                "additionalProperties", false,
                                "required", List.of("from", "to"),
                                "properties", JsonSchema.ordered("from", text(4), "to", text(4))))));
        Map<String, Object> bodyTitle = JsonSchema.ordered(
                "type", "object",
                "additionalProperties", false,
                "required", List.of("why", "pattern"),
                "properties", JsonSchema.ordered("why", text(MAX_TEXT), "pattern", text(MAX_PATTERN)));
        Map<String, Object> pageLabels = Map.of("anyOf", List.of(
                JsonSchema.ordered(
                        "type", "object",
                        "additionalProperties", false,
                        "required", List.of("chapterKey", "chapterHeading", "appendixHeading"),
                        "properties", JsonSchema.ordered("chapterKey", text(MAX_PATTERN), "chapterHeading", text(60),
                                "appendixHeading", text(60))),
                Map.of("type", "null")));
        return new JsonSchema("extraction_profile_structure", JsonSchema.ordered(
                "type", "object",
                "additionalProperties", false,
                "required", List.of("description", "headings", "bodyTitles", "unnumberedTitles", "prefixSequence",
                        "pageLabels"),
                "properties", JsonSchema.ordered(
                        "description", text(MAX_TEXT),
                        "headings", Map.of("type", "array", "minItems", 1, "maxItems", MAX_RULES, "items", rule),
                        "bodyTitles", Map.of("type", "array", "maxItems", MAX_BODY_TITLES, "items", bodyTitle),
                        "unnumberedTitles", Map.of("type", "string", "enum", List.of("HEADING", "BODY")),
                        "prefixSequence", Map.of("type", "boolean"),
                        "pageLabels", pageLabels)));
    }

    /**
     * Fingerprint of everything the model is asked: the prompts, the format reference and the
     * schema. Recorded on every proposal, so proposals made under different prompts are told apart.
     */
    public static String version() {
        return PromptVersion.of(SYSTEM_PROMPT, FORMAT, FIRST_MESSAGE, REPAIR_MESSAGE, ROUND_MESSAGE, schema().schema());
    }

    // ---------------------------------------------------------------- rendering

    /** One line per document. */
    static String feedback(List<StructureFeedback> documents) {
        if (documents.isEmpty()) {
            return "(none)";
        }
        return documents.stream().map(f -> {
            StringBuilder b = new StringBuilder("- ").append(oneLine(f.filename())).append(": score ")
                    .append(number(f.score()));
            if (f.agreement() != null) {
                b.append(", outline agreement ").append(number(f.agreement()));
            }
            b.append(", ").append(f.sections()).append(" sections (").append(f.numberedSections()).append(" numbered)");
            if (f.outOfSequence() > 0) {
                b.append(", ").append(f.outOfSequence()).append(" numbers out of sequence");
            }
            if (f.emptySections() > 0) {
                b.append(", ").append(f.emptySections()).append(" empty headings such as ")
                        .append(f.emptyHeadings().stream().map(h -> "\"" + oneLine(h) + "\"")
                                .collect(Collectors.joining(", ")));
            }
            b.append("; the largest section");
            if (f.largestHeading() != null) {
                b.append(" \"").append(oneLine(f.largestHeading())).append("\"");
            } else {
                b.append(" (text before any heading)");
            }
            b.append(" holds ").append(percent(f.largestShare())).append(" of the text");
            return b.toString();
        }).collect(Collectors.joining("\n"));
    }

    static String shapes(List<HeadingSamples.Shape> shapes) {
        if (shapes.isEmpty()) {
            return "(none)";
        }
        return shapes.stream().map(s -> "- %s: %d titles, %d paragraphs; e.g. %s".formatted(s.shape(), s.titles(),
                        s.paragraphs(), s.examples().stream().map(e -> "\"" + oneLine(e) + "\"")
                                .collect(Collectors.joining(" | "))))
                .collect(Collectors.joining("\n"));
    }

    static String samples(List<HeadingSamples.Sample> samples) {
        if (samples.isEmpty()) {
            return "(none)";
        }
        return samples.stream().map(s -> "%s %s %s p.%d (%s): %s".formatted(s.found() ? "[found]" : "[missed]",
                        s.source(), oneLine(s.document()), s.page(), s.shape(), oneLine(s.text())))
                .collect(Collectors.joining("\n"));
    }

    private static Map<String, Object> text(int maxLength) {
        return Map.of("type", "string", "maxLength", maxLength);
    }

    private static String oneLine(String s) {
        return s.replaceAll("\\s+", " ").strip();
    }

    private static String number(double d) {
        return String.format(Locale.ROOT, "%.3f", d);
    }

    private static String percent(double share) {
        return String.format(Locale.ROOT, "%.0f%%", share * 100);
    }

    private static String load(String resource) {
        try (InputStream in = ProfileGenerationPrompt.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("The classpath has no " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + resource, e);
        }
    }
}
