package net.peaxy.gata.intake.learning.induction;

import java.util.List;

/**
 * A heading rule induction found evidence for, with the choices the search may still make about it.
 *
 * @param template      the numbering scheme, with what the data fixed (keyword case, number kinds, parts)
 * @param paragraphs    the suggested start: also a run-in heading in paragraphs, when at least
 *                      {@link RuleInducer#PARAGRAPH_SHARE} of its matches are paragraphs
 * @param depths        the depths (or depth offsets) worth trying, the suggested one first
 * @param matches       candidates the template covers
 * @param support       matches as a share of all candidates
 * @param sequenceShare share of matches that continue their previous sibling
 * @param paragraphShare share of matches that are paragraphs
 * @param examples      up to three matched texts, for the YAML comment and the report
 */
public record RuleOption(NumberingTemplate template, boolean paragraphs, List<Integer> depths, int matches,
                         double support, double sequenceShare, double paragraphShare, List<String> examples) {

    public RuleOption {
        depths = List.copyOf(depths);
        examples = List.copyOf(examples);
        if (depths.isEmpty()) {
            throw new IllegalArgumentException("A rule option needs at least one depth");
        }
    }

    /** The depth the search starts from. */
    public int depth() {
        return depths.getFirst();
    }
}
