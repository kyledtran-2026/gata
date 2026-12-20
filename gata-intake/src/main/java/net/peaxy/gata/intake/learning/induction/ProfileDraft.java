package net.peaxy.gata.intake.learning.induction;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfile;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.ChapterDash;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.Decimal;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.KeywordNumber;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.LetterDash;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.Parenthesized;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A profile being induced: the rules chosen so far and the structure settings. Immutable; the
 * search derives variants with the {@code with} methods and keeps the best.
 *
 * <p>{@link #tree()} is the YAML tree {@code ProfileParser} reads, and the one
 * {@link ProfileYamlWriter} writes, so the profile scored during the search is exactly the profile
 * proposed.
 *
 * @param rules    in the order a profile lists them: keywords (chapter, appendix, part, article,
 *                 section), then chapter-dash, letter-dash, decimal and parenthesized numbers, so a
 *                 more specific rule is tried before a more general one
 * @param chunking copied from the closest existing profile, unchanged
 */
public record ProfileDraft(String name, String description, List<DraftRule> rules,
                           RuleInducer.@Nullable BodyTitles bodyTitles,
                           ExtractionProfile.UnnumberedTitles unnumberedTitles, boolean prefixSequence,
                           RuleInducer.@Nullable PageLabels pageLabels, Map<String, Object> chunking) {

    /**
     * A chosen rule: an option with the parameters the search settled on.
     *
     * @param paragraphs also a run-in heading in paragraphs
     * @param depth      the depth, or the depth offset for templates whose depth comes from their parts
     */
    public record DraftRule(RuleOption option, boolean paragraphs, int depth) {

        public Map<String, Object> tree() {
            return option.template().rule(paragraphs, depth);
        }
    }

    public ProfileDraft {
        rules = rules.stream().sorted(Comparator.comparingInt(r -> rank(r.option().template()))).toList();
        chunking = Collections.unmodifiableMap(new LinkedHashMap<>(chunking)); // immutable, key order kept
    }

    /** A profile with no heading rules: every title is an unnumbered heading. Where the search starts. */
    public static ProfileDraft start(String name, String description, Map<String, Object> chunking) {
        return new ProfileDraft(name, description, List.of(), null, ExtractionProfile.UnnumberedTitles.HEADING, false,
                null, chunking);
    }

    /** The draft with the rule added, or replacing the rule of the same option. */
    public ProfileDraft withRule(DraftRule rule) {
        List<DraftRule> next = new ArrayList<>(rules.stream().filter(r -> !r.option().equals(rule.option())).toList());
        next.add(rule);
        return new ProfileDraft(name, description, next, bodyTitles, unnumberedTitles, prefixSequence, pageLabels, chunking);
    }

    public ProfileDraft withBodyTitles(RuleInducer.@Nullable BodyTitles titles) {
        return new ProfileDraft(name, description, rules, titles, unnumberedTitles, prefixSequence, pageLabels, chunking);
    }

    public ProfileDraft withUnnumberedTitles(ExtractionProfile.UnnumberedTitles titles) {
        return new ProfileDraft(name, description, rules, bodyTitles, titles, prefixSequence, pageLabels, chunking);
    }

    public ProfileDraft withPrefixSequence(boolean on) {
        return new ProfileDraft(name, description, rules, bodyTitles, unnumberedTitles, on, pageLabels, chunking);
    }

    public ProfileDraft withPageLabels(RuleInducer.@Nullable PageLabels labels) {
        return new ProfileDraft(name, description, rules, bodyTitles, unnumberedTitles, prefixSequence, labels, chunking);
    }

    /** The profile as the YAML tree ProfileParser reads; keys in the order the built-in profiles use. */
    public Map<String, Object> tree() {
        Map<String, Object> structure = new LinkedHashMap<>();
        structure.put("headings", rules.stream().map(DraftRule::tree).toList());
        if (bodyTitles != null) {
            structure.put("bodyTitles", List.of(bodyTitles.pattern()));
        }
        structure.put("unnumberedTitles", unnumberedTitles.name());
        if (prefixSequence) {
            structure.put("numbering", Map.of("prefixSequence", true));
        }
        if (pageLabels != null) {
            Map<String, Object> labels = new LinkedHashMap<>();
            labels.put("chapterKey", pageLabels.chapterKey());
            labels.put("chapterHeading", pageLabels.chapterHeading());
            labels.put("appendixHeading", pageLabels.appendixHeading());
            structure.put("pageLabels", labels);
        }
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("name", name);
        profile.put("description", description);
        profile.put("structure", structure);
        profile.put("chunking", chunking);
        return profile;
    }

    /** A rule's place in the profile; first match wins, so specific schemes come before general ones. */
    static int rank(NumberingTemplate t) {
        return switch (t) {
            case KeywordNumber k -> switch (k.keyword()) {
                case CHAPTER -> 0;
                case APPENDIX -> 1;
                case PART -> 2;
                case ARTICLE -> 3;
                case SECTION -> 4;
            };
            case ChapterDash c -> 5;
            case LetterDash l -> 6;
            case Decimal d -> 7;
            case Parenthesized p -> p.letters() ? 8 : 9;
        };
    }
}
