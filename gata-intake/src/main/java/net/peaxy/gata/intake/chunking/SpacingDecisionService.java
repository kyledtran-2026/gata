package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.chunking.SpacingDecisionRepository.DecisionRow;
import net.peaxy.gata.intake.chunking.SpacingDecisionRepository.OpenClause;
import net.peaxy.gata.intake.extraction.spelling.SpellingVocabulary;
import net.peaxy.gata.intake.extraction.structure.LetterSpacing;
import net.peaxy.gata.intake.extraction.structure.WordTest;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads a project's letter-spaced clauses that the dictionary repair left UNRESOLVED or AMBIGUOUS,
 * with the chat model, and keeps the reviewer's readings.
 *
 * <p>Decisions belong to the project, not to a run: a clause is read once and every document of the
 * project that prints it gets the same reading the next time step 400 runs for it. Nothing is
 * re-chunked here. The clauses a run already stored can be decided before the next run, so one run
 * applies them.
 *
 * <p>Every reading changes only spaces: the judge refuses any other change, and the table checks it
 * again.
 */
@Service
public class SpacingDecisionService {

    private static final Logger LOG = LoggerFactory.getLogger(SpacingDecisionService.class);

    /** Shortest word offered as a project word: shorter ones are too often abbreviations or pieces. */
    static final int MIN_CANDIDATE_LENGTH = 4;

    /**
     * @param clauses        open clauses taken by this request (each printed clause once)
     * @param stored         readings stored
     * @param refused        readings refused because they changed more than spaces
     * @param unsure         clauses the model left unread (empty reading, the clause itself, no answer)
     * @param calls          chat calls made
     * @param remaining      open clauses of the project after this request
     * @param wordCandidates words of this request's readings that the dictionary and the project's
     *                       words lack: candidates for {@code PUT /projects/{id}/words/{word}}
     * @param errors         why a batch's answer could not be used, one per such batch
     */
    public record DecideResult(UUID projectId, int clauses, int stored, int refused, int unsure, int calls,
                               long remaining, String model, String promptVersion, List<WordCandidate> wordCandidates,
                               List<String> errors, long durationMs) {
    }

    /** @param readings readings that hold the word */
    public record WordCandidate(String word, int readings) {
    }

    private record Open(String key, String original, String before, String after, int occurrences) {
    }

    private final SpacingDecisionRepository repository;
    private final SpacedClauseRepository clauses;
    private final SpacingJudge judge;
    private final SpellingVocabulary vocabulary;
    private final SpacingDecisionProperties props;
    /** One decide request per project at a time, so two requests do not ask about the same clauses. */
    private final Map<UUID, Boolean> deciding = new ConcurrentHashMap<>();

    public SpacingDecisionService(SpacingDecisionRepository repository, SpacedClauseRepository clauses,
                                  SpacingJudge judge, SpellingVocabulary vocabulary, SpacingDecisionProperties props) {
        this.repository = repository;
        this.clauses = clauses;
        this.judge = judge;
        this.vocabulary = vocabulary;
        this.props = props;
    }

