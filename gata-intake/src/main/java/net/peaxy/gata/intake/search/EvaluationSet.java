package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.search.SearchMode;
import net.peaxy.gata.intake.baseline.BaselineLevel;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * A question set for {@code POST /api/v1/search/evaluate}, in YAML or JSON:
 * <pre>{@code
 * projects: [0195f0c2-...]
 * k: 20                      # results scored per question (default 20)
 * modes: [VECTOR, KEYWORD, HYBRID]   # default all three
 * questionWeights: [0, 0.8, 0.9, 1.0] # default gata.search.question-weight; 0 is content only
 * maxQuestions: [5, 10]              # default 20 (every stored question)
 * excludeOwnQuestion: true           # default false; see below
 * baselines: [SIMPLE, STRUCTURE]     # default none; see below
 * facetWeights: [0, 0.5, 1]          # default 0; see below
 * rerankDepths: [0, 20, 50]          # default 0, the fused order; see below
 * glossary: [false, true]            # default false; see below
 * mergeDuplicates: [false, true]     # default false; see below
 * questions:
 *   - id: torque-1
 *     group: pdf                 # optional: scores are also reported per group
 *     question: What torque is applied to the drain plug?
 *     expect:
 *       pages: ["6-11"]          # page labels as printed in the document
 *       sections: ["6-4.3"]      # matched as a substring of the chunk's section path
 *       contains: ["35 lb-in"]   # matched as a substring of the chunk's header and text
 *       documents: [TM-1234.pdf] # optional: the chunk must also come from one of these
 * }</pre>
 * A chunk answers a question when it matches any of pages, sections, or contains, and, when
 * documents are given, comes from one of them. All matches ignore case.
 * <p>
 * Modes, weights, and counts form a grid: every VECTOR and HYBRID setting is scored at every
 * weight and count, a weight of 0 once (it searches no questions), and KEYWORD once (it uses
 * neither).
 * <p>
 * Groups let one report compare kinds of content (PDF manuals, Markdown, sheets) on the same
 * settings, instead of two reports whose grids and data may differ. The overall summary always
 * covers every question; the per-group summaries are added when at least one question has a group.
 * <p>
 * {@code excludeOwnQuestion} is the holdout for sets made of stored questions
 * ({@code GET …/questions/sample?format=evaluation} writes it as true): each question's search of
 * the question list leaves out stored questions with exactly its text, which would otherwise be
 * found at distance 0 and rank their chunk first whatever retrieval is worth. The chunk's other
 * questions still count. Content and keyword lists are not affected. A project's stored evaluation
 * set (the release baseline) never uses it, because GATA-CHAT cannot hold questions out of its own
 * retrieval and its scores are compared with that baseline.
 * <p>
 * {@code baselines} adds the named baseline indexes, each searched in every mode of the set with the
 * same query vectors, and a summary of all indexes over the questions that every one of them can be
 * graded on. SIMPLE has no sections, so with SIMPLE in the set that summary grades no index by
 * sections, and a question that can only be graded by them is left out of it. A stored evaluation set
 * never uses it either: baselines are not released.
 * <p>
 * {@code facetWeights}, {@code rerankDepths}, {@code glossary} and {@code mergeDuplicates} join the grid for
 * the live index: each other setting is scored with the documents a question names searched a second time
 * at that weight, with that many of its first candidates reordered by the reranker, with abbreviations and
 * their long forms matched as one, and with passages of the same text shown once. A merged passage answers a
 * question when one of its copies does. Absent means off and not what searches are
 * configured with, so reports stay comparable when a default changes, and a project's stored set is
 * scored the way GATA-CHAT retrieves: without them.
 */
public record EvaluationSet(@Nullable List<UUID> projects, @Nullable Integer k, @Nullable List<SearchMode> modes,
                            @Nullable List<Double> questionWeights, @Nullable List<Integer> maxQuestions,
                            @Nullable List<Question> questions, @Nullable Boolean excludeOwnQuestion,
                            @Nullable List<BaselineLevel> baselines, @Nullable List<Double> facetWeights,
                            @Nullable List<Integer> rerankDepths, @Nullable List<Boolean> glossary,
                            @Nullable List<Boolean> mergeDuplicates) {

    /** A set without facets, reranking, glossary and merging. */
    public EvaluationSet(@Nullable List<UUID> projects, @Nullable Integer k, @Nullable List<SearchMode> modes,
                         @Nullable List<Double> questionWeights, @Nullable List<Integer> maxQuestions,
                         @Nullable List<Question> questions, @Nullable Boolean excludeOwnQuestion,
                         @Nullable List<BaselineLevel> baselines) {
        this(projects, k, modes, questionWeights, maxQuestions, questions, excludeOwnQuestion, baselines, null, null,
                null, null);
    }

    /** A set without the holdout and baselines, as the release's stored set and most hand-written sets are. */
    public EvaluationSet(@Nullable List<UUID> projects, @Nullable Integer k, @Nullable List<SearchMode> modes,
                         @Nullable List<Double> questionWeights, @Nullable List<Integer> maxQuestions,
                         @Nullable List<Question> questions) {
        this(projects, k, modes, questionWeights, maxQuestions, questions, null, null);
    }

    /** A set of the live index alone. */
    public EvaluationSet(@Nullable List<UUID> projects, @Nullable Integer k, @Nullable List<SearchMode> modes,
                         @Nullable List<Double> questionWeights, @Nullable List<Integer> maxQuestions,
                         @Nullable List<Question> questions, @Nullable Boolean excludeOwnQuestion) {
        this(projects, k, modes, questionWeights, maxQuestions, questions, excludeOwnQuestion, null);
    }

    /** Whether each question's own stored text is left out of its question search; absent is false. */
    public boolean holdsOutOwnQuestion() {
        return Boolean.TRUE.equals(excludeOwnQuestion);
    }

    /**
     * @param group a label such as "pdf", "md", or "sheet"; blank means none
     */
    public record Question(@Nullable String id, @Nullable String question, @Nullable String group,
                           @Nullable Expect expect) {

        public Question {
            group = group == null || group.isBlank() ? null : group.strip();
        }
    }

    public record Expect(@Nullable List<String> pages, @Nullable List<String> sections,
                         @Nullable List<String> contains, @Nullable List<String> documents) {

        public Expect {
            pages = clean(pages);
            sections = clean(sections);
            contains = clean(contains);
            documents = clean(documents);
        }

        /** Something a chunk can be checked against; documents alone count, as "any chunk of these". */
        public boolean isEmpty() {
            return pages.isEmpty() && sections.isEmpty() && contains.isEmpty() && documents.isEmpty();
        }

        /**
         * The same expectation for an index without sections, or null when sections are all that
         * locates the answer: without them, documents alone would accept any chunk of the document.
         */
        @Nullable Expect withoutSections() {
            if (sections.isEmpty()) {
                return this;
            }
            return pages.isEmpty() && contains.isEmpty() ? null : new Expect(pages, List.of(), contains, documents);
        }

        private static List<String> clean(@Nullable List<String> values) {
            return values == null ? List.of()
                    : values.stream().filter(v -> v != null && !v.isBlank()).map(String::strip).toList();
        }
    }
}
