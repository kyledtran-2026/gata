package net.peaxy.gata.chat.core.store;

import net.peaxy.gata.chat.core.error.ChatException;
import net.peaxy.gata.core.release.ChunkRecord;
import net.peaxy.gata.core.release.DocumentRecord;
import net.peaxy.gata.core.release.ImageVia;
import net.peaxy.gata.core.release.ReleaseException;
import net.peaxy.gata.core.release.ReleasePackage;
import net.peaxy.gata.core.search.Ranked;
import net.peaxy.gata.core.util.Hashes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * What every {@link ReleaseStore} does, whatever database it is built on. An implementation's test
 * class extends this one and provides the store. Each test uses projects of its own, so the store may
 * hold other data.
 */
public abstract class ReleaseStoreContract {

    @TempDir
    protected Path dir;

    protected final UUID project = UUID.randomUUID();

    protected abstract ReleaseStore store();

    protected LoadedRelease load(SampleRelease sample) throws IOException {
        try (ReleasePackage pkg = ReleasePackage.open(sample.write(dir))) {
            return store().load(pkg);
        }
    }

    private SampleRelease loaded(int sequence) throws IOException {
        SampleRelease sample = SampleRelease.small(project, sequence);
        load(sample);
        return sample;
    }

    private UUID activeId() {
        return store().active(project).orElseThrow().release().id();
    }

    private static List<UUID> ids(List<Ranked> ranked) {
        return ranked.stream().map(Ranked::chunkId).toList();
    }

    // ---------------------------------------------------------------- loading and switching

    @Test
    void aLoadedReleaseCanBeSearchedBeforeItIsActive() throws IOException {
        SampleRelease sample = loaded(1);
        assertThat(store().active(project)).isEmpty();
        ReleaseIndex index = store().index(sample.id);
        assertThat(index.content(sample.axis(0), 1)).hasSize(1);
        assertThat(index.release().id()).isEqualTo(sample.id);
        assertThat(index.release().project()).isEqualTo(sample.project);
        assertThat(index.release().manifest().embeddingSpace().dimension()).isEqualTo(sample.dimension);
        assertThat(index.release().manifest().files()).isEmpty();
        assertThat(store().projects()).contains(new StoredProject(project, sample.project.name(), null, null));
    }

    @Test
    void switchingAndRollingBackChangeWhatTheProjectSearches() throws IOException {
        SampleRelease first = loaded(1);
        SampleRelease second = loaded(2);
        store().activate(first.id);
        assertThat(activeId()).isEqualTo(first.id);
        store().activate(second.id);
        store().activate(second.id); // again: must not make the release its own previous one
        assertThat(activeId()).isEqualTo(second.id);
        assertThat(store().active(project).orElseThrow().release().project().queryInstruction())
                .isEqualTo("Instruction of release 2");

        assertThat(store().rollback(project).id()).isEqualTo(first.id);
        assertThat(activeId()).isEqualTo(first.id);
        assertThatThrownBy(() -> store().rollback(project)).isInstanceOf(ChatException.Conflict.class);
        store().activate(second.id);
        assertThat(activeId()).isEqualTo(second.id);
        assertThat(store().releases(project)).extracting(LoadedRelease::id).containsExactly(second.id, first.id);
    }

    @Test
    void aReleaseInUseOutlivesASwitch() throws IOException {
        SampleRelease first = loaded(1);
        store().activate(first.id);
        ReleaseIndex inUse = store().active(project).orElseThrow();
        store().activate(loaded(2).id);
        assertThat(ids(inUse.content(first.axis(0), 1))).containsExactly(first.chunks.getFirst().id());
    }

    @Test
    void onlyAReleaseNotInServiceCanBeRemoved() throws IOException {
        SampleRelease first = loaded(1);
        SampleRelease second = loaded(2);
        store().activate(first.id);
        store().activate(second.id);
        ReleaseIndex old = store().index(first.id);
        assertThatThrownBy(() -> store().remove(second.id)).isInstanceOf(ChatException.Conflict.class);

        store().remove(first.id);
        assertThatThrownBy(() -> old.content(first.axis(0), 1)).isInstanceOf(ChatException.NotFound.class);
        assertThatThrownBy(() -> old.chunks(List.of(UUID.randomUUID()))).isInstanceOf(ChatException.NotFound.class);
        assertThatThrownBy(() -> store().index(first.id)).isInstanceOf(ChatException.NotFound.class);
        assertThatThrownBy(() -> store().activate(first.id)).isInstanceOf(ChatException.NotFound.class);
        assertThatThrownBy(() -> store().remove(first.id)).isInstanceOf(ChatException.NotFound.class);
        assertThatThrownBy(() -> store().rollback(project)).isInstanceOf(ChatException.Conflict.class);
        assertThat(activeId()).isEqualTo(second.id);

        load(first); // a removed release can be loaded again
        assertThat(store().releases(project)).hasSize(2);
    }

