package net.peaxy.gata.chat.onprem.store;

import net.peaxy.gata.chat.core.error.ChatException;
import net.peaxy.gata.chat.core.files.ReleaseFiles;
import net.peaxy.gata.chat.core.store.LoadedRelease;
import net.peaxy.gata.chat.core.store.ReleaseIndex;
import net.peaxy.gata.chat.core.store.ReleaseStore;
import net.peaxy.gata.chat.core.store.StoredProject;
import net.peaxy.gata.core.release.ProjectRecord;
import net.peaxy.gata.core.release.ReleaseException;
import net.peaxy.gata.core.release.ReleaseJson;
import net.peaxy.gata.core.release.ReleaseManifest;
import net.peaxy.gata.core.release.ReleaseManifest.FileEntry;
import net.peaxy.gata.core.release.ReleasePackage;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Releases in Postgres: the catalog names them, and each has a schema of its own.
 *
 * <p>A search then reads only its release's rows and indexes, without a release filter that an HNSW
 * index could not use. Switching and rolling back update one catalog row, and removing a release drops
 * its schema.
 *
 * <p>Everything that changes which release a project uses locks the project's catalog row first, so a
 * switch, a rollback and a removal at the same time happen one after the other. A load does not take
 * that lock: a switch or rollback never waits for one.
 */
@Repository
@EnableConfigurationProperties(StoreProperties.class)
public class PostgresReleaseStore implements ReleaseStore {

    private static final String SELECT_RELEASE = """
            SELECT id, schema_name, layout_version, manifest::text AS manifest, project::text AS project, loaded_at
            FROM catalog.releases
            """;

    private static final String SELECT_PROJECT =
            "SELECT id, name, active_release_id, previous_release_id FROM catalog.projects ";

    private record Row(SchemaName schema, int layout, LoadedRelease release) {
    }

    private static final RowMapper<Row> RELEASE = (rs, n) -> new Row(
            new SchemaName(rs.getString("schema_name")), rs.getInt("layout_version"),
            new LoadedRelease(
                    ReleaseJson.read("catalog.releases.manifest", rs.getString("manifest"), ReleaseManifest.class),
                    ReleaseJson.read("catalog.releases.project", rs.getString("project"), ProjectRecord.class),
                    rs.getObject("loaded_at", OffsetDateTime.class).toInstant()));

    private static final RowMapper<StoredProject> PROJECT = (rs, n) -> new StoredProject(rs.getObject("id", UUID.class),
            rs.getString("name"), rs.getObject("active_release_id", UUID.class),
            rs.getObject("previous_release_id", UUID.class));

    private final JdbcTemplate jdbcTemplate;
    private final JdbcClient jdbc;
    private final PlatformTransactionManager transactions;
    private final TransactionTemplate tx;
    private final StoreProperties props;
    /** A loaded release never changes, so its parsed manifest and SQL are kept for every later question. */
    private final Map<UUID, PostgresReleaseIndex> indexes = new ConcurrentHashMap<>();

    public PostgresReleaseStore(JdbcTemplate jdbcTemplate, PlatformTransactionManager transactions,
                                StoreProperties props) {
        this.jdbcTemplate = jdbcTemplate;
        this.jdbc = JdbcClient.create(jdbcTemplate);
        this.transactions = transactions;
        this.tx = new TransactionTemplate(transactions);
        this.props = props;
    }

    // ---------------------------------------------------------------- loading

