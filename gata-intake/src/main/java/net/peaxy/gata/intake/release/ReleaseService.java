package net.peaxy.gata.intake.release;

import net.peaxy.gata.core.release.Channel;
import net.peaxy.gata.core.release.ReleaseName;
import net.peaxy.gata.intake.embedding.EmbeddingProperties;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceService;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import net.peaxy.gata.intake.search.EvaluationService;
import net.peaxy.gata.intake.search.EvaluationSet;
import net.peaxy.gata.intake.version.AppVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Builds and manages releases. A build is decided and recorded in one transaction (selection, the
 * next sequence number, the pin on the included runs) and then written on a virtual thread, so the
 * request returns at once with the BUILDING release; its status shows when the package is ready.
 */
@Service
public class ReleaseService {

    private static final Logger LOG = LoggerFactory.getLogger(ReleaseService.class);

    private final ReleaseRepository repository;
    private final ReleaseBuilder builder;
    private final EmbeddingSpaceService spaces;
    private final EmbeddingProperties embedding;
    private final EvaluationService evaluations;
    private final ObjectStoreService store;
    private final ReleaseProperties props;
    private final AppVersion version;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final ExecutorService builds = Executors.newVirtualThreadPerTaskExecutor();
    /** Names this process in gata_releases.worker_id: host and pid, as the JVM reports them. */
    private final String workerId = ManagementFactory.getRuntimeMXBean().getName();

    public ReleaseService(ReleaseRepository repository, ReleaseBuilder builder, EmbeddingSpaceService spaces,
                          EmbeddingProperties embedding, EvaluationService evaluations, ObjectStoreService store,
                          ReleaseProperties props, AppVersion version, TransactionTemplate tx, JsonMapper json) {
        this.repository = repository;
        this.builder = builder;
        this.spaces = spaces;
        this.embedding = embedding;
        this.evaluations = evaluations;
        this.store = store;
        this.props = props;
        this.version = version;
        this.tx = tx;
        this.json = json;
    }

    /** A build this process started before it stopped never finishes; mark it so it can be built again. */
    @EventListener(ApplicationReadyEvent.class)
    public void failAbandonedBuilds() {
        int n = repository.failAbandoned(workerId);
        if (n > 0) {
            LOG.warn("{} release builds of a previous run of {} were left BUILDING and are now FAILED", n, workerId);
        }
    }

    /**
     * Starts a build of the project's ACTIVE documents in the ACTIVE embedding space.
     *
     * @throws ReleaseApiException.Blocked      a required document does not qualify, or PRODUCTION would be incomplete
     * @throws ReleaseApiException.InvalidState a build of the project is running
     */
    public ReleaseRow start(UUID projectId, Channel channel) {
        EmbeddingSpace space = spaces.activeSpace().orElseThrow(ReleaseApiException.NoActiveSpace::new);
        BuildInput input = tx.execute(status -> {
            ReleaseRepository.ProjectInfo project = repository.lockProject(projectId)
                    .orElseThrow(() -> new ReleaseApiException.ProjectNotFound(projectId));
            if (repository.building(projectId)) {
                throw new ReleaseApiException.InvalidState("A release of project " + projectId + " is being built");
            }
            ReleaseDecision decision = ReleaseDecision.of(repository.candidates(projectId, space.id()), channel);
            int sequence = repository.nextSequence(projectId);
            ReleaseName name = new ReleaseName(project.customerObjectName(), project.objectName(), sequence);
            String instruction = embedding.querySpec(repository.queryInstruction(projectId).orElse(null)).instruction();
            UUID id = repository.insertBuilding(projectId, sequence, name.toString(), channel, decision.complete(),
                    space.id(), space.spec().fingerprint(), version.version(), workerId,
                    "{\"maxEdge\":%d,\"imageQuality\":%s}".formatted(props.maxEdge(), props.imageQuality()));
            repository.insertDocuments(id, decision);
            return new BuildInput(id, project, name, channel, decision, space, instruction, Instant.now());
        });
        builds.submit(() -> run(input));
        return get(input.releaseId());
    }