    @Test
    void aRemovalNamesTheFilesNoOtherReleaseUses() throws IOException {
        SampleRelease first = loaded(1);
        SampleRelease second = SampleRelease.small(project, 2);
        second.pdf = "another edition".getBytes(StandardCharsets.UTF_8);
        load(second);
        // Both have the same image; the manual differs.
        assertThat(store().remove(first.id)).containsExactly(Hashes.sha256Hex(first.pdf));
        assertThat(store().remove(second.id))
                .containsExactlyInAnyOrder(Hashes.sha256Hex(second.pdf), second.images.getFirst().sha256());
    }

    @Test
    void aReleaseLoadsOnce() throws IOException {
        SampleRelease sample = loaded(1);
        assertThatThrownBy(() -> load(sample)).isInstanceOf(ChatException.Conflict.class);
        assertThatThrownBy(() -> load(SampleRelease.small(project, 1))).as("another release with the same number")
                .isInstanceOf(ChatException.Conflict.class);
        assertThat(store().releases(project)).extracting(LoadedRelease::id).containsExactly(sample.id);
    }

    @Test
    void aFailedLoadLeavesNothingBehind() throws IOException {
        SampleRelease sample = SampleRelease.small(project, 1);
        float[] last = sample.questionVectors.removeLast();
        assertThatThrownBy(() -> load(sample)).isInstanceOf(ReleaseException.Corrupt.class);
        assertThat(store().releases(project)).isEmpty();
        assertThatThrownBy(() -> store().index(sample.id)).isInstanceOf(ChatException.NotFound.class);
        sample.questionVectors.add(last);
        assertThat(load(sample).id()).isEqualTo(sample.id);
    }

    @Test
    void unknownProjectsHaveNothing() {
        assertThat(store().active(project)).isEmpty();
        assertThat(store().releases(project)).isEmpty();
        assertThatThrownBy(() -> store().rollback(project)).isInstanceOf(ChatException.NotFound.class);
    }

    // ---------------------------------------------------------------- candidates

    @Test
    void contentIsRankedByCosineDistance() throws IOException {
        SampleRelease sample = loaded(1);
        // Along chunk 1's axis, a little towards chunk 2's, and not of unit length
        List<Ranked> found = store().index(sample.id).content(new float[]{0, 4, 3, 0}, 2);
        assertThat(ids(found)).containsExactly(sample.chunks.get(1).id(), sample.chunks.get(2).id());
        assertThat(found.getFirst().score()).isCloseTo(0.2, within(1e-3));
        assertThat(found.getLast().score()).isCloseTo(0.4, within(1e-3));
        assertThatIllegalArgumentException().isThrownBy(() -> store().index(sample.id).content(new float[3], 2));
    }

    @Test
    void questionsFindEachChunkOnceAtItsClosestQuestion() throws IOException {
        SampleRelease sample = loaded(1);
        ReleaseIndex index = store().index(sample.id);
        float[] query = {0, 4, 3, 0};
        // Chunk 1: its question 1 at 0.2 and its question 2 at 0.4. Chunk 0: its question 2 at 0.2.
        List<QuestionHit> found = index.questions(query, 2, 4);
        assertThat(found).extracting(QuestionHit::chunkId).doesNotHaveDuplicates().hasSize(4);
        assertThat(found.subList(0, 2)).extracting(QuestionHit::chunkId)
                .containsExactlyInAnyOrder(sample.chunks.get(0).id(), sample.chunks.get(1).id());
        assertThat(found).filteredOn(h -> h.chunkId().equals(sample.chunks.get(1).id())).singleElement()
                .satisfies(h -> {
                    assertThat(h.questionNo()).isEqualTo(1);
                    assertThat(h.question()).isEqualTo("What does step 1 say?");
                    assertThat(h.distance()).isCloseTo(0.2, within(1e-3));
                });
        assertThat(index.questions(query, 1, 1)).as("without the second questions").singleElement()
                .satisfies(h -> assertThat(h.chunkId()).isEqualTo(sample.chunks.get(1).id()));
    }

