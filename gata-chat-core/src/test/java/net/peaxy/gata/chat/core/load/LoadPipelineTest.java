package net.peaxy.gata.chat.core.load;

import net.peaxy.gata.chat.core.error.ChatException;
import net.peaxy.gata.chat.core.files.FileStore;
import net.peaxy.gata.chat.core.store.LoadedRelease;
import net.peaxy.gata.chat.core.store.SampleRelease;
import net.peaxy.gata.core.embedding.EmbeddingClient;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.core.llm.OpenAiCompatibleClient;
import net.peaxy.gata.core.release.Channel;
import net.peaxy.gata.core.release.Evaluation;
import net.peaxy.gata.core.release.ManifestSigner;
import net.peaxy.gata.core.release.ManifestVerifier;
import net.peaxy.gata.core.release.ReleaseException;
import net.peaxy.gata.core.release.ReleaseValidator;
import net.peaxy.gata.core.release.SignatureAlgorithm;
import net.peaxy.gata.core.release.SigningKeys;
import net.peaxy.gata.core.util.Hashes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The load steps with gata-core's real checks; only the store, the file store and the model are stand-ins. */
class LoadPipelineTest {

    private static final class MemoryFiles implements FileStore {

        final Map<String, byte[]> stored = new HashMap<>();
        int puts;
        boolean down;

        @Override
        public boolean contains(String sha256) {
            return stored.containsKey(sha256);
        }

        @Override
        public void put(String sha256, long size, Content content) {
            if (down && puts > 0) {
                throw new ChatException.Unavailable("The object store does not answer", new IOException());
            }
            try (InputStream in = content.open()) {
                byte[] bytes = in.readAllBytes();
                assertThat(bytes).hasSize((int) size);
                assertThat(Hashes.sha256Hex(bytes)).isEqualTo(sha256);
                stored.put(sha256, bytes);
                puts++;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override
        public void delete(Collection<String> sha256s) {
            stored.keySet().removeAll(sha256s);
        }
    }

    @TempDir
    Path dir;

    private final UUID project = UUID.randomUUID();
    private final InMemoryReleaseStore store = new InMemoryReleaseStore();
    private final MemoryFiles files = new MemoryFiles();
    private final List<LoadStep> steps = new ArrayList<>();
    private FakeEmbeddingServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = new FakeEmbeddingServer(SampleRelease.small(project, 1)::embed);
    }

    @AfterEach
    void stopServer() {
        server.close();
    }

    private LoadPipeline pipeline(ManifestVerifier verifier, int keepPrevious) {
        var client = new OpenAiCompatibleClient.Settings(server.url(), null, Duration.ofSeconds(5), Duration.ofSeconds(5),
                0, Duration.ZERO);
        return new LoadPipeline(verifier, store, files,
                spec -> new EmbeddingClient(new EmbeddingClient.Settings(client, "test", 8), spec, new JsonMapper()),
                new LoadPipeline.Settings(new ReleaseValidator.Settings(Set.of(Channel.QA)), 0.05, keepPrevious));
    }

    private LoadPipeline pipeline() {
        return pipeline(new ManifestVerifier(Map.of(), false), 1);
    }

    private LoadPipeline.Report load(SampleRelease sample) throws IOException {
        return pipeline().load(sample.write(dir), steps::add);
    }

    private SampleRelease loaded(int sequence) throws IOException {
        SampleRelease sample = SampleRelease.small(project, sequence);
        load(sample);
        return sample;
    }

    private UUID activeId() {
        return store.active(project).orElseThrow().release().id();
    }

    private void assertFails(SampleRelease sample, LoadFailure reason, LoadStep at) {
        steps.clear();
        assertThatThrownBy(() -> load(sample)).satisfies(e -> assertThat(LoadFailure.of(e)).isEqualTo(reason));
        assertThat(steps.getLast()).isEqualTo(at);
    }

    @Test
    void aPackageBecomesTheActiveRelease() throws IOException {
        SampleRelease sample = SampleRelease.small(project, 1).withEvaluation();
        LoadPipeline.Report report = load(sample);
        assertThat(steps).containsExactly(LoadStep.values());
        assertThat(activeId()).isEqualTo(sample.id);
        assertThat(report.release().id()).isEqualTo(sample.id);
        assertThat(report.keyId()).isNull();
        assertThat(report.removed()).isEmpty();
        assertThat(files.stored).containsOnlyKeys(Hashes.sha256Hex(sample.pdf), sample.images.getFirst().sha256());
        assertThat(report.evaluation()).isNotNull();
        assertThat(report.evaluation().warnings()).isEmpty();
        assertThat(report.evaluation().scores()).hasSize(2).allSatisfy(s -> assertThat(s.mrr()).isEqualTo(1));
    }

