package net.peaxy.gata.intake.source;

import net.peaxy.gata.intake.ingestion.model.SourceContent;
import org.jspecify.annotations.Nullable;

import java.util.stream.Stream;

/**
 * One kind of pulled source. Implementations are Spring beans, found by {@link #type()}.
 *
 * <p>A connector delivers every item as a file of a type GATA already processes, with its
 * extension in {@link SourceRef#ext()}, so the pipeline needs no knowledge of the source.
 */
public interface SourceConnector {

    SourceType type();

    /**
     * Checks a source's config when it is created or changed, and before each sync.
     *
     * @throws SourceException.Misconfigured with a message that names the setting at fault
     */
    void validate(SourceConfig config);

    /**
     * Every item currently in the source, parents before their children. The stream is consumed
     * once and closed. An exception while it is read fails the sync before anything is retired, so
     * a connector throws rather than returning a partial listing.
     */
    Stream<SourceRef> list(SourceConfig config);

    /** Opens one item's content. Called only for items whose version token changed. */
    SourceContent fetch(SourceConfig config, SourceRef ref);

    /**
     * Where the source's items are, for people: a URL or storage path shown with the source, such
     * as the inbox folder to put files in. Null when there is nothing useful to show.
     */
    default @Nullable String location(SourceConfig config) {
        return null;
    }
}
