package net.peaxy.gata.chat.onprem.load;

import net.peaxy.gata.chat.core.files.FileStore;
import net.peaxy.gata.chat.core.load.FakeEmbeddingServer;
import net.peaxy.gata.chat.core.load.LoadFailure;
import net.peaxy.gata.chat.core.load.LoadPipeline;
import net.peaxy.gata.chat.core.store.LoadedRelease;
import net.peaxy.gata.chat.core.store.ReleaseStore;
import net.peaxy.gata.chat.core.store.SampleRelease;
import net.peaxy.gata.chat.onprem.load.ReleaseLoad.Status;
import net.peaxy.gata.core.release.Channel;
import net.peaxy.gata.core.release.ReleasePackage;
import net.peaxy.gata.core.util.Hashes;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The sideload folder, uploads and the administrator endpoints on the development Postgres and object
 * store, in a database and a bucket of their own. Only the embedding server is a stand-in.
 */
@Tag("integration")
@SpringBootTest(properties = {"gata.chat.dev-setup=true", "gata.chat.database.name=gata-chat-test",
        "gata.chat.objectstore.bucket=gata-chat-test", "gata.chat.models.startup-check.mode=OFF",
        "gata.chat.access.local-admin=true", "gata.chat.loading.folder=", "gata.chat.loading.require-signature=false",
        "gata.chat.loading.trusted-keys=", "gata.chat.loading.channels=QA", "gata.chat.loading.keep-previous=1"})
@AutoConfigureMockMvc
class ReleaseLoadingTest {

    private static final FakeEmbeddingServer SERVER = server();

