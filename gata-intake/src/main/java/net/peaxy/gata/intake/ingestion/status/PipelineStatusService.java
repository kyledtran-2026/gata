package net.peaxy.gata.intake.ingestion.status;

import net.peaxy.gata.intake.ingestion.status.PipelineStatus.ActiveAttempt;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.Attempt;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.Run;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.RunDetail;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.RunFilter;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.State;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.StateCount;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.StepQueue;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.Summary;
import net.peaxy.gata.intake.ingestion.worker.WorkerProperties;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.AccessGuard;
import net.peaxy.gata.intake.security.access.AccessPolicy.Holder;
import net.peaxy.gata.intake.security.access.ResourceType;
import net.peaxy.gata.intake.security.access.Scope;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Pipeline status for monitoring: read-only, never changes a run. Errors are
 * ResponseStatusException like the rest of the ingestion API, rendered as problem details.
 *
 * <p>The lists (summary, active, runs) are held to what the caller's key can reach with
 * {@link AccessGuard#scope}: a customer key sees its customer's runs, a project key its project's,
 * whatever filters it asks for. A filter outside its reach is 404. Single runs are checked by
 * their endpoints' {@code @Access}.
 */
@Service
public class PipelineStatusService {

    /** Rows per page of {@code GET /pipeline/runs}; pages beyond it use {@code before}. */
    static final int MAX_LIMIT = 500;

    private final PipelineStatusRepository repository;
    private final WorkerProperties worker;
    private final AccessGuard access;
    private final Clock clock;

    /**
     * The constructor Spring uses. {@code @Autowired} is needed because the class has a second
     * constructor (for tests, with a fixed clock), and Spring only picks a constructor on its own
     * when there is exactly one.
     */
    @Autowired
    public PipelineStatusService(PipelineStatusRepository repository, WorkerProperties worker, AccessGuard access) {
        this(repository, worker, access, Clock.systemUTC());
    }

    /** For tests: a fixed clock makes {@link Summary#at()} predictable. */
    PipelineStatusService(PipelineStatusRepository repository, WorkerProperties worker, AccessGuard access,
                          Clock clock) {
        this.repository = repository;
        this.worker = worker;
        this.access = access;
        this.clock = clock;
    }

    public List<Run> runs(RunFilter filter) {
        if (filter.limit() < 1 || filter.limit() > MAX_LIMIT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be between 1 and " + MAX_LIMIT);
        }
        if (filter.documentId() != null) {
            // A document of another tenant would only match no rows; 404 says so instead of an empty page.
            access.require(ResourceType.DOCUMENT, filter.documentId(), Level.READ, Holder.ANY_KEY);
        }
        return repository.runs(filter.within(access.scope(null, filter.projectId())));
    }

    public RunDetail run(UUID runId) {
        Run run = find(runId);
        return new RunDetail(run, repository.stepTimes(runId, run.stepPosition(), run.stepStatus()));
    }

    public List<Attempt> attempts(UUID runId) {
        find(runId);  // 404 for an unknown run instead of an empty list
        return repository.attempts(runId);
    }

    public List<ActiveAttempt> active(@Nullable UUID projectId) {
        Scope scope = access.scope(null, projectId);
        return repository.active(scope.customerId(), scope.projectId());
    }

    /**
     * Totals by state over every run in scope, and per step the unfinished ones. Built from one
     * grouped query, so the totals and the per-step counts are from the same moment.
     */
    public Summary summary(@Nullable UUID projectId, boolean latest) {
        Scope scope = access.scope(null, projectId);
        Map<State, Integer> states = new EnumMap<>(State.class);
        for (State state : State.values()) {
            states.put(state, 0);
        }
        Map<Integer, Counts> steps = new LinkedHashMap<>();
        int total = 0;
        for (StateCount c : repository.stateCounts(RunFilter.scope(scope.customerId(), scope.projectId(), latest))) {
            states.merge(c.state(), c.runs(), Integer::sum);
            total += c.runs();
            if (!c.state().isCompleted()) {
                steps.computeIfAbsent(c.step(), s -> new Counts(c.stepCode())).add(c.state(), c.runs());
            }
        }
        List<StepQueue> queues = new ArrayList<>();
        steps.forEach((step, counts) -> queues.add(counts.toQueue(step, limit(step))));
        return new Summary(Instant.now(clock), total, states, queues);
    }

    private Run find(UUID runId) {
        return repository.run(runId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Run " + runId + " not found"));
    }

    /** The same rule StepExecutor applies: the step's own limit, else the default. */
    private int limit(int step) {
        return worker.stepConcurrency().getOrDefault(step, worker.defaultConcurrency());
    }

    /** Unfinished runs of one step while the summary is built. */
    private static final class Counts {

        private final String stepCode;
        private int running;
        private int queued;
        private int retryWait;
        private int held;
        private int failed;

        Counts(String stepCode) {
            this.stepCode = stepCode;
        }

        void add(State state, int runs) {
            switch (state) {
                case RUNNING -> running += runs;
                case QUEUED -> queued += runs;
                case RETRY_WAIT -> retryWait += runs;
                case HELD -> held += runs;
                case FAILED -> failed += runs;
                case COMPLETED, COMPLETED_WITH_GAPS ->
                        throw new IllegalArgumentException("Completed runs are not queued at a step");
            }
        }

        StepQueue toQueue(int step, int limit) {
            return new StepQueue(step, stepCode, running, queued, retryWait, held, failed, limit);
        }
    }
}
