package local.kdt.gata.questions;

import local.kdt.gata.questions.profile.QuestionProfile;

import java.util.stream.Collectors;

/**
 * The fixed part of the question prompt: the rules every project shares. A project's
 * {@link QuestionProfile} supplies only the audience and example questions.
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
 *
 * <p>The user prompt and the response schema are added with the generator (step 60).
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
}
