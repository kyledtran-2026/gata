package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.extraction.structure.DocumentConventions;
import net.peaxy.gata.intake.extraction.structure.LineRole;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.extraction.structure.TextRules;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;

/**
 * {@link DocumentConventions} driven by an {@link ExtractionProfile}. Every document family is a
 * profile file read by this one class, so adding a family means writing YAML, not Java.
 *
 * <p>Title blocks go through the shared rules ({@link TextRules}: noise, admonition labels,
 * continuation titles, captions), then the profile's heading rules in order, then its body-title
 * patterns, and are finally headings or body text as {@code unnumberedTitles} says. Paragraphs go
 * through the heading rules that apply to paragraphs (run-in headings), then admonitions. Table
 * column names come from the profile's {@code tables.columnNames}.
 */
public final class PatternConventions implements DocumentConventions {

    private final ExtractionProfile profile;
    private final ExtractionProfile.Structure rules;

    public PatternConventions(ExtractionProfile profile) {
        this.profile = profile;
        this.rules = profile.structure();
    }

    public ExtractionProfile profile() {
        return profile;
    }

    @Override
    public String name() {
        return profile.name();
    }

    @Override
    public LineRole classifyTitle(String text) {
        Optional<LineRole> shared = TextRules.noise(text)
                .or(() -> profileNoise(text))
                .or(() -> admonition(text))
                .or(() -> TextRules.continuation(text))
                .or(() -> TextRules.captionLine(text));
        if (shared.isPresent()) {
            return shared.get();
        }
        Optional<LineRole> heading = heading(text, ExtractionProfile.Source.TITLE);
        if (heading.isPresent()) {
            return heading.get();
        }
        if (rules.bodyTitles().stream().anyMatch(p -> p.matcher(text).find())) {
            return LineRole.BODY;
        }
        return rules.unnumberedTitles() == ExtractionProfile.UnnumberedTitles.BODY ? LineRole.BODY : TextRules.titledOrBody(text);
    }

    @Override
    public LineRole classifyParagraph(String text) {
        return heading(text, ExtractionProfile.Source.PARAGRAPH)
                .or(() -> admonition(text))
                .orElse(LineRole.BODY);
    }

    @Override
    public @Nullable String chapterKeyOfPageLabel(String pageLabel) {
        if (rules.pageLabels() == null) {
            return null;
        }
        Matcher m = rules.pageLabels().chapterKey().matcher(pageLabel);
        return m.matches() ? normalizeKey(m.group("key")) : null;
    }

    @Override
    public LineRole.Heading chapterHeading(String chapterKey) {
        boolean digits = Character.isDigit(chapterKey.charAt(0));
        ExtractionProfile.PageLabelRules labels = rules.pageLabels();
        String template = labels == null ? (digits ? "CHAPTER {key}" : "APPENDIX {key}")
                : (digits ? labels.chapterHeading() : labels.appendixHeading());
        return new LineRole.Heading(digits ? SectionKind.CHAPTER : SectionKind.APPENDIX, 1, chapterKey,
                template.replace("{key}", chapterKey).strip(), "");
    }

    /**
     * With {@code prefixSequence}, a numbered heading may stay in the open chapter or start the next
     * one ("7-1" after "6-12"); appendix and foldout prefixes may follow anything. Without it every
     * numbered heading is accepted.
     */
    @Override
    public boolean acceptsNumberPrefix(@Nullable String currentPrefix, String candidatePrefix) {
        if (!rules.prefixSequence() || currentPrefix == null || currentPrefix.equals(candidatePrefix)) {
            return true;
        }
        boolean currentDigits = Character.isDigit(currentPrefix.charAt(0));
        boolean candidateDigits = Character.isDigit(candidatePrefix.charAt(0));
        if (currentDigits && candidateDigits) {
            return Integer.parseInt(candidatePrefix) == Integer.parseInt(currentPrefix) + 1;
        }
        return !candidateDigits;
    }

    @Override
    public Map<String, String> columnNames() {
        return profile.tables().columnNames();
    }

    // ---------------------------------------------------------------- rules

    private Optional<LineRole> heading(String text, ExtractionProfile.Source source) {
        for (ExtractionProfile.HeadingRule rule : rules.headings()) {
            if (!rule.in().contains(source)) {
                continue;
            }
            Matcher m = rule.pattern().matcher(text);
            if (!m.matches()) {
                continue;
            }
            LineRole.Heading h = toHeading(rule, m);
            if (h != null) {
                return Optional.of(h);
            }
        }
        return Optional.empty();
    }

    private static LineRole.@Nullable Heading toHeading(ExtractionProfile.HeadingRule rule, Matcher m) {
        String number = group(m, "number");
        if (number != null) {
            number = rule.numberMap().getOrDefault(number, number);
        }
        String title;
        String runIn = "";
        if (rule.runIn()) {
            String[] split = TextRules.splitRunIn(group(m, "rest") == null ? "" : group(m, "rest"));
            title = split[0];
            runIn = split[1];
        } else {
            String t = group(m, "title");
            title = t == null ? "" : t.strip().replaceAll("\\.$", "").strip();
            if (title.length() > TextRules.MAX_TITLE_LENGTH) {
                return null; // a paragraph that happens to match; real headings are short
            }
        }
        int depth = rule.depth() != null ? rule.depth()
                : rule.depthOffset() + Optional.ofNullable(group(m, "parts")).map(p -> p.split("\\.").length).orElse(1);
        String heading = rule.heading()
                .replace("{number}", number == null ? "" : number)
                .replace("{title}", title)
                .replaceAll("\\s+", " ")
                .strip();
        return new LineRole.Heading(rule.kind(), depth, number, heading, runIn);
    }

    private Optional<LineRole> admonition(String text) {
        return TextRules.admonition(text)
                .filter(r -> r instanceof LineRole.Admonition a && rules.admonitions().contains(a.kind()));
    }

    private Optional<LineRole> profileNoise(String text) {
        return rules.noise().stream().anyMatch(p -> p.matcher(text).matches())
                ? Optional.of(new LineRole.Noise("profile noise"))
                : Optional.empty();
    }

    private static @Nullable String group(Matcher m, String name) {
        try {
            return m.group(name);
        } catch (IllegalArgumentException e) {
            return null; // the pattern has no such group
        }
    }

    /** "06" and "6" are the same chapter. */
    private static String normalizeKey(String key) {
        return Character.isDigit(key.charAt(0)) ? String.valueOf(Integer.parseInt(key)) : key;
    }
}
