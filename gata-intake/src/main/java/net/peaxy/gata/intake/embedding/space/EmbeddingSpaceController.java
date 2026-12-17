package net.peaxy.gata.intake.embedding.space;

import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceRepository.CheckRow;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceRepository.SpaceRow;
import net.peaxy.gata.intake.security.access.PlatformOnly;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * Embedding spaces: what is registered, which serves searches, and whether the embedding server
 * still reproduces a space's vectors.
 *
 * <pre>
 * GET    /api/v1/embedding-spaces              every space with its index state and latest check
 * GET    /api/v1/embedding-spaces/{id}
 * POST   /api/v1/embedding-spaces/register     registers the configured model (201) or returns its space (200)
 * POST   /api/v1/embedding-spaces/{id}/check   runs a canary check now
 * POST   /api/v1/embedding-spaces/{id}/activate
 * POST   /api/v1/embedding-spaces/{id}/retire
 * DELETE /api/v1/embedding-spaces/{id}         a RETIRED space, with its indexes and vectors
 * </pre>
 *
 * <p>Spaces are shared by every customer of a deployment (docs/intake/tenancy-readiness.md), so every
 * endpoint is for platform keys only.
 */
@RestController
@RequestMapping("/api/v1/embedding-spaces")
public class EmbeddingSpaceController {

    /**
     * @param configured true for the space of the model this instance is configured with; only it
     *                   can be checked or activated here
     * @param indexNames its two HNSW indexes, content first
     * @param indexValid true when both exist and are valid; null when either does not exist
     */
    public record SpaceView(short id, String name, String status, boolean configured, String fingerprint,
                            String modelId, String modelRevision, int dimension, String pooling, boolean normalized,
                            String documentTemplate, String queryTemplate, String canaryInstruction,
                            String tokenizerSha256, int maxInputTokens, int specialTokens, List<String> indexNames,
                            String indexPrecision, @Nullable Boolean indexValid, double minCanaryCosine,
                            Instant created, @Nullable Instant activatedAt, @Nullable Instant retiredAt,
                            @Nullable CheckView lastCheck) {
    }

    /** @param cosines per canary, in canary order; empty when read back from storage, which keeps only the lowest */
    public record CheckView(String id, Instant checkedAt, String context, String url, String servedModel,
                            String buildVersion, double minCosine, int worstCanaryNo, boolean passed,
                            List<Double> cosines) {

        static CheckView of(CheckRow row, List<Double> cosines) {
            return new CheckView(row.id().toString(), row.checkedAt(), row.context().name(), row.url(),
                    row.servedModel(), row.buildVersion(), row.minCosine(), row.worstCanaryNo(), row.passed(), cosines);
        }
    }

    public record RegistrationView(SpaceView space, boolean created, @Nullable CheckView check) {
    }

    private final EmbeddingSpaceService spaces;

    public EmbeddingSpaceController(EmbeddingSpaceService spaces) {
        this.spaces = spaces;
    }

    @PlatformOnly
    @GetMapping
    public List<SpaceView> list() {
        String configured = spaces.configuredSpec().fingerprint();
        return spaces.list().stream().map(row -> view(row, configured)).toList();
    }

    @PlatformOnly
    @GetMapping("/{id}")
    public SpaceView get(@PathVariable short id) {
        return find(id);
    }

    @PlatformOnly
    @PostMapping("/register")
    public ResponseEntity<RegistrationView> register() {
        EmbeddingSpaceService.Registration r = spaces.ensureConfigured();
        RegistrationView body = new RegistrationView(find(r.space().id()), r.created(),
                r.check() == null ? null : CheckView.of(r.check().row(), r.check().result().cosines()));
        return ResponseEntity.status(r.created() ? HttpStatus.CREATED : HttpStatus.OK).body(body);
    }

    /** 200 with passed=false when the server's vectors differ: the check itself succeeded. */
    @PlatformOnly
    @PostMapping("/{id}/check")
    public CheckView check(@PathVariable short id) {
        EmbeddingSpaceService.CheckOutcome outcome = spaces.check(id, CheckContext.MANUAL);
        return CheckView.of(outcome.row(), outcome.result().cosines());
    }

    @PlatformOnly
    @PostMapping("/{id}/activate")
    public SpaceView activate(@PathVariable short id) {
        spaces.activate(id);
        return find(id);
    }

    @PlatformOnly
    @PostMapping("/{id}/retire")
    public SpaceView retire(@PathVariable short id) {
        spaces.retire(id);
        return find(id);
    }

    @PlatformOnly
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable short id) {
        spaces.delete(id);
        return ResponseEntity.noContent().build();
    }

    private SpaceView find(short id) {
        String configured = spaces.configuredSpec().fingerprint();
        return spaces.list().stream()
                .filter(row -> row.space().id() == id)
                .findFirst()
                .map(row -> view(row, configured))
                .orElseThrow(() -> new EmbeddingSpaceException.NotFound(id));
    }

    private static SpaceView view(SpaceRow row, String configuredFingerprint) {
        EmbeddingSpace s = row.space();
        return new SpaceView(s.id(), s.name(), s.status().name(), s.fingerprint().equals(configuredFingerprint),
                s.fingerprint(), s.spec().modelId(), s.spec().modelRevision(), s.spec().dimension(),
                s.spec().pooling().name(), s.spec().normalized(), s.spec().documentTemplate(), s.queryTemplate(),
                s.canaryInstruction(), s.spec().tokenizerSha256(), s.maxInputTokens(), s.specialTokens(),
                s.indexNames(), s.indexPrecision().sqlType(), row.indexValid(), s.minCanaryCosine(), s.created(),
                s.activatedAt(), s.retiredAt(), row.lastCheck() == null ? null : CheckView.of(row.lastCheck(), List.of()));
    }
}