    @Test
    void aReleaseWithoutAnEvaluationSetLoads() throws IOException {
        assertThat(load(SampleRelease.small(project, 1)).evaluation()).isNull();
        assertThat(steps).doesNotContain(LoadStep.EVALUATE).endsWith(LoadStep.ACTIVATE);
    }

    // ---------------------------------------------------------------- refusals

    @Test
    void theSignatureDecidesBeforeTheContent() throws Exception {
        KeyPair trusted = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        KeyPair other = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Map<String, PublicKey> keys = Map.of(SigningKeys.keyId(trusted.getPublic()), trusted.getPublic());
        LoadPipeline strict = pipeline(new ManifestVerifier(keys, true), 1);
        SampleRelease sample = SampleRelease.small(project, 1);

        assertThatThrownBy(() -> strict.load(sample.write(dir), steps::add)).isInstanceOf(ReleaseException.Unsigned.class);
        sample.signer = signer(other);
        assertThatThrownBy(() -> strict.load(sample.write(dir), steps::add))
                .isInstanceOf(ReleaseException.SignatureInvalid.class);
        assertThat(steps).containsOnly(LoadStep.VERIFY);
        assertThat(files.puts).isZero();

        sample.signer = signer(trusted);
        assertThat(strict.load(sample.write(dir), steps::add).keyId()).isEqualTo(SigningKeys.keyId(trusted.getPublic()));
    }

    private static ManifestSigner signer(KeyPair pair) {
        return new ManifestSigner(new SigningKeys.KeyPair(pair.getPrivate(), pair.getPublic(),
                SigningKeys.keyId(pair.getPublic()), SignatureAlgorithm.of(pair.getPublic())));
    }

    @Test
    void whatDoesNotPassLeavesTheActiveReleaseInService() throws IOException {
        SampleRelease active = loaded(1);
        Map<String, byte[]> before = Map.copyOf(files.stored);
        SampleRelease next = SampleRelease.small(project, 2);
        next.pdf = "another edition".getBytes(StandardCharsets.UTF_8);

        next.channel = Channel.VALIDATION;
        assertFails(next, LoadFailure.CHANNEL_REFUSED, LoadStep.VALIDATE);
        next.channel = Channel.QA;
        next.questionVectors.add(next.axis(0));
        assertFails(next, LoadFailure.PACKAGE_INVALID, LoadStep.VALIDATE);
        next.questionVectors.removeLast();

        server.vectors = text -> next.axis(1);
        assertFails(next, LoadFailure.CANARY_FAILED, LoadStep.CANARIES);
        server.vectors = text -> new float[]{1, 0};
        assertFails(next, LoadFailure.EMBEDDING_REJECTED, LoadStep.CANARIES);
        server.vectors = text -> null;
        assertFails(next, LoadFailure.UNAVAILABLE, LoadStep.CANARIES);
        server.vectors = next::embed;

        assertFails(active, LoadFailure.CONFLICT, LoadStep.VERIFY);
        assertThat(activeId()).isEqualTo(active.id);
        assertThat(files.stored).isEqualTo(before);
        load(next);
        assertThat(activeId()).isEqualTo(next.id);
    }

    @Test
    void aFailureAfterWritingTakesTheNewReleaseBack() throws IOException {
        SampleRelease active = loaded(1);
        Map<String, byte[]> before = Map.copyOf(files.stored);
        SampleRelease next = SampleRelease.small(project, 2).withEvaluation();
        next.pdf = "another edition".getBytes(StandardCharsets.UTF_8);

        files.down = true;
        assertFails(next, LoadFailure.UNAVAILABLE, LoadStep.FILES);
        files.down = false;
        // The server stops between the canaries and the evaluation.
        server.vectors = text -> text.equals(SampleRelease.CANARY) ? next.axis(0) : null;
        assertFails(next, LoadFailure.UNAVAILABLE, LoadStep.EVALUATE);

        assertThat(store.releases(project)).extracting(LoadedRelease::id).containsExactly(active.id);
        assertThat(files.stored).as("the shared image stays, the new manual goes").isEqualTo(before);
        assertThat(activeId()).isEqualTo(active.id);
    }

