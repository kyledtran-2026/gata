package net.peaxy.gata.intake.baseline;

import net.peaxy.gata.intake.baseline.BaselineRun.Profile;
import net.peaxy.gata.intake.chunking.ChunkSettings;
import net.peaxy.gata.intake.chunking.DocumentLine;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import net.peaxy.gata.intake.embedding.token.TokenCounter;
import net.peaxy.gata.intake.extraction.language.LanguageFilterSource;
import net.peaxy.gata.intake.extraction.language.ProjectLanguage;
import net.peaxy.gata.intake.extraction.profile.ContentLists;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileResolver;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileResolver.Resolved;
import net.peaxy.gata.intake.extraction.structure.StructureBuilder;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.ingestion.settings.DocumentSubjectRepository;
import net.peaxy.gata.intake.mineru.content.ContentList;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/**
 * Makes the chunks of a run's baseline levels from the parser output the run already has. Reads
 * only: nothing is parsed again, no model is called, and nothing is stored.
 */
@Component
public class BaselineIndexer {

    /** The run's structure without the chat model's text decisions, built once for both levels. */
    public record Source(BaselineRun run, Resolved resolved, StructuredDocument structure) {
    }

    /** A level's chunks and what they were made with. */
    public record Index(BaselineRecipe recipe, List<BaselineDraft> drafts) {
        public Index {
            drafts = List.copyOf(drafts);
        }
    }

    private final ContentLists contentLists;
    private final ExtractionProfileResolver profiles;
    private final ReviewedRepairInputs repairInputs;
    private final LanguageFilterSource languageFilters;
    private final DocumentSubjectRepository subjects;
    private final TokenCounter tokens;
    private final BaselineProperties props;

    public BaselineIndexer(ContentLists contentLists, ExtractionProfileResolver profiles,
                           ReviewedRepairInputs repairInputs, LanguageFilterSource languageFilters,
                           DocumentSubjectRepository subjects, TokenCounter tokens, BaselineProperties props) {
        this.contentLists = contentLists;
        this.profiles = profiles;
        this.repairInputs = repairInputs;
        this.languageFilters = languageFilters;
        this.subjects = subjects;
        this.tokens = tokens;
        this.props = props;
    }

    /** Builds the structure as step 400 does. SIMPLE needs it too, for its printed page labels. */
    public Source read(BaselineRun run) {
        ContentList list = required(contentLists.load(run.objectPrefix()), run);
        Resolved resolved = profiles.forRun(run.runId(), list);
        return new Source(run, resolved, StructureBuilder.build(list, resolved.conventions(),
                repairInputs.forDocument(run.documentId()), languageFilters.forRun(run.runId())));
    }

    public Index index(Source source, BaselineLevel level, EmbeddingSpace space) {
        return switch (level) {
            case SIMPLE -> simple(source, space);
            case STRUCTURE -> structure(source, space);
        };
    }

    /** What SIMPLE is made with in the space; needs no document, so a status can compare it. */
    public BaselineRecipe simpleRecipe(EmbeddingSpace space) {
        return BaselineRecipe.simple(simpleSettings(space));
    }

    private Index simple(Source source, EmbeddingSpace space) {
        BaselineRun run = source.run();
        ContentList original = required(contentLists.loadOriginal(run.objectPrefix()), run);
        SimpleChunker.Settings settings = simpleSettings(space);
        return new Index(BaselineRecipe.simple(settings), SimpleChunker.chunk(original, run.filename(),
                source.structure()::pageLabel, settings, tokens));
    }

    private Index structure(Source source, EmbeddingSpace space) {
        StructuredDocument doc = source.structure();
        ProjectLanguage other = doc.language().documentInOtherLanguage();
        if (other != null) {
            throw new IllegalStateException("Document is " + other.code() + ", project is "
                    + doc.language().project().code() + "; step 400 refuses it too");
        }
        var profile = source.resolved().profile();
        ChunkSettings settings = ChunkSettings.of(source.resolved().conventions().profile().chunking(),
                space.budget(tokens));
        return new Index(BaselineRecipe.structure(new Profile(profile.id(), profile.name(), profile.version())),
                StructureBaseline.chunk(doc, DocumentLine.of(doc, source.run().filename(),
                        subjects.find(source.run().documentId())), settings, tokens));
    }

    private SimpleChunker.Settings simpleSettings(EmbeddingSpace space) {
        return SimpleChunker.Settings.of(props.simple(), space.budget(tokens));
    }

    private static ContentList required(Optional<ContentList> list, BaselineRun run) {
        return list.orElseThrow(() -> new IllegalStateException("No content list is stored under " + run.objectPrefix()));
    }
}
