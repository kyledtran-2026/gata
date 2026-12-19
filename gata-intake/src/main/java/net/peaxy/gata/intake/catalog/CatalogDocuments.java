package net.peaxy.gata.intake.catalog;

import net.peaxy.gata.intake.version.AppVersion;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.util.function.SingletonSupplier;
import tools.jackson.databind.json.JsonMapper;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * What {@link EnumCatalogController} serves, built once and kept, each document with its ETag.
 *
 * <p>Nothing in it changes while the application runs: the enums are compiled in, and document
 * types are seed rows that only a migration changes. So the documents and their hashes are made on
 * the first request and reused, and a client that sends the ETag back gets a 304 without anything
 * being serialized again. Made on the first request rather than at startup, because the lookups
 * read the database.
 *
 * <p>The ETag is a hash of the JSON, not the build version: a development build keeps one version
 * while labels and values change, and a UI must not keep a stale catalog then.
 */
@Component
public class CatalogDocuments {

    /** The whole catalog: every enum and the lookups. */
    public record Catalog(String build, List<CatalogEntry> enums, Map<String, List<LookupValue>> lookups) {

        public Catalog {
            enums = List.copyOf(enums);
            lookups = Map.copyOf(lookups);
        }
    }

    /**
     * A value of a table GATA reads rather than an enum (a document type), so the UI translates it
     * the same way.
     */
    public record LookupValue(String code, String label) {
    }

    /** A document and the ETag of its JSON. */
    public record Tagged<T>(T body, String etag) {
    }

    record Documents(Tagged<Catalog> all, Map<String, Tagged<CatalogEntry>> byName) {
    }

    private final Supplier<Documents> documents;

    @Autowired
    public CatalogDocuments(EnumCatalog catalog, AppVersion version, JdbcClient jdbc, JsonMapper json) {
        this(() -> render(catalog, version.version(), Map.of("doctypes", docTypes(jdbc)), json));
    }

    /** For tests: documents from any source, still made once. */
    CatalogDocuments(Supplier<Documents> source) {
        this.documents = SingletonSupplier.of(source);
    }

    public Tagged<Catalog> all() {
        return documents.get().all();
    }

    public Optional<Tagged<CatalogEntry>> one(String name) {
        return Optional.ofNullable(documents.get().byName().get(name));
    }

    static Documents render(EnumCatalog catalog, String build, Map<String, List<LookupValue>> lookups,
                            JsonMapper json) {
        Catalog all = new Catalog(build, catalog.entries(), lookups);
        Map<String, Tagged<CatalogEntry>> byName = new LinkedHashMap<>();
        catalog.entries().forEach(e -> byName.put(e.name(), new Tagged<>(e, etag(json.writeValueAsBytes(e)))));
        return new Documents(new Tagged<>(all, etag(json.writeValueAsBytes(all))), Map.copyOf(byName));
    }

    /** The document types: code is the extension, label its description, or the extension when it has none. */
    static List<LookupValue> docTypes(JdbcClient jdbc) {
        return jdbc.sql("SELECT id, coalesce(description, id) AS label FROM gata_doctypes ORDER BY id")
                .query((rs, n) -> new LookupValue(rs.getString("id"), rs.getString("label")))
                .list();
    }

    /** The first 16 hex digits of the SHA-256: plenty to tell two versions of one document apart. */
    static String etag(byte[] json) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(json);
            return HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required of every Java runtime", e);
        }
    }
}
