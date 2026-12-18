package net.peaxy.gata.intake.embedding.space;

import net.peaxy.gata.core.embedding.Canary;
import net.peaxy.gata.core.embedding.CanaryResult;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.embedding.EmbeddingProperties;
import net.peaxy.gata.intake.embedding.EmbeddingService;
import net.peaxy.gata.core.embedding.EmbeddingSpec;
import net.peaxy.gata.core.embedding.QuerySpec;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace.IndexPrecision;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace.SpaceStatus;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace.Variant;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceRepository.CheckRow;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceRepository.SpaceRow;
import net.peaxy.gata.intake.version.AppVersion;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Registers, checks, activates, and retires embedding spaces.
 *
 * <p>This instance serves one model, the configured one ({@link EmbeddingSpec} bean). Its space is
 * the only one it can check or embed in; other spaces are listed and managed but not served.
 *
 * <p>Model calls never happen inside a transaction: canaries are embedded first, then stored in
 * one short transaction, so a slow embedding server never holds a database connection. Index DDL
 * runs outside a transaction because {@code CREATE INDEX CONCURRENTLY} requires it.
 */
@Service
public class EmbeddingSpaceService {

    private static final Logger LOG = LoggerFactory.getLogger(EmbeddingSpaceService.class);

    /**
     * @param created true when this call stored the space; false when it existed (or another
     *                instance stored it first)
     * @param check   the REGISTER check of a space created by this call; null otherwise
     */
    public record Registration(EmbeddingSpace space, boolean created, @Nullable CheckOutcome check) {
    }

    /** A recorded check with its per-canary cosines, which the stored row does not keep. */
    public record CheckOutcome(CheckRow row, CanaryResult result) {
    }

    private final EmbeddingSpaceRepository repository;
    private final EmbeddingService embeddings;
    private final EmbeddingProperties props;
    private final EmbeddingSpec configured;
    private final CanaryTexts canaryTexts;
    private final AppVersion version;
    private final TransactionTemplate tx;

    public EmbeddingSpaceService(EmbeddingSpaceRepository repository, EmbeddingService embeddings,
                                 EmbeddingProperties props, EmbeddingSpec configured, CanaryTexts canaryTexts,
                                 AppVersion version, TransactionTemplate tx) {
        this.repository = repository;
        this.embeddings = embeddings;
        this.props = props;
        this.configured = configured;
        this.canaryTexts = canaryTexts;
        this.version = version;
        this.tx = tx;
    }

    public EmbeddingSpec configuredSpec() {
        return configured;
    }

    public List<SpaceRow> list() {
        return repository.findAllWithState();
    }

    public EmbeddingSpace get(short id) {
        return repository.findById(id).orElseThrow(() -> new EmbeddingSpaceException.NotFound(id));
    }

    /** Spaces that receive vectors: the ACTIVE one and any BUILDING ones. */
    public List<EmbeddingSpace> receiving() {
        return repository.findReceiving();
    }

    /**
     * Vectors active chunks lack in the space, content and questions together: what activating it
     * would leave unsearchable.
     */
    public long missingActiveVectors(short spaceId) {
        return repository.countActiveMissingVectors(spaceId);
    }

    /** The space searches use, if one is ACTIVE. */
    public Optional<EmbeddingSpace> activeSpace() {
        return repository.findActive();
    }

    /** The configured model's space, if it is registered. */
    public Optional<EmbeddingSpace> configuredSpace() {
        return repository.findByFingerprint(configured.fingerprint());
    }

