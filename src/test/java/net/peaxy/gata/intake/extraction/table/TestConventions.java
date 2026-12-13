package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.structure.DocumentConventions;
import net.peaxy.gata.intake.extraction.structure.LineRole;
import net.peaxy.gata.intake.extraction.structure.TextRules;
import org.jspecify.annotations.Nullable;

/**
 * Only the rules every profile shares: titles are headings unless they are captions, labels, or
 * noise, and paragraphs are body text. Table handling does not depend on numbering, so table tests
 * do not load a profile.
 */
final class TestConventions implements DocumentConventions {

    static final TestConventions INSTANCE = new TestConventions();

    private TestConventions() {
    }

    @Override
    public String name() {
        return "test";
    }

    @Override
    public LineRole classifyTitle(String text) {
        return TextRules.sharedTitleRules(text).orElseGet(() -> TextRules.titledOrBody(text));
    }

    @Override
    public LineRole classifyParagraph(String text) {
        return TextRules.noise(text).or(() -> TextRules.admonition(text)).orElse(LineRole.BODY);
    }

    @Override
    public @Nullable String chapterKeyOfPageLabel(String pageLabel) {
        return null;
    }

    @Override
    public LineRole.Heading chapterHeading(String chapterKey) {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean acceptsNumberPrefix(@Nullable String currentPrefix, String candidatePrefix) {
        return true;
    }
}
