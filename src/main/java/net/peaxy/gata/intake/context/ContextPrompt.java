package net.peaxy.gata.intake.context;

import net.peaxy.gata.intake.llm.JsonSchema;
import net.peaxy.gata.intake.llm.PromptVersion;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the chat model is asked for a chunk's context line, and the checks on its answer.
 *
 * <p>The line is embedded with the chunk, so a wrong value in it would be found by searches as if
 * the manual said it. The model is told to use only what it is shown, and an answer with a number
 * that is not in the heading path, the section's opening, or the chunk is rejected.
 */
public final class ContextPrompt {

    static final String SYSTEM = """
            You write one sentence that places a passage of a technical manual in its document, so \
            that a search finds the passage even when its own words do not say what it is about. \
            The sentence is placed in front of the passage.

            Rules:
            - One sentence of at most 40 words.
            - Say what the passage is part of: the equipment, system, or component; the procedure \
            or topic; and which part of it, such as "steps 8 to 14 of", "the inspection checks of", \
            or "the troubleshooting entries for".
            - Use only what the heading path, the opening of the section, and the passage state. \
            Add no values, part numbers, or names that are not in them.
            - Do not copy the heading path word for word, and do not list the passage's details.
            - Write the sentence only, with no preamble.""";

    static final int MIN_CHARS = 20;
    static final int MAX_CHARS = 400;

    static JsonSchema schema() {
        return new JsonSchema("context_line", Map.of(
                "type", "object",
                "properties", Map.of("context", Map.of("type", "string", "minLength", MIN_CHARS, "maxLength", MAX_CHARS)),
                "required", List.of("context"),
                "additionalProperties", false));
    }

    /** The model's answer. */
    public record Answer(String context) {
    }

    /** Changes exactly when the system prompt, the message format, or the schema changes. */
    public static final String VERSION = PromptVersion.of(SYSTEM, user("h", "o", "t"), schema().schema());

    private static final Pattern SPACES = Pattern.compile("\\s+");
    /** A number as written in a manual: "8", "14", "6-4.3", "35", "1/4", "0.025". */
    private static final Pattern NUMBER = Pattern.compile("\\d+(?:[.,/-]\\d+)*");

    private ContextPrompt() {
    }

    /**
     * @param header  the chunk's header without a context line: document line and heading path
     * @param opening the start of the chunk's section when the chunk does not open it, else null
     */
    static String user(String header, @Nullable String opening, String text) {
        return """
                Heading path:
                %s

                Opening of the section:
                %s

                Passage:
                %s
                """.formatted(header, opening == null || opening.isBlank() ? "(the passage opens the section)" : opening,
                text);
    }

    /**
     * The line as stored: one line, whitespace collapsed, surrounding quotes removed.
     *
     * @return the line, or null with the reason in {@code problem[0]}
     */
    static @Nullable String clean(@Nullable String answer, String header, @Nullable String opening, String text,
                                  String[] problem) {
        if (answer == null) {
            problem[0] = "no context line";
            return null;
        }
        String line = SPACES.matcher(answer).replaceAll(" ").strip();
        if (line.length() >= 2 && (line.startsWith("\"") && line.endsWith("\"") || line.startsWith("“") && line.endsWith("”"))) {
            line = line.substring(1, line.length() - 1).strip();
        }
        if (line.length() < MIN_CHARS || line.length() > MAX_CHARS) {
            problem[0] = "context line of " + line.length() + " characters, outside " + MIN_CHARS + " to " + MAX_CHARS;
            return null;
        }
        String shown = header + "\n" + (opening == null ? "" : opening) + "\n" + text;
        Matcher m = NUMBER.matcher(line);
        while (m.find()) {
            if (!containsNumber(shown, m.group())) {
                problem[0] = "context line has a number the passage does not: " + m.group();
                return null;
            }
        }
        return line;
    }

    /**
     * Whether the number occurs in the text, not as part of a longer number: "8" is in "8. Remove"
     * and "(8)", not in "18" or "80".
     */
    static boolean containsNumber(String text, String number) {
        return Pattern.compile("(?<!\\d)" + Pattern.quote(number) + "(?!\\d)").matcher(text).find();
    }
}
