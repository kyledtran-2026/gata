package net.peaxy.gata.intake.embedding.space;

import net.peaxy.gata.core.embedding.Canary;
import org.springframework.stereotype.Component;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

/**
 * The canary texts a new space is registered with, from {@code embedding/canaries.yaml}. Documents
 * are numbered first, then queries, in file order.
 *
 * <p>Only registration reads this file. A registered space's canaries are stored with it, and
 * checks use the stored texts, so editing the file changes the canaries of spaces registered
 * afterwards and never invalidates an existing one.
 */
@Component
public class CanaryTexts {

    static final String RESOURCE = "/embedding/canaries.yaml";
    static final int MIN_DOCUMENTS = 4;
    static final int MIN_QUERIES = 2;

    record CanaryFile(List<String> documents, List<String> queries) {
    }

    /** A canary before it has a reference vector. */
    public record Text(int canaryNo, Canary.Role role, String text) {
    }

    private final List<Text> texts;

    public CanaryTexts() {
        this(load());
    }

    CanaryTexts(CanaryFile file) {
        List<String> documents = file.documents() == null ? List.of() : file.documents();
        List<String> queries = file.queries() == null ? List.of() : file.queries();
        if (documents.size() < MIN_DOCUMENTS || queries.size() < MIN_QUERIES) {
            throw new IllegalStateException(RESOURCE + " needs at least " + MIN_DOCUMENTS + " documents and "
                    + MIN_QUERIES + " queries");
        }
        List<Text> all = new ArrayList<>();
        for (String d : documents) {
            all.add(new Text(all.size() + 1, Canary.Role.DOCUMENT, require(d, all.size() + 1)));
        }
        for (String q : queries) {
            all.add(new Text(all.size() + 1, Canary.Role.QUERY, require(q, all.size() + 1)));
        }
        this.texts = List.copyOf(all);
    }

    public List<Text> all() {
        return texts;
    }

    private static String require(String text, int no) {
        if (text == null || text.isBlank()) {
            throw new IllegalStateException("Canary " + no + " in " + RESOURCE + " is blank");
        }
        return text.strip();
    }

    private static CanaryFile load() {
        try (InputStream in = CanaryTexts.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException(RESOURCE + " is missing from the classpath");
            }
            return new YAMLMapper().readValue(in, CanaryFile.class);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + RESOURCE, e);
        }
    }
}