    @Test
    void keywordsMatchWholeWordsAndCodes() throws IOException {
        SampleRelease sample = loaded(1);
        ReleaseIndex index = store().index(sample.id);
        UUID part = sample.chunks.get(1).id();
        UUID torque = sample.chunks.get(2).id();
        UUID note = sample.chunks.get(3).id();
        assertThat(ids(index.keywords("drain plug", List.of(), 10))).containsExactly(torque);
        assertThat(ids(index.keywords("gasket", List.of(), 10))).containsExactlyInAnyOrder(part, note);
        assertThat(index.keywords("gask", List.of(), 10)).as("part of a word").isEmpty();
        assertThat(ids(index.keywords("TM-1234", List.of(), 10))).as("words of the header").contains(torque);

        List<Ranked> found = index.keywords("forgotten", List.of("ms51957"), 10);
        assertThat(ids(found)).as("a code ranks above words, in any case").containsExactly(part, note);
        assertThat(found.getFirst().score()).isGreaterThan(found.getLast().score());
        assertThat(ids(index.keywords("zzz", List.of("100%_A"), 10))).containsExactly(torque);
        assertThat(index.keywords("zzz", List.of("1%7", "MS5195_"), 10)).as("no wildcards").isEmpty();
        assertThat(index.keywords("\"unbalanced ( & ! :*", List.of(), 10)).as("any input is safe").isEmpty();
        assertThat(index.keywords("gasket", List.of(), 1)).hasSize(1);
    }

    // ---------------------------------------------------------------- records

    @Test
    void recordsComeBackAsReleased() throws IOException {
        SampleRelease sample = loaded(1);
        ReleaseIndex index = store().index(sample.id);
        assertThat(index.chunks(sample.chunks.stream().map(ChunkRecord::id).toList()).values())
                .containsExactlyInAnyOrderElementsOf(sample.chunks);
        assertThat(index.documents(sample.documents.stream().map(DocumentRecord::id).toList()).values())
                .containsExactlyInAnyOrderElementsOf(sample.documents);
        assertThat(index.sections(sample.sections.stream().map(s -> new SectionKey(s.documentId(), s.sectionNo())).toList())
                .values()).containsExactlyInAnyOrderElementsOf(sample.sections);
        assertThat(index.image(sample.images.getFirst().id())).contains(sample.images.getFirst());

        UUID illustrated = sample.chunks.getFirst().id();
        assertThat(index.images(sample.chunks.stream().map(ChunkRecord::id).toList())).containsOnlyKeys(illustrated)
                .containsEntry(illustrated, List.of(new LinkedImage(sample.images.get(1), ImageVia.CONTAINS, 1),
                        new LinkedImage(sample.images.get(0), ImageVia.REFERENCES, 2)));
    }

    @Test
    void aPassageIsARunOfOneDocument() throws IOException {
        SampleRelease sample = loaded(1);
        ReleaseIndex index = store().index(sample.id);
        UUID manual = sample.documents.getFirst().id();
        assertThat(index.passage(manual, 2, 3)).containsExactly(sample.chunks.get(1), sample.chunks.get(2));
        assertThat(index.passage(manual, 0, 99)).as("past the ends").hasSize(3);
    }

    @Test
    void unknownKeysAreAbsent() throws IOException {
        ReleaseIndex index = store().index(loaded(1).id);
        UUID unknown = UUID.randomUUID();
        assertThat(index.chunks(List.of(unknown))).isEmpty();
        assertThat(index.chunks(List.of())).isEmpty();
        assertThat(index.documents(List.of(unknown))).isEmpty();
        assertThat(index.sections(List.of(new SectionKey(unknown, 0)))).isEmpty();
        assertThat(index.sections(List.of())).isEmpty();
        assertThat(index.images(List.of(unknown))).isEmpty();
        assertThat(index.image(unknown)).isEmpty();
        assertThat(index.passage(unknown, 1, 9)).isEmpty();
    }
}
