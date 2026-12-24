package net.peaxy.gata.intake.extraction.language;

import net.peaxy.gata.intake.extraction.profile.ContentLists;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileResolver;
import net.peaxy.gata.intake.extraction.structure.LanguageFilter;
import net.peaxy.gata.intake.extraction.structure.StructureBuilder;
import net.peaxy.gata.intake.extraction.structure.TextRepairInputs;
import net.peaxy.gata.intake.ingestion.step.RunContext;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.ingestion.step.StepHandler;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ContentListException;
import net.peaxy.gata.intake.objectstore.ObjectStoreException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Step {@code check_language} (215): fails a document that has nothing in its project's language,
 * such as a French manual uploaded to an English project, before a model works on it.
 *
 * <p>A step of its own, and a required one, because the model steps after it (300 to 320) are
 * optional: a failure there is recorded as skipped and the run goes on. It runs outside the model
 * steps' lane, so a document in the wrong project never takes a lane slot.
 *
 * <p><b>Same verdict as step 400.</b> The structure is built from the same content list, profile rules
 * and language filter as in steps 310 to 400, and the filter's own summary decides
 * ({@link LanguageFilter.Summary#documentInOtherLanguage()}). The text repairs run after the filter
 * and cannot change its summary, so their inputs are left out. Step 400 keeps its check for runs that
 * do not pass through this step: those whose step list is older, and those refreshed from a later step
 * after the project's language changed.
 *
 * <p>Nothing is stored, the profile chosen included: the first step that stores tables or chunks
 * records it. Every attempt therefore starts from nothing. A document in another language and a
 * missing or unreadable content list fail the step; an object store error is a Retry.
 */
@Component
public class LanguageCheckStepHandler implements StepHandler {

    private static final Logger LOG = LoggerFactory.getLogger(LanguageCheckStepHandler.class);

    static final Step STEP = Step.CHECK_LANGUAGE;

    private final ContentLists contentLists;
    private final ExtractionProfileResolver resolver;
    private final LanguageFilterSource languageFilters;

    public LanguageCheckStepHandler(ContentLists contentLists, ExtractionProfileResolver resolver,
                                    LanguageFilterSource languageFilters) {
        this.contentLists = contentLists;
        this.resolver = resolver;
        this.languageFilters = languageFilters;
    }

    @Override
    public Step step() {
        return STEP;
    }

    @Override
    public StepResult execute(RunContext ctx) {
        long start = System.nanoTime();
        ContentList list;
        try {
            Optional<ContentList> loaded = contentLists.load(ctx.runPrefix());
            if (loaded.isEmpty()) {
                return StepResult.fail("Content list not found under " + ctx.runPrefix());
            }
            list = loaded.get();
        } catch (ContentListException e) {
            return StepResult.fail("Content list is not readable: " + e.getMessage());
        } catch (ObjectStoreException | UncheckedIOException e) {
            return StepResult.retry("Reading the content list failed: " + e.getMessage());
        }

        ExtractionProfileResolver.Resolved resolved = resolver.forRun(ctx.runId(), list);
        LanguageFilter.Summary language = StructureBuilder.build(list, resolved.conventions(), TextRepairInputs.NONE,
                languageFilters.forRun(ctx.runId())).language();
        ProjectLanguage other = language.documentInOtherLanguage();
        if (other != null) {
            LOG.info("Run {}: {} is {}, its project is {}; stopped before the model steps", ctx.runId(),
                    ctx.originalFilename(), other.code(), language.project().code());
            return StepResult.fail("Document is " + other.code() + ", project is " + language.project().code());
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("language", language.details());
        details.put("durationMs", (System.nanoTime() - start) / 1_000_000);
        return StepResult.done(details);
    }
}
