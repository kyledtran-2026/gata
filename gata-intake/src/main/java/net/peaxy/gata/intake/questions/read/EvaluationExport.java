package net.peaxy.gata.intake.questions.read;

import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Stored questions written as an evaluation set: the YAML that {@code POST /api/v1/search/evaluate}
 * and {@code gata-in search evaluate} take as is. Pure: no database, no Spring.
 *
 * <p>Per question:
 * <ul>
 * <li><b>id</b> {@code <chunkId>:<questionNo>}. Unique, and traceable back through the API. A chunk
 *     id prefix is not enough: UUIDv7 starts with a millisecond timestamp, which the chunks of one
 *     run share. Ids are per run, as chunk ids are.</li>
 * <li><b>group</b> the chunk's kind, so the report's per-group summaries split scores by kind.</li>
 * <li><b>expect</b> the source chunk's page labels; without page labels its section path; without
 *     either, its document alone. Always with the document's file name, so a page label shared by
 *     two documents of the project does not count. Only one of pages and sections is written, since
 *     a chunk answers when it matches any of them and adding the section would accept the whole
 *     section. The document alone is exact for an uploaded image (one FIGURE chunk) and lenient
 *     for authored text before its first heading, the only other chunks without both.</li>
 * </ul>
 *
 * <p>Every set carries {@code excludeOwnQuestion: true}: its questions are stored questions, so
 * without the holdout each would find its own vector and rank its chunk first. A comment says so.
 *
 * <p>The set is written from an ordered map rather than by serializing {@code EvaluationSet}, so no
 * absent field is written as {@code null}, keys keep the order of the documented examples, and this
 * package needs nothing from the search package.
 */
public final class EvaluationExport {

    /** The most questions /search/evaluate takes in one set (EvaluationService.MAX_QUESTIONS). */
    public static final int MAX_QUESTIONS = 1000;

    /** Written into every set, because the scores it produces depend on it. */
    static final String CAVEAT = "excludeOwnQuestion: each question was written from its chunk and is embedded in "
            + "the index, so its question search leaves out its own stored text, which it would find at distance 0. "
            + "The chunk's other questions still count. Remove the line to score without the holdout";

    private static final YAMLMapper YAML = new YAMLMapper();

    private EvaluationExport() {
    }

    /** The sample as a set: a comment naming how to draw it again, then the questions. */
    public static String sample(QuestionSample sample) {
        String comment = "GATA question sample of project " + sample.projectId()
                + ": seed " + sample.seed() + ", n " + sample.n() + " (returned " + sample.returned() + ")"
                + ", maxQuestionNo " + sample.maxQuestionNo()
                + (sample.distinctChunks() ? ", one question per chunk" : ", several questions per chunk allowed")
                + ", kinds " + (sample.kinds().isEmpty() ? "all" : join(sample.kinds()))
                + ", documents " + (sample.documentIds().isEmpty() ? "all" : join(sample.documentIds()));
        return write(List.of(comment, CAVEAT), sample.projectId(), sample.questions());
    }

    /**
     * One page of a document's questions as a set. The comment names the run and the cursor of the
     * next page, which the response also carries in a header, since YAML has no field for it.
     */
    public static String page(QuestionPage page) {
        List<StoredQuestion> questions = page.questions();
        String range = questions.isEmpty() ? "no questions"
                : "questions " + where(questions.getFirst()) + " to " + where(questions.getLast());
        String comment = "GATA questions of document " + page.documentId() + ", run " + page.runId()
                + (page.activeRun() ? " (active)" : " (not the active run)") + ": " + range;
        String next = page.next() == null ? "last page" : "next page: after=" + page.next();
        return write(List.of(comment, next, CAVEAT), page.projectId(), questions);
    }

    static String write(List<String> comments, UUID projectId, List<StoredQuestion> questions) {
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("projects", List.of(projectId.toString()));
        set.put("excludeOwnQuestion", true);
        set.put("questions", questions.stream().map(EvaluationExport::question).toList());
        StringBuilder out = new StringBuilder();
        for (String line : comments) {
            // A comment is one line; a newline in a value must not end it and start YAML.
            out.append("# ").append(line.replaceAll("[\\r\\n]+", " ")).append('\n');
        }
        return out.append(YAML.writeValueAsString(set)).toString();
    }

    static Map<String, Object> question(StoredQuestion q) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id(q));
        out.put("group", q.kind().code());
        out.put("question", q.question());
        out.put("expect", expect(q));
        return out;
    }

    static String id(StoredQuestion q) {
        return q.chunkId() + ":" + q.questionNo();
    }

    static Map<String, Object> expect(StoredQuestion q) {
        Map<String, Object> expect = new LinkedHashMap<>();
        if (!q.pageLabels().isEmpty()) {
            expect.put("pages", new ArrayList<>(q.pageLabels()));
        } else if (q.sectionPath() != null) {
            expect.put("sections", List.of(q.sectionPath()));
        }
        expect.put("documents", List.of(q.fileName()));
        return expect;
    }

    private static String where(StoredQuestion q) {
        return "chunk " + q.ordinal() + " question " + q.questionNo();
    }

    private static String join(List<?> values) {
        return values.stream().map(String::valueOf).collect(Collectors.joining(","));
    }
}
