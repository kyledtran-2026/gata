package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.structure.LetterSpacing;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code gata.text-repair.letter-spacing.*}: the letter-spacing repair of step 400.
 *
 * <p>The thresholds are checked when the application starts ({@link LetterSpacing.Settings}), so a
 * share above 1 or a join limit below 2 stops startup rather than every step 400.
 *
 * @param enabled       false leaves letter-spaced text as printed
 * @param fragmentShare share of a text's words that must be fragments for it to count as letter-spaced
 * @param minWords      fewest words a text needs to count as letter-spaced on its own
 * @param maxJoin       most pieces joined into one word
 * @param minStandalone fewest letters an unknown piece needs to stay a word of its own
 * @param documentShare share of a document's longer texts that must be letter-spaced for every text
 *                      with a fragment to be repaired
 */
@ConfigurationProperties("gata.text-repair.letter-spacing")
public record LetterSpacingProperties(@DefaultValue("true") boolean enabled,
                                      @DefaultValue("0.25") double fragmentShare,
                                      @DefaultValue("8") int minWords,
                                      @DefaultValue("10") int maxJoin,
                                      @DefaultValue("4") int minStandalone,
                                      @DefaultValue("0.3") double documentShare) {

    public LetterSpacingProperties {
        new LetterSpacing.Settings(fragmentShare, minWords, maxJoin, minStandalone, documentShare);
    }

    public LetterSpacing.Settings settings() {
        return new LetterSpacing.Settings(fragmentShare, minWords, maxJoin, minStandalone, documentShare);
    }
}