    // ---------------------------------------------------------------- evaluation

    @Test
    void aDropBelowTheBaselineWarnsAndStillLoads() throws IOException {
        SampleRelease sample = SampleRelease.small(project, 1).withEvaluation();
        // The drain plug question lands on the pump chunk, so its answer is not the first result.
        server.vectors = text -> sample.axis(text.contains("filter element") ? 1 : 0);
        EvaluationResult result = load(sample).evaluation();
        assertThat(result).isNotNull();
        assertThat(result.scores().getFirst().hitRate()).containsEntry(1, 0.5).containsEntry(5, 1.0);
        assertThat(result.warnings()).contains("VECTOR w0.9 q2: hit rate at 1 is 0.5, the baseline is 1.0")
                .noneMatch(w -> w.contains("hit rate at 5"));
        assertThat(activeId()).isEqualTo(sample.id);
    }

    @Test
    void aDropOfExactlyTheMarginIsNoWarning() {
        Evaluation.Baseline baseline = new Evaluation.Baseline("KEYWORD", net.peaxy.gata.core.search.SearchMode.KEYWORD,
                0, 0, 10, new TreeMap<>(Map.of(1, 0.55, 10, 0.6)), 0.5, 0);
        // Rank 1 for half of the questions, none for the others
        var score = ReleaseEvaluation.score(baseline, List.of(1, 0), 0.05);
        assertThat(score.warnings()).containsExactly("KEYWORD: hit rate at 10 is 0.5, the baseline is 0.6");
        assertThat(score.missed()).isEqualTo(1);
    }

    // ---------------------------------------------------------------- removing

    @Test
    void olderReleasesGoAfterTheSwitch() throws IOException {
        SampleRelease first = SampleRelease.small(project, 1);
        first.pdf = "first edition".getBytes(StandardCharsets.UTF_8);
        load(first);
        SampleRelease second = loaded(2);
        SampleRelease third = SampleRelease.small(project, 3);
        assertThat(load(third).removed()).containsExactly(first.id);
        assertThat(store.releases(project)).extracting(LoadedRelease::id).containsExactly(third.id, second.id);
        assertThat(files.stored).doesNotContainKey(Hashes.sha256Hex(first.pdf)).containsKey(Hashes.sha256Hex(third.pdf));

        // Rolled back to 2, so 2 is what a later rollback returns to, although 3 is newer.
        store.rollback(project);
        assertThat(load(SampleRelease.small(project, 4)).removed()).containsExactly(third.id);
    }

    @Test
    void theNumberOfKeptReleasesIsASetting() throws IOException {
        LoadPipeline three = pipeline(new ManifestVerifier(Map.of(), false), 3);
        for (int sequence = 1; sequence <= 5; sequence++) {
            three.load(SampleRelease.small(project, sequence).write(dir), steps::add);
        }
        assertThat(store.releases(project)).extracting(r -> r.manifest().sequence()).containsExactly(5, 4, 3, 2);
    }

    @Test
    void nothingIsRemovedWhileAReleaseLoads() throws Exception {
        LoadPipeline pipeline = pipeline();
        SampleRelease first = SampleRelease.small(project, 1);
        pipeline.load(first.write(dir), steps::add);
        CountDownLatch loading = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        Path file = SampleRelease.small(project, 2).write(dir);
        CompletableFuture<LoadPipeline.Report> load = CompletableFuture.supplyAsync(() -> {
            try {
                return pipeline.load(file, step -> {
                    loading.countDown();
                    try {
                        finish.await();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                });
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        loading.await();
        assertThatThrownBy(() -> pipeline.remove(first.id)).isInstanceOf(ChatException.Conflict.class)
                .hasMessageContaining("being loaded");
        finish.countDown();
        assertThat(load).succeedsWithin(Duration.ofSeconds(20));
        pipeline.remove(first.id);
        assertThat(store.releases(project)).hasSize(1);
    }

    @Test
    void failuresAreSortedByWhatToDo() {
        assertThat(LoadFailure.of(new LlmException.Unavailable("down", new IOException())).isTransient()).isTrue();
        assertThat(LoadFailure.of(new LlmException.Truncated("cut"))).isEqualTo(LoadFailure.EMBEDDING_REJECTED);
        assertThat(LoadFailure.of(new IllegalStateException())).isEqualTo(LoadFailure.INTERNAL);
    }
}
