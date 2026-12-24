package net.peaxy.gata.intake.baseline;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/**
 * One build per project at a time, across instances: a Postgres advisory lock on the project.
 *
 * <p>A session lock rather than a transaction lock, because a build takes minutes and must not hold a
 * transaction open. The lock belongs to its connection, so the holder keeps one connection of the
 * pool for the length of the build; a crashed instance loses its connection and with it the lock.
 */
@Component
public class BaselineLock {

    private static final Logger LOG = LoggerFactory.getLogger(BaselineLock.class);

    private final DataSource dataSource;
    private final JdbcClient jdbc;

    public BaselineLock(DataSource dataSource, JdbcClient jdbc) {
        this.dataSource = dataSource;
        this.jdbc = jdbc;
    }

    /** The project's lock. Closed once, by the build that holds it, on any thread. */
    public interface Held extends AutoCloseable {
        @Override
        void close();
    }

    /** The lock, or empty when a build of the project holds it. */
    public Optional<Held> tryAcquire(UUID projectId) {
        Connection connection = null;
        boolean held = false;
        try {
            // Its own connection, never one bound to the caller's transaction.
            connection = dataSource.getConnection();
            held = call(connection, "SELECT pg_try_advisory_lock(hashtextextended(?, 0))", projectId);
            if (!held) {
                return Optional.empty();
            }
            Connection owner = connection;
            return Optional.of(() -> release(owner, projectId));
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot take the baseline lock of project " + projectId, e);
        } finally {
            if (!held) {
                DataSourceUtils.releaseConnection(connection, null);
            }
        }
    }

    /** Whether a build of the project holds the lock, on any instance. Does not take it. */
    public boolean isHeld(UUID projectId) {
        // pg_locks shows a 64-bit advisory key as its high half (classid) and low half (objid).
        return jdbc.sql("""
                        SELECT EXISTS (
                            SELECT 1
                            FROM pg_locks l
                            CROSS JOIN (SELECT hashtextextended(:key, 0) AS id) k
                            WHERE l.locktype = 'advisory' AND l.granted AND l.objsubid = 1
                              AND l.database = (SELECT oid FROM pg_database WHERE datname = current_database())
                              AND ((CAST(l.classid AS bigint) << 32) | CAST(l.objid AS bigint)) = k.id)
                        """)
                .param("key", key(projectId))
                .query(Boolean.class)
                .single();
    }

    private static void release(Connection connection, UUID projectId) {
        try {
            call(connection, "SELECT pg_advisory_unlock(hashtextextended(?, 0))", projectId);
        } catch (SQLException e) {
            // Returned to the pool as it is, the connection could carry the lock on; aborted, it cannot.
            LOG.warn("Could not release the baseline lock of project {}; closing its connection: {}", projectId,
                    e.getMessage());
            try {
                connection.abort(Runnable::run);
            } catch (SQLException abort) {
                LOG.warn("Could not close it either: {}", abort.getMessage());
            }
        } finally {
            DataSourceUtils.releaseConnection(connection, null);
        }
    }

    private static boolean call(Connection connection, String sql, UUID projectId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, key(projectId));
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    private static String key(UUID projectId) {
        return "gata_baseline:" + projectId;
    }
}
