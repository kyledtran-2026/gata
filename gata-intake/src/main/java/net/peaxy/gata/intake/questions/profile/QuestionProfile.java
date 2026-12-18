package net.peaxy.gata.intake.questions.profile;

import net.peaxy.gata.intake.questions.QuestionPrompt;

import java.util.List;
import java.util.Objects;

/**
 * Who asks a project's questions, for hypothetical question generation (step 600). Written in YAML
 * (see {@code question-profiles/*.yaml}), checked by {@link QuestionProfileParser}, and stored in
 * {@code gata_question_profiles}.
 *
 * <p>A profile describes people, not output. The rules that keep questions grounded in the
 * passage, readable without it, and in the format the parser expects are fixed in
 * {@link QuestionPrompt}, so no profile can turn them off.
 *
 * @param name        identifier, unique per owner: lowercase letters, digits, ".", "_", "-"
 * @param description which collections the profile is for, shown when choosing one; may be empty
 * @param audience    who the users are, what they look up, and how they word it
 * @param examples    up to {@link #MAX_EXAMPLES} questions as those users write them, about any document;
 *                    they set the wording, which a description does less well
 */
public record QuestionProfile(String name, String description, String audience, List<String> examples) {

    /** A paragraph, not a document: longer text dilutes the rules that follow it in the prompt. */
    public static final int MAX_AUDIENCE_CHARS = 1500;
    /** A few examples show style; many push the model toward copying them. */
    public static final int MAX_EXAMPLES = 5;
    /** Same bound as a generated question, so an example never shows a longer form than the model may write. */
    public static final int MAX_EXAMPLE_CHARS = 300;
    public static final int MAX_DESCRIPTION_CHARS = 500;

    public QuestionProfile {
        Objects.requireNonNull(name, "name");
        description = description == null ? "" : description.strip();
        Objects.requireNonNull(audience, "audience");
        audience = audience.strip();
        examples = examples == null ? List.of() : List.copyOf(examples);
    }

    /** The system prompt step 600 sends for this profile. */
    public String systemPrompt() {
        return QuestionPrompt.system(this);
    }
}