    private void run(BuildInput input) {
        try {
            builder.build(input);
        } catch (Exception e) {
            LOG.error("Release {} failed", input.name(), e);
            repository.markFailed(input.releaseId(), e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    public ReleaseRow get(UUID releaseId) {
        return repository.find(releaseId).orElseThrow(() -> new ReleaseApiException.NotFound(releaseId));
    }

    public List<ReleaseRow> list(UUID projectId) {
        return repository.list(projectId);
    }

    /** The manifest and signature as written to the package. */
    public ReleaseRepository.ManifestBytes manifest(UUID releaseId) {
        get(releaseId);
        return repository.manifest(releaseId)
                .orElseThrow(() -> new ReleaseApiException.InvalidState("Release " + releaseId + " has no manifest yet"));
    }

    public ReleaseRow publish(UUID releaseId) {
        if (!repository.transition(releaseId, ReleaseStatus.BUILT, ReleaseStatus.PUBLISHED)) {
            throw new ReleaseApiException.InvalidState("Only a BUILT release can be published; release "
                    + releaseId + " is " + get(releaseId).status());
        }
        return get(releaseId);
    }

    /** Withdraws the release and ends its pin on runs. */
    public ReleaseRow retire(UUID releaseId) {
        if (!repository.transition(releaseId, ReleaseStatus.PUBLISHED, ReleaseStatus.RETIRED)
                && !repository.transition(releaseId, ReleaseStatus.BUILT, ReleaseStatus.RETIRED)) {
            throw new ReleaseApiException.InvalidState("Only a BUILT or PUBLISHED release can be retired; release "
                    + releaseId + " is " + get(releaseId).status());
        }
        return get(releaseId);
    }

    /** Deletes a release that was never published, and its package. */
    public void delete(UUID releaseId) {
        ReleaseRow row = get(releaseId);
        if (!repository.delete(releaseId)) {
            throw new ReleaseApiException.InvalidState("Only a BUILT or FAILED release can be deleted; release "
                    + releaseId + " is " + row.status() + ". Retire a published release instead.");
        }
        if (row.packageKey() != null) {
            store.delete(row.packageKey());
        }
    }

    /** The package's bytes, with its row for the response headers. The caller closes the stream. */
    public InputStream openPackage(ReleaseRow row) {
        if (row.packageKey() == null) {
            throw new ReleaseApiException.InvalidState("Release " + row.id() + " has no package (" + row.status() + ")");
        }
        return store.open(row.packageKey());
    }

    public void setReleaseRequired(UUID documentId, boolean required) {
        if (!repository.setReleaseRequired(documentId, required)) {
            throw new ReleaseApiException.DocumentNotFound(documentId);
        }
    }

    /**
     * Stores the project's evaluation set, in YAML or JSON as {@code POST /api/v1/search/evaluate}
     * takes it, after the evaluation service has read it. Its projects field is ignored: the set
     * always runs against its own project.
     */
    public int putEvaluationSet(UUID projectId, String body) {
        EvaluationSet set;
        try {
            set = evaluations.parse(body);
        } catch (RuntimeException e) {
            throw new ReleaseApiException.Invalid(e.getMessage());
        }
        int questions = set.questions() == null ? 0 : set.questions().size();
        if (questions == 0) {
            throw new ReleaseApiException.Invalid("The evaluation set has no questions");
        }
        EvaluationSet own = new EvaluationSet(List.of(projectId), set.k(), set.modes(), set.questionWeights(),
                set.maxQuestions(), set.questions());
        tx.executeWithoutResult(status -> {
            repository.lockProject(projectId).orElseThrow(() -> new ReleaseApiException.ProjectNotFound(projectId));
            repository.putEvaluationSet(projectId, json.writeValueAsString(own), questions);
        });
        return questions;
    }
}