    /**
     * @param limit clauses to read at most; capped by {@code gata.spacing-decisions.max-clauses}
     * @throws LlmException.Unavailable when the chat server is down; readings of earlier batches are kept
     */
    public DecideResult decide(UUID projectId, int limit) {
        requireProject(projectId);
        if (deciding.putIfAbsent(projectId, Boolean.TRUE) != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Spaced clauses of project " + projectId
                    + " are being decided by another request");
        }
        try {
            return decideLocked(projectId, Math.min(Math.max(limit, 1), props.maxClauses()));
        } finally {
            deciding.remove(projectId);
        }
    }

    private DecideResult decideLocked(UUID projectId, int limit) {
        long start = System.nanoTime();
        List<Open> open = open(projectId);
        List<Open> taken = open.subList(0, Math.min(limit, open.size()));
        int stored = 0;
        int refused = 0;
        int unsure = 0;
        int calls = 0;
        List<String> errors = new ArrayList<>();
        List<String> readings = new ArrayList<>();
        for (int from = 0; from < taken.size(); from += props.batchSize()) {
            List<Open> batch = taken.subList(from, Math.min(taken.size(), from + props.batchSize()));
            List<SpacingJudge.Item> items = new ArrayList<>(batch.size());
            for (int i = 0; i < batch.size(); i++) {
                Open o = batch.get(i);
                items.add(new SpacingJudge.Item(i + 1, o.original(), o.before(), o.after()));
            }
            SpacingJudge.Readings answer = judge.judge(items);
            calls++;
            if (answer.error() != null) {
                errors.add(answer.error());
                LOG.warn("Project {}: spacing batch of {} clauses left open: {}", projectId, batch.size(), answer.error());
            }
            refused += answer.refused().size();
            unsure += answer.unsure().size();
            for (Map.Entry<Integer, String> e : answer.readings().entrySet()) {
                Open o = batch.get(e.getKey() - 1);
                if (repository.insertModel(projectId, o.key(), e.getValue(), judge.model(), SpacingPrompt.VERSION)) {
                    stored++;
                    readings.add(e.getValue());
                }
            }
        }
        long remaining = open.size() - stored;
        LOG.info("Project {}: stored {} spacing readings ({} refused, {} unsure) in {} calls; {} remain", projectId,
                stored, refused, unsure, calls, remaining);
        return new DecideResult(projectId, taken.size(), stored, refused, unsure, calls, remaining, judge.model(),
                SpacingPrompt.VERSION, candidates(projectId, readings), List.copyOf(errors),
                (System.nanoTime() - start) / 1_000_000);
    }

    /** Open clauses, each printed clause once, the most printed first, then in document order. */
    private List<Open> open(UUID projectId) {
        Set<String> decided = repository.keys(projectId);
        Map<String, Open> byKey = new LinkedHashMap<>();
        for (OpenClause c : repository.open(projectId, props.scanLimit())) {
            String key = LetterSpacing.clauseKey(c.original());
            if (decided.contains(key)) {
                continue;
            }
            byKey.merge(key, new Open(key, key, c.before(), c.after(), 1),
                    (a, b) -> new Open(a.key(), a.original(), a.before(), a.after(), a.occurrences() + 1));
        }
        List<Open> out = new ArrayList<>(byKey.values());
        out.sort(Comparator.comparingInt(Open::occurrences).reversed());
        return out;
    }

    /** Word candidates over every reading the project holds. */
    public List<WordCandidate> wordCandidates(UUID projectId) {
        requireProject(projectId);
        return candidates(projectId, repository.readings(projectId));
    }

    private List<WordCandidate> candidates(UUID projectId, List<String> readings) {
        WordTest test = vocabulary.wordTest(Set.of(), repository.projectWords(projectId));
        return candidates(readings, test);
    }

    /**
     * Letters-only words of {@value #MIN_CANDIDATE_LENGTH} letters or more, not all capitals, that
     * the word test does not know; lower case, the most frequent first.
     */
    static List<WordCandidate> candidates(List<String> readings, WordTest test) {
        Map<String, Integer> counts = new HashMap<>();
        for (String reading : readings) {
            for (String w : new LinkedHashSet<>(LetterSpacing.words(reading))) {
                if (w.codePointCount(0, w.length()) < MIN_CANDIDATE_LENGTH
                        || !w.codePoints().allMatch(Character::isLetter)
                        || w.codePoints().noneMatch(Character::isLowerCase)
                        || test.test(w)) {
                    continue;
                }
                counts.merge(w.toLowerCase(Locale.ROOT), 1, Integer::sum);
            }
        }
        return counts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .map(e -> new WordCandidate(e.getKey(), e.getValue()))
                .toList();
    }

    public List<DecisionRow> decisions(UUID projectId, @Nullable SpacingDecisionSource source, int limit) {
        requireProject(projectId);
        return repository.forProject(projectId, source == null ? null : source.code(), limit);
    }

    /**
     * A reviewer's reading of a clause, printed in the project or not. 400 when the reading is
     * empty, equal to the clause, or changes more than spaces.
     */
    public DecisionRow review(UUID projectId, @Nullable String clause, @Nullable String reading) {
        requireProject(projectId);
        String key = clause == null ? "" : LetterSpacing.clauseKey(clause);
        String read = reading == null ? "" : LetterSpacing.clauseKey(reading);
        if (key.isEmpty() || read.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "clause and reading are required");
        }
        if (read.equals(key)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The reading equals the clause; DELETE the decision to leave the clause to the repair");
        }
        if (!LetterSpacing.sameLetters(key, read)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A reading may only remove spaces: its characters other than whitespace must be the clause's");
        }
        return repository.upsertReviewer(projectId, key, read);
    }

    public void delete(UUID projectId, UUID decisionId) {
        requireProject(projectId);
        if (!repository.delete(projectId, decisionId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " has no spacing decision "
                    + decisionId);
        }
    }

    private void requireProject(UUID projectId) {
        if (!clauses.projectActive(projectId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found");
        }
    }
}
