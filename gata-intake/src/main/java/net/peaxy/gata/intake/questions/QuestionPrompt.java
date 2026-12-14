package net.peaxy.gata.intake.questions;

import net.peaxy.gata.intake.chunking.ChunkKind;
import net.peaxy.gata.intake.llm.JsonSchema;
import net.peaxy.gata.intake.llm.PromptVersion;
import net.peaxy.gata.intake.questions.profile.QuestionProfile;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The fixed part of the question prompt: the rules every project shares, the user prompt, and the
 * response schema. A project's {@link QuestionProfile} supplies only the audience and example questions.
 *
 * <p>The rules are not configurable because each protects retrieval:
 * <ul>
 * <li>answered by the passage: a question about something the passage does not state matches user
 *     queries the chunk cannot answer, and pulls it into results;</li>
 * <li>readable without the passage, no pronouns: the question is embedded alone, and "how is it
 *     reset?" matches every reset procedure in the collection;</li>
 * <li>one question per fact: near-duplicates add index entries without adding reach;</li>
 * <li>most likely first: a release that keeps the first N per chunk keeps the best N;</li>
 * <li>questions only: answers would be model text stored next to source text, unreviewed.</li>
 * </ul>
 */
public final class QuestionPrompt {

    /** First {@code %s}: the audience. Second: the examples block, or nothing. */
    static final String SYSTEM_PROMPT = """
            You write the questions people ask when they look up information in a collection of \
            documents. You are given one passage from a document. Write questions that this passage answers.

            Who asks, and what they ask about:
            %s

            Rules:
            - Every question must be answered by the passage itself. Do not ask about anything the \
            passage does not state.
            - Write each question so it can be understood without the passage: name the subject, such \
            as the system, component, procedure, party, agreement, clause, or condition. Never use \
            pronouns such as "it", "this", or "they".
            - Cover each distinct fact, step, condition, limit, obligation, or warning in the passage \
            once. Do not repeat a question in other words.
            - Vary the length and form. Use the passage's own terms, codes, and numbers in some \
            questions and everyday wording in others.
            - Write words whole even where the passage splits them across a line ("mainte nance").
            - Put the questions the people described above are most likely to ask first.
            - Write questions only, no answers.
            - Write fewer questions than asked for when the passage does not support more.
            %s""";

    /** Added when the profile has examples. They are about other passages; the model is told not to copy them. */
    static final String EXAMPLES = """

            Examples of how these people word questions (about other passages; do not copy them):
            %s
            """;

    /**
     * The chunk as it is embedded: its header (document line and section breadcrumb) tells the
     * model which equipment or agreement the passage is about, so questions can name it even when
     * the passage itself only says "the platform" or "the Supplier". The passage is fenced, so a
     * passage that ends in an instruction-like sentence is still read as text.
     */
    static final String USER_PROMPT = """
            Where the passage comes from:
            %s

            Content: %s

            Passage:
            <<<
            %s
            >>>

            Write up to %d questions that this passage answers.
            """;

    /** Shortest question kept; anything shorter is a fragment ("Torque?"). */
    public static final int MIN_QUESTION_CHARS = 10;
    /** Longest question the schema allows; a question is a sentence, and the limit also ends a repetition loop. */
    public static final int MAX_QUESTION_CHARS = 300;

    private static final String NOT_GIVEN = "(not given)";

    private QuestionPrompt() {
    }

    /**
     * The system prompt for a profile. The audience and examples are passed as format arguments,
     * never as the format, so a "%" in a profile's text is printed as written.
     */
    public static String system(QuestionProfile profile) {
        String examples = profile.examples().isEmpty() ? "" : EXAMPLES.formatted(
                profile.examples().stream().map(e -> "- " + e).collect(Collectors.joining("\n")));
        return SYSTEM_PROMPT.formatted(profile.audience(), examples);
    }

    /** The user prompt for one chunk. */
    public static String user(String header, ChunkKind kind, String text, int perChunk) {
        return USER_PROMPT.formatted(header == null || header.isBlank() ? NOT_GIVEN : header.strip(),
                describe(kind), text.strip(), perChunk);
    }

    /**
     * The response schema. {@code maxItems} is the requested count, so the server's grammar stops
     * the list there; a null count leaves it out, which is the shape the prompt version is taken from.
     */
    public static JsonSchema schema(@Nullable Integer perChunk) {
        Map<String, Object> array = new LinkedHashMap<>();
        array.put("type", "array");
        array.put("minItems", 1);
        if (perChunk != null) {
            array.put("maxItems", perChunk);
        }
        array.put("items", Map.of("type", "string", "minLength", MIN_QUESTION_CHARS, "maxLength", MAX_QUESTION_CHARS));
        return new JsonSchema("hypothetical_questions", Map.of(
                "type", "object",
                "additionalProperties", false,
                "required", List.of("questions"),
                "properties", Map.of("questions", Collections.unmodifiableMap(array))));
    }

    /**
     * Fingerprint of everything the model is asked, for one profile: the fixed prompts, the schema
     * without its count, and the profile's audience and examples. A set made under another version
     * is stale. The count is stored on each set instead, so changing {@code perChunk} trims or
     * regenerates sets without calling them stale.
     */
    public static String version(QuestionProfile profile) {
        return PromptVersion.of(SYSTEM_PROMPT, EXAMPLES, USER_PROMPT, schema(null).schema(),
                profile.audience(), profile.examples());
    }

    /** What the chunk holds, in words the model can use; the enum names mean nothing to it. */
    static String describe(ChunkKind kind) {
        return switch (kind) {
            case TEXT -> "text from the document";
            case FIGURE -> "a figure: its caption and a description of the image";
            case TABLE_DESCRIPTION -> "a description of a table: what it lists and what its columns mean";
            case TABLE_ROWS -> "rows of a table, with the table's name and columns";
            case DRAWING -> "a drawing and the values in its table";
        };
    }
}
