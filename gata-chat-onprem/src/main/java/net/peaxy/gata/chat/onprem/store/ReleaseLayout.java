package net.peaxy.gata.chat.onprem.store;

import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * The tables and indexes of a release schema, from the templates in {@code db/release/}.
 *
 * <p>Flyway manages only the catalog: it runs at startup, and a release schema is created whenever a
 * release is loaded. A release schema is never migrated either. Its content can always be loaded
 * again from the package, so a release of another layout is refused instead of converted.
 */
final class ReleaseLayout {

    /**
     * Recorded with every loaded release. Raise it with every change to the templates that the search
     * SQL depends on, such as the records of a new release format version.
     */
    static final int VERSION = 1;

    /** pgvector's limit for an HNSW index on halfvec. */
    static final int MAX_DIMENSION = 4000;

    private static final String TABLES = read("db/release/tables.sql");
    private static final String INDEXES = read("db/release/indexes.sql");

    private ReleaseLayout() {
    }

    static String tables(SchemaName schema, int dimension) {
        return TABLES.replace("${schema}", schema.value()).replace("${dimension}", Integer.toString(dimension));
    }

    static String indexes(SchemaName schema) {
        return INDEXES.replace("${schema}", schema.value());
    }

    private static String read(String resource) {
        try {
            return new ClassPathResource(resource).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
