package net.peaxy.gata.core.release;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * A line of {@code data/evaluation.ndjson}: a question of the project's evaluation set and what
 * answers it, with the matching rules of {@code POST /api/v1/search/evaluate}. A chunk answers when
 * it matches any of pages, sections or contains, and, when documents are given, comes from one of
 * them. All matches ignore case.
 *
 * @param group a label such as "pdf" or "sheet"; scores are also reported per group
 */
public record EvaluationRecord(String id, String question, @Nullable String group, Expect expect) {

    public EvaluationRecord {
        Require.text(id, "id");
        Require.text(question, "question");
        Require.nonNull(expect, "expect");
    }

    /**
     * @param pages     printed page labels
     * @param sections  substrings of the chunk's section path
     * @param contains  substrings of the chunk's header and text
     * @param documents original file names, with or without extension
     */
    public record Expect(List<String> pages, List<String> sections, List<String> contains, List<String> documents) {

        public Expect {
            pages = Require.list(pages);
            sections = Require.list(sections);
            contains = Require.list(contains);
            documents = Require.list(documents);
            if (pages.isEmpty() && sections.isEmpty() && contains.isEmpty()) {
                throw new IllegalArgumentException("expect needs at least one of pages, sections or contains");
            }
        }
    }
}
