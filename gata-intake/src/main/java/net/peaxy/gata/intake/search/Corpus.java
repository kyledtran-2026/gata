package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import net.peaxy.gata.intake.baseline.BaselineLevel;
import org.jspecify.annotations.Nullable;

/**
 * Which index of the projects' documents a search reads. {@link #ENRICHED} is the live one, which a
 * search reads unless its request names another; the others are the baselines built to measure it
 * (claude/baseline-search-plan.md).
 */
@Catalogued(name = "searchCorpus", description = "Which index of the projects' documents a search reads.")
public enum Corpus implements CodedValue {

    ENRICHED("Enriched", "The live index, with everything GATA adds; the default.", null),
    SIMPLE("Simple RAG", "The baseline of the parser's text in fixed-size chunks.", BaselineLevel.SIMPLE),
    STRUCTURE("Structure only", "The baseline of GATA's structure without model output.", BaselineLevel.STRUCTURE);

    private final String label;
    private final String description;
    private final @Nullable BaselineLevel level;

    Corpus(String label, String description, @Nullable BaselineLevel level) {
        this.label = label;
        this.description = description;
        this.level = level;
    }

    /** The baseline to read; null for the live index. */
    public @Nullable BaselineLevel level() {
        return level;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public String label() {
        return label;
    }

    @Override
    public String description() {
        return description;
    }
}