    /**
     * Makes sure the configured model has a space with valid indexes. A new space is ACTIVE when
     * no space is, otherwise BUILDING (vectors are added, searches keep using the ACTIVE one until
     * it is activated). A RETIRED space of the same model becomes BUILDING again.
     *
     * @throws LlmException when a new space's canaries cannot be embedded
     */
    public Registration ensureConfigured() {
        Optional<EmbeddingSpace> existing = configuredSpace();
        if (existing.isPresent()) {
            EmbeddingSpace space = existing.get();
            if (space.status() == SpaceStatus.RETIRED) {
                space = tx.execute(status -> {
                    repository.lockSpaces();
                    repository.setStatus(existing.get().id(), SpaceStatus.BUILDING);
                    return get(existing.get().id());
                });
                LOG.info("Embedding space {} ({}) was RETIRED; it is BUILDING again. Its vectors were removed when it"
                        + " was retired, so documents need embedding (step 700) before it can be activated.",
                        space.id(), space.name());
            }
            warnOnQueryFormatDrift(space);
            ensureIndexes(space);
            return new Registration(space, false, null);
        }

        // Embed before the transaction: the HTTP call may take seconds and must not hold a connection.
        QuerySpec canaryQuery = props.canaryQuerySpec();
        List<CanaryTexts.Text> texts = canaryTexts.all();
        List<float[]> references = embeddings.embedInputs(
                texts.stream().map(t -> Canary.input(t.role(), t.text(), configured, canaryQuery)).toList());
        List<Canary> canaries = new ArrayList<>(texts.size());
        for (int i = 0; i < texts.size(); i++) {
            CanaryTexts.Text t = texts.get(i);
            canaries.add(new Canary(t.canaryNo(), t.role(), t.text(), references.get(i)));
        }

        Registration registration = tx.execute(status -> {
            repository.lockSpaces();
            Optional<EmbeddingSpace> raced = configuredSpace();
            if (raced.isPresent()) {
                return new Registration(raced.get(), false, null); // another instance registered it first
            }
            SpaceStatus initial = repository.findActive().isPresent() ? SpaceStatus.BUILDING : SpaceStatus.ACTIVE;
            EmbeddingSpace space = repository.insert(configured, props.queryTemplate(), props.canaryInstruction(),
                    props.maxInputTokens(), props.specialTokens(), IndexPrecision.forDimension(configured.dimension()),
                    props.minCanaryCosine(), initial);
            repository.insertCanaries(space.id(), canaries);
            return new Registration(space, true, null);
        });
        EmbeddingSpace space = registration.space();
        ensureIndexes(space);
        if (!registration.created()) {
            return registration;
        }
        LOG.info("Registered embedding space {} ({}) as {}: {} canaries, fingerprint {}", space.id(), space.name(),
                space.status(), canaries.size(), space.fingerprint());
        if (space.status() == SpaceStatus.BUILDING) {
            repository.findActive().ifPresent(active -> LOG.warn("Embedding space {} ({}) is ACTIVE and serves"
                    + " searches; the configured model's space {} is BUILDING. Embed the documents again (step 700),"
                    + " then POST /api/v1/embedding-spaces/{}/activate.", active.id(), active.name(), space.id(), space.id()));
        }
        // The first check embeds the canaries a second time: it proves the server is deterministic
        // enough for the threshold before any document is embedded.
        return new Registration(space, true, check(space.id(), CheckContext.REGISTER));
    }

    /**
     * Builds the indexes of every space that receives vectors, the configured model's or not. Needs
     * only the database, so it runs at startup whatever the embedding server's state.
     */
    public void ensureReceivingIndexes() {
        repository.findReceiving().forEach(this::ensureIndexes);
    }

    /**
     * Embeds the space's canaries again and records how closely they match. Only the configured
     * model's space can be checked.
     */
    public CheckOutcome check(short spaceId, CheckContext context) {
        EmbeddingSpace space = requireServed(get(spaceId));
        List<Canary> canaries = repository.canaries(space.id());
        EmbeddingSpec spec = space.spec();
        QuerySpec canaryQuery = space.canaryQuerySpec();
        List<float[]> vectors = embeddings.embedInputs(canaries.stream().map(c -> c.input(spec, canaryQuery)).toList());
        CanaryResult result = CanaryResult.compare(canaries, vectors, space.minCanaryCosine());
        CheckRow row = repository.insertCheck(space.id(), context, props.url().toString(), props.model(),
                version.version(), result);
        if (result.passed()) {
            LOG.info("Canary check {} of embedding space {} ({}): passed, lowest cosine {} (canary {})", context,
                    space.id(), space.name(), "%.6f".formatted(result.minCosine()), result.worstCanaryNo());
        } else {
            LOG.error("Canary check {} of embedding space {} ({}): FAILED, canary {} has cosine {} below {}. The server"
                            + " at {} does not produce this space's vectors.", context, space.id(), space.name(),
                    result.worstCanaryNo(), "%.6f".formatted(result.minCosine()), space.minCanaryCosine(), props.url());
        }
        return new CheckOutcome(row, result);
    }

    /**
     * A passing check of the space, run now: what step 700 and backfills call before embedding.
     *
     * @throws EmbeddingSpaceException.CanaryMismatch when the server's vectors differ
     */
    public CheckRow requirePassingCheck(short spaceId, CheckContext context) {
        CheckOutcome outcome = check(spaceId, context);
        if (!outcome.result().passed()) {
            throw new EmbeddingSpaceException.CanaryMismatch(get(spaceId), outcome.result());
        }
        return outcome.row();
    }

    /**
     * Makes the space ACTIVE and retires the previous one. Searches use it from the next query.
     * Refused unless it is the configured model's space (queries are embedded with that model),
     * its latest check passed, and every active chunk and question has a vector in it.
     */
    public EmbeddingSpace activate(short spaceId) {
        EmbeddingSpace space = requireServed(get(spaceId));
        if (space.isActive()) {
            return space;
        }
        if (space.status() == SpaceStatus.RETIRED) {
            throw new EmbeddingSpaceException.InvalidState("Embedding space " + spaceId + " is RETIRED; restart with"
                    + " its model configured to make it BUILDING, embed the documents, then activate it");
        }
        Optional<CheckRow> lastCheck = repository.latestCheck(spaceId);
        if (lastCheck.isEmpty() || !lastCheck.get().passed()) {
            throw new EmbeddingSpaceException.NotReady("Embedding space " + spaceId + " has no passing canary check;"
                    + " POST /api/v1/embedding-spaces/" + spaceId + "/check first");
        }
        return tx.execute(status -> {
            repository.lockSpaces();
            long missing = repository.countActiveMissingVectors(spaceId);
            if (missing > 0) {
                throw new EmbeddingSpaceException.NotReady(missing + " vectors of active chunks and their questions"
                        + " are missing in embedding space " + spaceId + "; embed them (step 700 or a backfill) before"
                        + " activating it");
            }
            repository.activate(spaceId);
            EmbeddingSpace activated = get(spaceId);
            LOG.info("Embedding space {} ({}) is ACTIVE", activated.id(), activated.name());
            return activated;
        });
    }