    @TempDir
    static Path work;

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("gata.chat.models.embedding.url", SERVER::url);
        registry.add("gata.chat.loading.work-dir", () -> work.toString());
    }

    private static FakeEmbeddingServer server() {
        try {
            return new FakeEmbeddingServer(text -> null);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @AfterAll
    static void stopServer() {
        SERVER.close();
    }

    @Autowired
    LoadingProperties props;
    @Autowired
    LoadRunner runner;
    @Autowired
    LoadPipeline pipeline;
    @Autowired
    ReleaseStore store;
    @Autowired
    ReleaseLoads loads;
    @Autowired
    FileStore files;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    MockMvc mvc;

    @TempDir
    Path folder;
    @TempDir
    Path built;

    private final UUID project = UUID.randomUUID();
    /** Without its schedule: a test decides when it looks at the folder. */
    private SideloadFolder sideload;

    @BeforeEach
    void start() {
        SERVER.vectors = SampleRelease.small(project, 1)::embed;
        sideload = restarted();
    }

    private SideloadFolder restarted() {
        return new SideloadFolder(new LoadingProperties(folder, props.scanInterval(), Duration.ZERO, props.workDir(),
                props.trustedKeys(), props.requireSignature(), props.channels(), props.evaluationMargin(),
                props.keepPrevious()), runner, store, loads);
    }

    @AfterEach
    void removeProject() {
        jdbc.sql("UPDATE catalog.projects SET active_release_id = NULL, previous_release_id = NULL WHERE id = :id")
                .param("id", project).update();
        store.releases(project).forEach(r -> pipeline.remove(r.id()));
        jdbc.sql("DELETE FROM catalog.projects WHERE id = :id").param("id", project).update();
        jdbc.sql("DELETE FROM catalog.release_loads WHERE project_id = :id").param("id", project).update();
    }

    private SampleRelease sample(int sequence) {
        SampleRelease sample = SampleRelease.small(project, sequence);
        sample.pdf = ("manual " + project + " edition " + sequence).getBytes(StandardCharsets.UTF_8);
        return sample;
    }

    /** Puts the package into the folder under the name GATA-Intake gives it. */
    private SampleRelease offer(SampleRelease sample) throws IOException {
        Path file = sample.write(built);
        String name;
        try (ReleasePackage pkg = ReleasePackage.open(file)) {
            name = pkg.manifest().name().fileName();
        }
        Files.copy(file, folder.resolve(name));
        return sample;
    }

    /** Two looks, because a file counts once it did not change between them. */
    private void scan() throws IOException {
        sideload.scan(folder);
        sideload.scan(folder);
    }

    private UUID active() {
        return store.active(project).orElseThrow().release().id();
    }

    private List<ReleaseLoad> log() {
        return loads.newest(200).stream().filter(l -> l.projectId().equals(project)).toList();
    }

    private ReleaseLoad finished(UUID load) throws InterruptedException {
        for (int i = 0; i < 300; i++) {
            ReleaseLoad now = loads.get(load);
            if (now.finished() != null) {
                return now;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Load " + load + " did not finish");
    }

    // ---------------------------------------------------------------- folder

    @Test
    void theNewestPackageInTheFolderGoesLive() throws IOException {
        SampleRelease old = offer(sample(1));
        SampleRelease newest = offer(sample(2).withEvaluation());
        sideload.scan(folder);
        assertThat(log()).as("it may still be copied").isEmpty();
        sideload.scan(folder);

        assertThat(active()).isEqualTo(newest.id);
        assertThat(store.releases(project)).extracting(LoadedRelease::id).containsExactly(newest.id);
        assertThat(files.contains(Hashes.sha256Hex(newest.pdf))).isTrue();
        assertThat(files.contains(Hashes.sha256Hex(old.pdf))).isFalse();
        assertThat(log()).singleElement().satisfies(l -> {
            assertThat(l.status()).isEqualTo(Status.SUCCEEDED);
            assertThat(l.releaseId()).isEqualTo(newest.id);
            assertThat(l.evaluation()).isNotNull().satisfies(e -> assertThat(e.warnings()).isEmpty());
        });
        assertThat(folder).isDirectoryContaining(f -> f.toString().endsWith(".gata.zip"));
        assertThat(work).isEmptyDirectory();
        scan();
        assertThat(log()).hasSize(1);
    }

    @Test
    void aFailedCanaryBlocksOnlyThatRelease() throws IOException, InterruptedException {
        SampleRelease first = offer(sample(1));
        scan();
        SampleRelease second = offer(sample(2));
        SERVER.vectors = text -> second.axis(1);
        scan();
        scan();
        assertThat(log()).hasSize(2).first().satisfies(l -> {
            assertThat(l.failure()).isEqualTo(LoadFailure.CANARY_FAILED);
            assertThat(l.message()).isNotBlank();
        });
        assertThat(active()).isEqualTo(first.id);
        assertThat(files.contains(Hashes.sha256Hex(second.pdf))).isFalse();

        // With the right model served, the administrator uploads the same package.
        SERVER.vectors = second::embed;
        try (var content = Files.newInputStream(second.write(built))) {
            assertThat(finished(runner.upload(content).id()).status()).isEqualTo(Status.SUCCEEDED);
        }
        assertThat(active()).isEqualTo(second.id);
    }

    @Test
    void aServerThatDoesNotAnswerIsTriedAgain() throws IOException {
        SampleRelease sample = offer(sample(1));
        SERVER.vectors = text -> null;
        scan();
        assertThat(log()).singleElement().satisfies(l -> assertThat(l.failure()).isEqualTo(LoadFailure.UNAVAILABLE));
        SERVER.vectors = sample::embed;
        sideload.scan(folder);
        assertThat(active()).isEqualTo(sample.id);
    }

    @Test
    void whenTheNewestIsRefusedTheNextOneLoads() throws IOException {
        SampleRelease good = offer(sample(1));
        SampleRelease refused = sample(2);
        refused.channel = Channel.VALIDATION;
        offer(refused);
        scan();
        assertThat(active()).isEqualTo(good.id);
        assertThat(log()).extracting(ReleaseLoad::failure).containsExactly(null, LoadFailure.CHANNEL_REFUSED);
    }

    @Test
    void theFolderDoesNotUndoARollback() throws IOException {
        SampleRelease first = offer(sample(1));
        scan();
        offer(sample(2));
        scan();
        store.rollback(project);
        sideload = restarted();
        scan();
        assertThat(active()).isEqualTo(first.id);
        SampleRelease third = offer(sample(3));
        scan();
        assertThat(active()).isEqualTo(third.id);
    }

    // ---------------------------------------------------------------- endpoints

    @Test
    void anAdministratorUploadsRollsBackAndRemoves() throws Exception {
        SampleRelease first = sample(1);
        SampleRelease second = sample(2);
        for (SampleRelease sample : List.of(first, second)) {
            String location = mvc.perform(post("/api/v1/release-loads").contentType("application/zip")
                            .content(Files.readAllBytes(sample.write(built))))
                    .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("QUEUED"))
                    .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
            assertThat(location).isNotNull();
            finished(UUID.fromString(location.substring(location.lastIndexOf('/') + 1)));
            mvc.perform(get(location)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED"))
                    .andExpect(jsonPath("$.step").value("ACTIVATE"));
        }
        assertThat(work).isEmptyDirectory();

        String ofProject = "$[?(@.projectId == '" + project + "')].releases[*]";
        mvc.perform(get("/api/v1/releases")).andExpect(status().isOk())
                .andExpect(jsonPath(ofProject + ".id").value(org.hamcrest.Matchers.contains(
                        second.id.toString(), first.id.toString())))
                .andExpect(jsonPath(ofProject + ".active").value(org.hamcrest.Matchers.contains(true, false)))
                .andExpect(jsonPath(ofProject + ".previous").value(org.hamcrest.Matchers.contains(false, true)));

        mvc.perform(delete("/api/v1/releases/" + second.id)).andExpect(status().isConflict());
        mvc.perform(post("/api/v1/projects/" + project + "/rollback")).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(first.id.toString())).andExpect(jsonPath("$.active").value(true));
        mvc.perform(post("/api/v1/projects/" + project + "/rollback")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("no previous release")));
        mvc.perform(post("/api/v1/releases/" + second.id + "/activate")).andExpect(status().isNoContent());
        mvc.perform(delete("/api/v1/releases/" + first.id)).andExpect(status().isNoContent());
        assertThat(files.contains(Hashes.sha256Hex(first.pdf))).isFalse();
        assertThat(files.contains(Hashes.sha256Hex(second.pdf))).isTrue();
    }

    @Test
    void whatIsNoPackageIsRefusedAtOnce() throws Exception {
        mvc.perform(post("/api/v1/release-loads").contentType("application/zip").content("not a zip"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(containsString("not a release package")));
        mvc.perform(post("/api/v1/release-loads").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnsupportedMediaType());
        mvc.perform(get("/api/v1/release-loads?limit=0")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/release-loads/" + UUID.randomUUID())).andExpect(status().isNotFound());
        assertThat(work).isEmptyDirectory();
    }

    // ---------------------------------------------------------------- restart

    @Test
    void aRestartRemovesOnlyWhatAnInterruptedLoadLeft() throws IOException {
        SampleRelease kept = sample(1);
        SampleRelease cutOff = sample(2);
        pipeline.load(kept.write(built), step -> { });
        try (ReleasePackage pkg = ReleasePackage.open(cutOff.write(built))) {
            UUID running = loads.queued("r2.gata.zip", "0".repeat(64), pkg.manifest());
            store.load(pkg); // stored, and then the power went
            // Also waiting: an upload of a release that is loaded but neither active nor previous
            jdbc.sql("UPDATE catalog.projects SET active_release_id = NULL WHERE id = :id").param("id", project).update();
            UUID waiting;
            try (ReleasePackage again = ReleasePackage.open(kept.write(built))) {
                waiting = loads.queued("r1.gata.zip", "1".repeat(64), again.manifest());
            }
            Path leftover = Files.write(work.resolve("upload-1.gata.zip"), new byte[]{1});

            runner.run(new DefaultApplicationArguments());

            assertThat(store.releases(project)).extracting(LoadedRelease::id).containsExactly(kept.id);
            assertThat(List.of(loads.get(running).status(), loads.get(waiting).status())).containsOnly(Status.INTERRUPTED);
            assertThat(leftover).doesNotExist();
        }
    }

    @Test
    void aPackageIsLoadedOnlyOnce() throws Exception {
        SampleRelease sample = sample(1);
        byte[] content = Files.readAllBytes(sample.write(built));
        UUID first = runner.upload(new ByteArrayInputStream(content)).id();
        UUID second = runner.upload(new ByteArrayInputStream(content)).id();
        assertThat(finished(first).status()).isEqualTo(Status.SUCCEEDED);
        assertThat(finished(second).failure()).isEqualTo(LoadFailure.CONFLICT);
        assertThat(active()).isEqualTo(sample.id);
    }
}
