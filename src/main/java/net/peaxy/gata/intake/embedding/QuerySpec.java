package net.peaxy.gata.intake.embedding;

import net.peaxy.gata.intake.common.util.Hashes;

/**
 * How a search query becomes model input: the space's template (the model's format) filled with an
 * instruction (the collection's task). Qwen3-Embedding uses
 * {@code "Instruct: {instruction}\nQuery:{query}"} on queries and nothing on documents.
 *
 * <p>The template belongs to the embedding space and the instruction to the project, so a
 * maintenance-manual collection and a contracts collection share one space with different
 * instructions. GATA-CHAT builds every query from the {@code QuerySpec} in its release and logs
 * {@link #sha256()} with it.
 *
 * @param template    holds {@code {query}} once and {@code {instruction}} at most once; a model
 *                    without instructions uses {@code {query}} alone
 * @param instruction one sentence describing the task; ignored when the template has no {@code {instruction}}
 */
public record QuerySpec(String template, String instruction) {

    public static final String QUERY = "{query}";
    public static final String INSTRUCTION = "{instruction}";

    public QuerySpec {
        checkTemplate(template);
        if (instruction == null) {
            throw new IllegalArgumentException("The query instruction must not be null; use \"\" for none");
        }
        instruction = instruction.strip();
        if (instruction.contains(QUERY) || instruction.contains(INSTRUCTION)) {
            throw new IllegalArgumentException("The query instruction must not contain " + QUERY + " or " + INSTRUCTION);
        }
        if (instruction.isEmpty() && template.contains(INSTRUCTION)) {
            throw new IllegalArgumentException("The query template has " + INSTRUCTION + " but the instruction is empty");
        }
    }

    public static void checkTemplate(String template) {
        if (template == null || EmbeddingSpec.occurrences(template, QUERY) != 1) {
            throw new IllegalArgumentException("The query template must contain " + QUERY + " exactly once");
        }
        if (EmbeddingSpec.occurrences(template, INSTRUCTION) > 1) {
            throw new IllegalArgumentException("The query template must contain " + INSTRUCTION + " at most once");
        }
    }

    /**
     * The instruction goes in first and the query last, so a query that happens to contain
     * "{instruction}" stays literal text: user input is never scanned for placeholders.
     */
    public String apply(String query) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("The query is blank");
        }
        return template.replace(INSTRUCTION, instruction).replace(QUERY, query);
    }

    /**
     * Identifies the exact query input format: template and instruction, separated by a NUL so
     * ("ab", "c") and ("a", "bc") differ.
     */
    public String sha256() {
        return Hashes.sha256Hex(template + '\u0000' + instruction);
    }

    /** Hash of an instruction alone, as stored in gata_project_query_instructions. */
    public static String instructionSha256(String instruction) {
        return Hashes.sha256Hex(instruction.strip());
    }
}
