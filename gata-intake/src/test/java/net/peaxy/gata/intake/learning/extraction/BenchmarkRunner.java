package net.peaxy.gata.intake.learning.extraction;

import net.peaxy.gata.intake.extraction.profile.BuiltinProfiles;
import net.peaxy.gata.intake.extraction.profile.ContentLists;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfile;
import net.peaxy.gata.intake.extraction.profile.OutlineAgreement;
import net.peaxy.gata.intake.extraction.profile.PatternConventions;
import net.peaxy.gata.intake.extraction.profile.ProfileEvaluation;
import net.peaxy.gata.intake.extraction.profile.ProfileParser;
import net.peaxy.gata.intake.extraction.structure.Section;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ContentListReader;
import net.peaxy.gata.intake.mineru.content.StructuredContentReader;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Prints how each profile structures the benchmark documents: score, outline agreement, and, where
 * a hand-written reference outline exists, heading precision and recall of the top two levels. The
 * benchmark is what tells whether the score and the agreement rank profiles the way a person would.
 *
 * <p>Test scope, run from the IDE or with
 * {@code mvn -pl gata-intake test-compile exec:java -Dexec.classpathScope=test
 * -Dexec.mainClass=net.peaxy.gata.intake.learning.extraction.BenchmarkRunner -Dexec.args=<folder>}.
 *
 * <p>The folder (default {@code claude/learning-benchmark}) holds:
 * <ul>
 * <li>{@code <name>.json}: MinerU 4 {@code structured_content.json} of one document, renamed after
 *     the document; or {@code <name>_content_list_v2.json} from MinerU 3;</li>
 * <li>{@code <name>.outline.yaml}: optional reference outline, a list of
 *     {@code {number: "6-4", title: "General", depth: 2}} entries for depths 1 and 2;</li>
 * <li>{@code profiles/*.yaml}: optional extra profiles, run after the built-in ones.</li>
 * </ul>
 *
 * <p>The time per build is printed too: learning's induction runs some 300 builds per group, so a
 * build of more than a second per document calls for caching before stage 6.
 */
public final class BenchmarkRunner {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final YAMLMapper YAML = new YAMLMapper();
    private static final String OUTLINE_SUFFIX = ".outline.yaml";
    /** Depths a reference outline covers. */
    private static final int REFERENCE_DEPTH = 2;

    private BenchmarkRunner() {
    }

    /** One heading of a reference outline. */
    record Heading(@Nullable String number, String title, int depth) {

        /** What a built heading is matched on: the number when there is one, else the title. */
        String key() {
            return depth + ":" + (number != null ? number : title.strip().toUpperCase(Locale.ROOT));
        }
    }

    /** Precision and recall of the built top levels against a reference; null fields without a reference. */
    record OutlineMatch(int built, int reference, int matched) {

        double precision() {
            return built == 0 ? 0 : (double) matched / built;
        }

        double recall() {
            return reference == 0 ? 0 : (double) matched / reference;
        }
    }

    public static void main(String[] args) throws IOException {
        Path folder = Path.of(args.length > 0 ? args[0] : "claude/learning-benchmark");
        Map<String, ContentList> documents = documents(folder);
        if (documents.isEmpty()) {
            System.out.println("No content lists in " + folder.toAbsolutePath());
            return;
        }
        Map<String, List<Heading>> references = references(folder, documents.keySet());
        Map<String, PatternConventions> profiles = profiles(folder);

        System.out.printf("%d documents, %d with a reference outline, %d profiles%n%n",
                documents.size(), references.size(), profiles.size());
        for (Map.Entry<String, PatternConventions> profile : profiles.entrySet()) {
            System.out.println("Profile " + profile.getKey());
            System.out.printf("  %-28s %6s %5s %6s %6s %6s %6s %7s%n",
                    "document", "score", "sect", "labels", "toc", "prec", "recall", "ms");
            for (Map.Entry<String, ContentList> doc : documents.entrySet()) {
                long start = System.nanoTime();
                ProfileEvaluation eval = ProfileEvaluation.of(doc.getValue(), profile.getValue());
                long ms = (System.nanoTime() - start) / 1_000_000;
                List<Heading> reference = references.get(doc.getKey());
                OutlineMatch match = reference == null ? null : match(eval.document(), reference);
                System.out.printf("  %-28s %6.3f %5d %6s %6s %6s %6s %7d%n",
                        shorten(doc.getKey()), eval.score().score(), eval.score().sections(),
                        share(eval.agreement().pageLabels()), share(eval.agreement().contents()),
                        match == null ? "-" : "%.3f".formatted(match.precision()),
                        match == null ? "-" : "%.3f".formatted(match.recall()), ms);
            }
            ProfileEvaluator.Result all = ProfileEvaluator.evaluate(samples(documents), profile.getValue());
            System.out.printf("  %-28s %6.3f %5s %6s %6s%n%n", "mean", all.meanScore(), "",
                    mean(all.meanPageLabelAgreement()), mean(all.meanContentsAgreement()));
        }
    }

    /** Built headings of depth 1 and 2 against the reference, matched on depth and number (or title). */
    static OutlineMatch match(StructuredDocument doc, List<Heading> reference) {
        Set<String> built = new LinkedHashSet<>();
        for (StructuredDocument.SectionPath path : doc.sections()) {
            Section s = path.section();
            int depth = path.ancestors().size() + 1;
            if (s.kind() == SectionKind.ROOT || s.kind() == SectionKind.NAVIGATION || depth > REFERENCE_DEPTH) {
                continue;
            }
            built.add(new Heading(OutlineAgreement.numberOf(s), s.title(), depth).key());
        }
        Set<String> expected = new LinkedHashSet<>();
        reference.forEach(h -> expected.add(h.key()));
        int matched = (int) expected.stream().filter(built::contains).count();
        return new OutlineMatch(built.size(), expected.size(), matched);
    }

    // ---------------------------------------------------------------- loading

    private static Map<String, ContentList> documents(Path folder) throws IOException {
        Map<String, ContentList> out = new LinkedHashMap<>();
        if (!Files.isDirectory(folder)) {
            return out;
        }
        try (Stream<Path> files = Files.list(folder)) {
            for (Path file : files.sorted().toList()) {
                String name = file.getFileName().toString();
                if (name.endsWith(ContentLists.SUFFIX)) {
                    out.put(name.substring(0, name.length() - ContentLists.SUFFIX.length()),
                            read(file, true));
                } else if (name.endsWith(".json")) {
                    out.put(name.substring(0, name.length() - ".json".length()), read(file, false));
                }
            }
        }
        return out;
    }

    private static ContentList read(Path file, boolean contentListV2) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return contentListV2 ? ContentListReader.read(in, JSON, ContentList.Origin.MINERU)
                    : StructuredContentReader.read(in, JSON);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<Heading>> references(Path folder, Set<String> documents) throws IOException {
        Map<String, List<Heading>> out = new LinkedHashMap<>();
        for (String doc : documents) {
            Path file = folder.resolve(doc + OUTLINE_SUFFIX);
            if (!Files.exists(file)) {
                continue;
            }
            List<Map<String, Object>> rows = (List<Map<String, Object>>) YAML.readValue(Files.readString(file), Object.class);
            List<Heading> headings = new ArrayList<>();
            for (Map<String, Object> row : rows) {
                Object number = row.get("number");
                headings.add(new Heading(number == null ? null : normalize(String.valueOf(number)),
                        String.valueOf(row.getOrDefault("title", "")), ((Number) row.get("depth")).intValue()));
            }
            out.put(doc, headings);
        }
        return out;
    }

    private static Map<String, PatternConventions> profiles(Path folder) throws IOException {
        Map<String, PatternConventions> out = new LinkedHashMap<>();
        BuiltinProfiles.load(YAML).forEach((name, b) -> out.put(name, new PatternConventions(b.profile())));
        Path extra = folder.resolve("profiles");
        if (Files.isDirectory(extra)) {
            try (Stream<Path> files = Files.list(extra)) {
                for (Path file : files.filter(f -> f.toString().endsWith(".yaml")).sorted().toList()) {
                    ExtractionProfile p = ProfileParser.parseYaml(Files.readString(file), YAML);
                    out.put(p.name(), new PatternConventions(p));
                }
            }
        }
        return out;
    }

    private static List<ProfileEvaluator.Sample> samples(Map<String, ContentList> documents) {
        return documents.entrySet().stream()
                .map(e -> new ProfileEvaluator.Sample(UUID.nameUUIDFromBytes(e.getKey().getBytes()), e.getKey(),
                        e.getValue()))
                .toList();
    }

    // ---------------------------------------------------------------- formatting

    private static String normalize(String number) {
        String n = number.strip().toUpperCase(Locale.ROOT);
        return n.endsWith(".") ? n.substring(0, n.length() - 1) : n;
    }

    private static String share(OutlineAgreement.@Nullable Measure m) {
        return m == null ? "-" : "%.3f".formatted(m.share());
    }

    private static String mean(@Nullable Double d) {
        return d == null ? "-" : "%.3f".formatted(d);
    }

    private static String shorten(String name) {
        return name.length() <= 28 ? name : name.substring(0, 27) + "…";
    }
}
