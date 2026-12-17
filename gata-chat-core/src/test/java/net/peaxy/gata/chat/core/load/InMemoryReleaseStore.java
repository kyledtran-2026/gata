package net.peaxy.gata.chat.core.load;

import net.peaxy.gata.chat.core.error.ChatException;
import net.peaxy.gata.chat.core.files.ReleaseFiles;
import net.peaxy.gata.chat.core.store.LinkedImage;
import net.peaxy.gata.chat.core.store.LoadedRelease;
import net.peaxy.gata.chat.core.store.QuestionHit;
import net.peaxy.gata.chat.core.store.ReleaseIndex;
import net.peaxy.gata.chat.core.store.ReleaseStore;
import net.peaxy.gata.chat.core.store.SectionKey;
import net.peaxy.gata.chat.core.store.StoredProject;
import net.peaxy.gata.core.embedding.Vectors;
import net.peaxy.gata.core.release.ChunkRecord;
import net.peaxy.gata.core.release.DocumentRecord;
import net.peaxy.gata.core.release.ImageRecord;
import net.peaxy.gata.core.release.PackagePaths;
import net.peaxy.gata.core.release.QuestionRecord;
import net.peaxy.gata.core.release.ReleaseManifest;
import net.peaxy.gata.core.release.ReleasePackage;
import net.peaxy.gata.core.release.SectionRecord;
import net.peaxy.gata.core.search.Ranked;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Enough of a store to run the load pipeline without a database: exact vector search, no keywords. */
final class InMemoryReleaseStore implements ReleaseStore {

    private record Entry(Index index, Set<String> files) {
    }

    private final Map<UUID, Entry> releases = new HashMap<>();
    private final Map<UUID, StoredProject> projects = new HashMap<>();

    @Override
    public LoadedRelease load(ReleasePackage pkg) throws IOException {
        ReleaseManifest manifest = pkg.manifest();
        LoadedRelease release = new LoadedRelease(manifest, pkg.project(), Instant.now());
        releases.put(release.id(), new Entry(new Index(release, pkg), ReleaseFiles.of(manifest).stream()
                .map(ReleaseManifest.FileEntry::sha256).collect(Collectors.toSet())));
        projects.putIfAbsent(release.projectId(), new StoredProject(release.projectId(), release.project().name(), null, null));
        return release;
    }

    @Override
    public void activate(UUID releaseId) {
        LoadedRelease release = index(releaseId).release();
        StoredProject p = projects.get(release.projectId());
        projects.put(p.id(), new StoredProject(p.id(), p.name(), releaseId, p.activeReleaseId()));
    }

    @Override
    public LoadedRelease rollback(UUID projectId) {
        StoredProject p = projects.get(projectId);
        projects.put(p.id(), new StoredProject(p.id(), p.name(), p.previousReleaseId(), null));
        return index(p.previousReleaseId()).release();
    }

    @Override
    public Set<String> remove(UUID releaseId) {
        index(releaseId);
        Set<String> unused = new HashSet<>(releases.remove(releaseId).files());
        releases.values().forEach(e -> unused.removeAll(e.files()));
        return unused;
    }

    @Override
    public List<StoredProject> projects() {
        return List.copyOf(projects.values());
    }

    @Override
    public List<LoadedRelease> releases(UUID projectId) {
        return releases.values().stream().map(e -> e.index().release()).filter(r -> r.projectId().equals(projectId))
                .sorted(Comparator.comparingInt((LoadedRelease r) -> r.manifest().sequence()).reversed()).toList();
    }

    @Override
    public Optional<ReleaseIndex> active(UUID projectId) {
        return Optional.ofNullable(projects.get(projectId)).map(StoredProject::activeReleaseId).map(this::index);
    }

    @Override
    public ReleaseIndex index(UUID releaseId) {
        Entry entry = releases.get(releaseId);
        if (entry == null) {
            throw new ChatException.NotFound("Release " + releaseId + " is not loaded");
        }
        return entry.index();
    }

    private static final class Index implements ReleaseIndex {

        private final LoadedRelease release;
        private final List<ChunkRecord> chunks;
        private final List<float[]> vectors;
        private final List<QuestionRecord> questions;
        private final List<float[]> questionVectors;
        private final List<DocumentRecord> documents;

        Index(LoadedRelease release, ReleasePackage pkg) throws IOException {
            this.release = release;
            this.chunks = list(pkg.chunks());
            this.vectors = list(pkg.vectors(PackagePaths.CONTENT_VECTORS));
            this.questions = list(pkg.questions());
            this.questionVectors = list(pkg.vectors(PackagePaths.QUESTION_VECTORS));
            this.documents = list(pkg.documents());
        }

        private static <T> List<T> list(Stream<T> stream) {
            try (stream) {
                return stream.toList();
            }
        }

        @Override
        public LoadedRelease release() {
            return release;
        }

        @Override
        public List<Ranked> content(float[] query, int limit) {
            List<Ranked> found = new ArrayList<>();
            for (int i = 0; i < chunks.size(); i++) {
                found.add(new Ranked(chunks.get(i).id(), 1 - Vectors.cosine(query, vectors.get(i))));
            }
            return found.stream().sorted(Comparator.comparingDouble(Ranked::score)).limit(limit).toList();
        }

        @Override
        public List<QuestionHit> questions(float[] query, int maxQuestions, int limit) {
            Map<UUID, QuestionHit> best = new HashMap<>();
            for (int i = 0; i < questions.size(); i++) {
                QuestionRecord q = questions.get(i);
                if (q.questionNo() <= maxQuestions) {
                    best.merge(q.chunkId(), new QuestionHit(q.chunkId(), 1 - Vectors.cosine(query, questionVectors.get(i)),
                            q.questionNo(), q.text()), (a, b) -> a.distance() <= b.distance() ? a : b);
                }
            }
            return best.values().stream().sorted(Comparator.comparingDouble(QuestionHit::distance)).limit(limit).toList();
        }

        @Override
        public List<Ranked> keywords(String query, List<String> codes, int limit) {
            return List.of();
        }

        @Override
        public Map<UUID, ChunkRecord> chunks(Collection<UUID> chunkIds) {
            return chunks.stream().filter(c -> chunkIds.contains(c.id())).collect(Collectors.toMap(ChunkRecord::id, c -> c));
        }

        @Override
        public Map<UUID, DocumentRecord> documents(Collection<UUID> documentIds) {
            return documents.stream().filter(d -> documentIds.contains(d.id()))
                    .collect(Collectors.toMap(DocumentRecord::id, d -> d));
        }

        @Override
        public List<ChunkRecord> passage(UUID documentId, int firstOrdinal, int lastOrdinal) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Map<SectionKey, SectionRecord> sections(Collection<SectionKey> keys) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Map<UUID, List<LinkedImage>> images(Collection<UUID> chunkIds) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<ImageRecord> image(UUID imageId) {
            throw new UnsupportedOperationException();
        }
    }
}