    /** Stops a BUILDING space from receiving vectors. The ACTIVE space is retired only by activating another. */
    public EmbeddingSpace retire(short spaceId) {
        return tx.execute(status -> {
            repository.lockSpaces();
            EmbeddingSpace space = get(spaceId);
            switch (space.status()) {
                case ACTIVE -> throw new EmbeddingSpaceException.InvalidState("Embedding space " + spaceId
                        + " is ACTIVE; activate another space to retire it");
                case RETIRED -> {
                    return space;
                }
                case BUILDING -> repository.setStatus(spaceId, SpaceStatus.RETIRED);
            }
            return get(spaceId);
        });
    }

    /** Deletes a RETIRED space with its indexes, canaries, checks, and vectors. */
    public void delete(short spaceId) {
        EmbeddingSpace space = get(spaceId);
        if (space.status() != SpaceStatus.RETIRED) {
            throw new EmbeddingSpaceException.InvalidState("Embedding space " + spaceId + " is " + space.status()
                    + "; only a RETIRED space can be deleted");
        }
        for (Variant variant : Variant.values()) {
            repository.execute(space.dropIndexSql(variant));
        }
        repository.execute(space.dropLegacyIndexSql());
        if (!repository.deleteRetired(spaceId)) {
            throw new EmbeddingSpaceException.InvalidState("Embedding space " + spaceId + " changed status while it"
                    + " was being deleted; its indexes are dropped and are rebuilt when it is registered again");
        }
        LOG.info("Deleted embedding space {} ({})", space.id(), space.name());
    }

    /**
     * Creates the space's two HNSW indexes, rebuilding one that an earlier concurrent build left
     * INVALID ({@code CREATE INDEX ... IF NOT EXISTS} would keep the broken one). Then drops the
     * single index the space had before it had one per variant: only once both are valid, so
     * searches always have an index to use.
     */
    void ensureIndexes(EmbeddingSpace space) {
        boolean allValid = true;
        for (Variant variant : Variant.values()) {
            allValid &= ensureIndex(space, variant);
        }
        if (allValid && repository.legacyIndexExists(space)) {
            repository.execute(space.dropLegacyIndexSql());
            LOG.info("Dropped index {} of embedding space {}: content and questions have an index each",
                    space.legacyIndexName(), space.id());
        }
    }

    /** @return whether the index is valid afterwards */
    private boolean ensureIndex(EmbeddingSpace space, Variant variant) {
        String name = space.indexName(variant);
        Optional<Boolean> valid = repository.indexValid(space, variant);
        if (valid.isPresent() && valid.get()) {
            return true;
        }
        if (valid.isPresent()) {
            LOG.warn("Index {} of embedding space {} is INVALID (an earlier build failed); rebuilding it", name, space.id());
            repository.execute(space.dropIndexSql(variant));
        }
        long start = System.nanoTime();
        repository.execute(space.createIndexSql(variant));
        LOG.info("Built index {} for embedding space {} in {} ms", name, space.id(), (System.nanoTime() - start) / 1_000_000);
        return repository.indexValid(space, variant).orElse(false);
    }

    private EmbeddingSpace requireServed(EmbeddingSpace space) {
        if (!space.fingerprint().equals(configured.fingerprint())) {
            throw new EmbeddingSpaceException.NotServed(space, configured.fingerprint());
        }
        return space;
    }

    /**
     * The query template and canary instruction are fixed when a space is registered. Configuration
     * that changed them afterwards does not change the space; queries keep using the stored values.
     */
    private void warnOnQueryFormatDrift(EmbeddingSpace space) {
        if (!space.queryTemplate().equals(props.queryTemplate())) {
            LOG.warn("gata.llm.embedding.query-template differs from embedding space {} ({}), which keeps {}."
                    + " Queries use the space's template; a different template needs a new space.", space.id(),
                    space.name(), space.queryTemplate().replace("\n", "\\n"));
        }
        if (!space.canaryInstruction().equals(props.canaryInstruction())) {
            LOG.warn("gata.llm.embedding.canary-instruction differs from embedding space {} ({}); its canaries keep"
                    + " the instruction they were registered with.", space.id(), space.name());
        }
    }
}