    @Override
    public LoadedRelease load(ReleasePackage pkg) throws IOException {
        ReleaseManifest manifest = pkg.manifest();
        int dimension = manifest.embeddingSpace().dimension();
        if (dimension > ReleaseLayout.MAX_DIMENSION) {
            throw new ReleaseException.Unsupported("Vectors of " + dimension + " dimensions cannot be indexed; the limit is "
                    + ReleaseLayout.MAX_DIMENSION);
        }
        ProjectRecord project = pkg.project();
        SchemaName schema = SchemaName.of(manifest.name());
        try {
            // One transaction from the catalog row to the last index: the release appears complete or not at all.
            tx.executeWithoutResult(status -> {
                register(pkg, project, schema);
                tuneIndexBuilds();
                jdbcTemplate.execute((ConnectionCallback<@Nullable Void>) connection -> {
                    try {
                        new ReleaseLoader(connection, pkg, schema).load();
                        return null;
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                });
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        return index(manifest.releaseId()).release();
    }

    private void register(ReleasePackage pkg, ProjectRecord project, SchemaName schema) {
        ReleaseManifest manifest = pkg.manifest();
        // Released when the transaction ends, also when this process dies.
        boolean alone = jdbc.sql("SELECT pg_try_advisory_xact_lock(hashtextextended('gata-chat load ' || :project, 0))")
                .param("project", project.id().toString()).query(Boolean.class).single();
        if (!alone) {
            throw new ChatException.Conflict("A release of project " + project.name() + " is being loaded");
        }
        boolean loaded = jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM catalog.releases
                                       WHERE id = :id OR schema_name = :schema
                                          OR (project_id = :project AND sequence = :sequence))
                        """)
                .param("id", manifest.releaseId()).param("schema", schema.value())
                .param("project", project.id()).param("sequence", manifest.sequence())
                .query(Boolean.class).single();
        if (loaded) {
            throw new ChatException.Conflict("Release " + manifest.name() + " is already loaded");
        }
        jdbc.sql("INSERT INTO catalog.projects (id, name) VALUES (:id, :name) ON CONFLICT (id) DO NOTHING")
                .param("id", project.id()).param("name", project.name()).update();
        jdbc.sql("""
                        INSERT INTO catalog.releases (id, project_id, sequence, schema_name, layout_version, manifest, project)
                        VALUES (:id, :projectId, :sequence, :schema, :layout,
                                CAST(:manifest AS jsonb) - 'files', CAST(:project AS jsonb))
                        """)
                .param("id", manifest.releaseId()).param("projectId", project.id())
                .param("sequence", manifest.sequence()).param("schema", schema.value())
                .param("layout", ReleaseLayout.VERSION)
                .param("manifest", new String(pkg.manifestBytes(), StandardCharsets.UTF_8))
                .param("project", ReleaseJson.write(project))
                .update();
        registerFiles(manifest);
    }

    private void registerFiles(ReleaseManifest manifest) {
        List<FileEntry> files = ReleaseFiles.of(manifest);
        jdbcTemplate.batchUpdate("INSERT INTO catalog.release_files (release_id, path, sha256, size) VALUES (?, ?, ?, ?)",
                files, 1000, (ps, f) -> {
                    ps.setObject(1, manifest.releaseId());
                    ps.setString(2, f.path());
                    ps.setString(3, f.sha256());
                    ps.setLong(4, f.size());
                });
    }

    /** For this transaction only, so other work on a pooled connection keeps the server's settings. */
    private void tuneIndexBuilds() {
        jdbc.sql("""
                        SELECT set_config('maintenance_work_mem', :memory, true),
                               set_config('max_parallel_maintenance_workers', :workers, true)
                        """)
                .param("memory", props.indexBuildMemory())
                .param("workers", Integer.toString(props.indexBuildWorkers()))
                .query((rs, n) -> rs.getString(1)).single();
    }

    // ---------------------------------------------------------------- switching and removing

    @Override
    public void activate(UUID releaseId) {
        // Through index(), so a release this application cannot search does not become active.
        LoadedRelease release = index(releaseId).release();
        tx.executeWithoutResult(status -> {
            StoredProject project = lock(release.projectId()).orElseThrow(() -> notLoaded(releaseId));
            boolean loaded = jdbc.sql("SELECT EXISTS (SELECT 1 FROM catalog.releases WHERE id = :id)")
                    .param("id", releaseId).query(Boolean.class).single();
            if (!loaded) {
                throw notLoaded(releaseId); // removed before the lock was free
            }
            if (!releaseId.equals(project.activeReleaseId())) {
                point(release, project.activeReleaseId());
            }
        });
    }

    @Override
    public LoadedRelease rollback(UUID projectId) {
        return tx.execute(status -> {
            StoredProject project = lock(projectId)
                    .orElseThrow(() -> new ChatException.NotFound("Project " + projectId + " has no release"));
            if (project.previousReleaseId() == null) {
                throw new ChatException.Conflict("Project " + project.name() + " has no previous release to return to");
            }
            LoadedRelease previous = index(project.previousReleaseId()).release();
            point(previous, null);
            return previous;
        });
    }

    @Override
    public Set<String> remove(UUID releaseId) {
        UUID projectId = jdbc.sql("SELECT project_id FROM catalog.releases WHERE id = :id")
                .param("id", releaseId).query(UUID.class).optional().orElseThrow(() -> notLoaded(releaseId));
        Set<String> unused = tx.execute(status -> {
            StoredProject project = lock(projectId).orElseThrow(() -> notLoaded(releaseId));
            if (releaseId.equals(project.activeReleaseId())) {
                throw new ChatException.Conflict("Release " + releaseId + " is active; switch to another release first");
            }
            // Other projects can use the same file, so every release counts.
            Set<String> files = jdbc.sql("""
                            SELECT DISTINCT sha256 FROM catalog.release_files f
                            WHERE release_id = :id AND NOT EXISTS (
                                SELECT 1 FROM catalog.release_files o WHERE o.sha256 = f.sha256 AND o.release_id <> :id)
                            """)
                    .param("id", releaseId).query(String.class).set();
            // Only the name is read, so a release of another layout, which index() refuses, can be removed.
            SchemaName schema = jdbc.sql("DELETE FROM catalog.releases WHERE id = :id RETURNING schema_name")
                    .param("id", releaseId).query(String.class).optional().map(SchemaName::new)
                    .orElseThrow(() -> notLoaded(releaseId));
            jdbc.sql("DROP SCHEMA " + schema + " CASCADE").update();
            return files;
        });
        indexes.remove(releaseId);
        return unused;
    }

    /** NO KEY: a running load holds a share lock on the row through its foreign key, which this allows. */
    private Optional<StoredProject> lock(UUID projectId) {
        return jdbc.sql(SELECT_PROJECT + "WHERE id = :id FOR NO KEY UPDATE").param("id", projectId)
                .query(PROJECT).optional();
    }

    private void point(LoadedRelease active, @Nullable UUID previous) {
        jdbc.sql("""
                        UPDATE catalog.projects
                        SET active_release_id = :active, previous_release_id = CAST(:previous AS uuid),
                            name = :name, updated = now()
                        WHERE id = :id
                        """)
                .param("active", active.id()).param("previous", previous).param("name", active.project().name())
                .param("id", active.projectId())
                .update();
    }

    // ---------------------------------------------------------------- reading

    @Override
    public List<StoredProject> projects() {
        return jdbc.sql(SELECT_PROJECT + "ORDER BY name, id").query(PROJECT).list();
    }

    @Override
    public List<LoadedRelease> releases(UUID projectId) {
        return jdbc.sql(SELECT_RELEASE + "WHERE project_id = :id ORDER BY sequence DESC").param("id", projectId)
                .query(RELEASE).list().stream().map(Row::release).toList();
    }

    /** Reads one catalog row per question; everything else about the release comes from memory. */
    @Override
    public Optional<ReleaseIndex> active(UUID projectId) {
        return jdbc.sql("SELECT active_release_id FROM catalog.projects WHERE id = :id AND active_release_id IS NOT NULL")
                .param("id", projectId).query(UUID.class).optional().map(this::index);
    }

    @Override
    public ReleaseIndex index(UUID releaseId) {
        PostgresReleaseIndex known = indexes.get(releaseId);
        if (known != null) {
            return known;
        }
        Row row = jdbc.sql(SELECT_RELEASE + "WHERE id = :id").param("id", releaseId).query(RELEASE).optional()
                .orElseThrow(() -> notLoaded(releaseId));
        if (row.layout() != ReleaseLayout.VERSION) {
            throw new ChatException.Conflict("Release " + row.release().manifest().name()
                    + " was loaded by another version of GATA-CHAT; remove it and load its package again");
        }
        PostgresReleaseIndex index = new PostgresReleaseIndex(row.release(), row.schema(), jdbc, transactions, props);
        indexes.put(releaseId, index);
        return index;
    }

    private static ChatException.NotFound notLoaded(UUID releaseId) {
        return new ChatException.NotFound("Release " + releaseId + " is not loaded");
    }
}
