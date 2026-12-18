package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.chunking.SplitWordDecisionRepository.DecisionRow;
import net.peaxy.gata.intake.chunking.SplitWordDecisionRepository.OpenForm;
import net.peaxy.gata.intake.extraction.structure.SplitWord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Decides a project's hyphenated forms that the vocabulary left UNDECIDED, with the chat model, and
 * keeps the reviewer's decisions.
 *
 * <p>Decisions belong to the project, not to a run: a form is judged once and every document of the
 * project gets the same answer the next time step 400 runs for it. Nothing is re-chunked here; a
 * refresh from step 400 applies the decisions.
 *
 * <p>One request decides at most {@code gata.split-words.max-forms} forms, most printed first, and
 * reports how many remain, so a large project is decided by calling again. Forms the model did not
 * answer stay open and are asked again by the next request.
 */
@Service
public class SplitWordDecisionService {

    private static final Logger LOG = LoggerFactory.getLogger(SplitWordDecisionService.class);

    /** What {@code TextRepair} can find: two runs of at least two letters joined by one hyphen. */
    static final Pattern FORM_KEY = Pattern.compile("\\p{L}{2,}-\\p{L}{2,}");

    /**
     * @param forms       open forms taken by this request
     * @param joined      decided JOIN
     * @param kept        decided KEEP
     * @param unanswered  left open: the model's answer missed them or could not be used
     * @param calls       chat calls made
     * @param remaining   open forms of the project after this request
     * @param errors      why a batch's answer could not be used, one per such batch
     */
    public record DecideResult(UUID projectId, int forms, int joined, int kept, int unanswered, int calls,
                               long remaining, String model, String promptVersion, List<String> errors,
                               long durationMs) {
    }

    private final SplitWordDecisionRepository repository;
    private final SplitWordRepository splitWords;
    private final SplitWordJudge judge;
    private final SplitWordProperties props;
    /** One decide request per project at a time, so two requests do not ask about the same forms. */
    private final Map<UUID, Boolean> deciding = new ConcurrentHashMap<>();

    public SplitWordDecisionService(SplitWordDecisionRepository repository, SplitWordRepository splitWords,
                                    SplitWordJudge judge, SplitWordProperties props) {
        this.repository = repository;
        this.splitWords = splitWords;
        this.judge = judge;
        this.props = props;
    }

    /**
     * @param limit forms to decide at most; capped by {@code gata.split-words.max-forms}
     * @throws LlmException.Unavailable when the chat server is down; decisions of
     *                                                      earlier batches are kept
     */
    public DecideResult decide(UUID projectId, int limit) {
        requireProject(projectId);
        if (deciding.putIfAbsent(projectId, Boolean.TRUE) != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Split words of project " + projectId
                    + " are being decided by another request");
        }
        try {
            return decideLocked(projectId, Math.min(Math.max(limit, 1), props.maxForms()));
        } finally {
            deciding.remove(projectId);
        }
    }

    private DecideResult decideLocked(UUID projectId, int limit) {
        long start = System.nanoTime();
        List<OpenForm> open = repository.open(projectId, limit);
        int joined = 0;
        int kept = 0;
        int calls = 0;
        List<String> errors = new ArrayList<>();
        for (int from = 0; from < open.size(); from += props.batchSize()) {
            List<OpenForm> batch = open.subList(from, Math.min(open.size(), from + props.batchSize()));
            List<SplitWordJudge.Item> items = items(projectId, batch);
            SplitWordJudge.Verdicts verdicts = judge.judge(items);
            calls++;
            if (verdicts.error() != null) {
                errors.add(verdicts.error());
                LOG.warn("Project {}: split-word batch of {} forms left open: {}", projectId, batch.size(), verdicts.error());
            }
            for (SplitWordJudge.Item item : items) {
                Boolean broken = verdicts.broken().get(item.id());
                if (broken == null) {
                    continue;
                }
                SplitWord.Decision decision = broken ? SplitWord.Decision.JOIN : SplitWord.Decision.KEEP;
                if (repository.insertModel(projectId, batch.get(item.id() - 1), decision, judge.model(),
                        SplitWordPrompt.VERSION)) {
                    if (broken) {
                        joined++;
                    } else {
                        kept++;
                    }
                }
            }
        }
        long remaining = repository.openCount(projectId);
        LOG.info("Project {}: decided {} split-word forms ({} join, {} keep) in {} calls; {} remain", projectId,
                joined + kept, joined, kept, calls, remaining);
        return new DecideResult(projectId, open.size(), joined, kept, open.size() - joined - kept, calls, remaining,
                judge.model(), SplitWordPrompt.VERSION, List.copyOf(errors), (System.nanoTime() - start) / 1_000_000);
    }

    /** The batch with the evidence: counts over the project and sentences around the form. */
    private List<SplitWordJudge.Item> items(UUID projectId, List<OpenForm> batch) {
        List<SplitWordJudge.Item> items = new ArrayList<>(batch.size());
        for (int i = 0; i < batch.size(); i++) {
            OpenForm f = batch.get(i);
            List<String> contexts = repository.texts(projectId, f.formKey(), props.contexts()).stream()
                    .map(t -> SplitWordPrompt.snippet(t, f.formKey(), props.contextChars()))
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList();
            items.add(new SplitWordJudge.Item(i + 1, f.form(), f.joined(), f.occurrences(), f.joinedCount(), contexts));
        }
        return items;
    }

    public List<DecisionRow> decisions(UUID projectId) {
        requireProject(projectId);
        return repository.forProject(projectId);
    }

    /**
     * A reviewer's decision on any form, including one the vocabulary decided or one not printed in
     * the project yet (its display form is then the key).
     */
    public DecisionRow review(UUID projectId, String formKey, SplitWord.Decision decision) {
        requireProject(projectId);
        String key = formKey(formKey);
        if (decision == SplitWord.Decision.UNDECIDED) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "decision must be JOIN or KEEP; DELETE the decision to leave the form to the rules");
        }
        OpenForm seen = repository.seen(projectId, key).orElse(new OpenForm(key, key, key.replace("-", ""), 0, 0));
        return repository.upsertReviewer(projectId, key, seen.form(), seen.joined(), decision);
    }

    public void delete(UUID projectId, String formKey) {
        requireProject(projectId);
        if (!repository.delete(projectId, formKey(formKey))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " has no decision for "
                    + formKey);
        }
    }

    /** The key as {@code TextRepair} writes it, or 400. */
    static String formKey(String value) {
        String key = value == null ? "" : value.strip().replace("- ", "-").toLowerCase(Locale.ROOT);
        if (!FORM_KEY.matcher(key).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "\"" + value
                    + "\" is not a split-word form: two words of at least two letters joined by one hyphen");
        }
        return key;
    }

    private void requireProject(UUID projectId) {
        if (!splitWords.projectActive(projectId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found");
        }
    }
}
