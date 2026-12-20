package net.peaxy.gata.intake.learning.llm;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * The chat model's answer: a profile's structure as the fields of {@link ProfileGenerationPrompt#schema()},
 * which the model server enforces while generating. The keys and every enumerated value are fixed
 * by the schema, so only patterns, templates and reasons are free text, and those are what
 * {@code ProfileParser} checks.
 *
 * <p>Fields are declared in schema order. Each reason comes before what it explains: the server
 * generates properties in schema order, so the model has stated why before it writes the pattern.
 *
 * @param description one sentence on the document family, the profile's description
 * @param pageLabels  null when the pages carry plain page numbers
 */
public record ProfileAnswer(String description, List<Rule> headings, List<BodyTitle> bodyTitles,
                            String unnumberedTitles, boolean prefixSequence, @Nullable PageLabels pageLabels) {

    public ProfileAnswer {
        headings = headings == null ? List.of() : List.copyOf(headings);
        bodyTitles = bodyTitles == null ? List.of() : List.copyOf(bodyTitles);
    }

    /**
     * One heading rule.
     *
     * @param why         what in the samples the rule is for, with an example
     * @param in          TITLE, PARAGRAPH, or both
     * @param depth       fixed depth; null when the depth comes from the number's parts
     * @param depthOffset added to the count of the number's parts; null with a fixed depth
     * @param heading     template with {number} and {title}; empty unless CHAPTER, APPENDIX or SECTION
     */
    public record Rule(String name, String why, String kind, List<String> in, String pattern, @Nullable Integer depth,
                       @Nullable Integer depthOffset, boolean runIn, String heading, List<NumberMapping> numberMap) {

        public Rule {
            in = in == null ? List.of() : List.copyOf(in);
            numberMap = numberMap == null ? List.of() : List.copyOf(numberMap);
        }
    }

    /** A character of a number the parser misreads, and what it stands for ("0" for the letter "O"). */
    public record NumberMapping(String from, String to) {
    }

    /** @param why what titles the pattern keeps as body text, with an example */
    public record BodyTitle(String why, String pattern) {
    }

    public record PageLabels(String chapterKey, String chapterHeading, String appendixHeading) {
    }
}
