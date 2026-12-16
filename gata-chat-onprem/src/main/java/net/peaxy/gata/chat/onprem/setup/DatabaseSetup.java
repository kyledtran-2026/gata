package net.peaxy.gata.chat.onprem.setup;

import org.flywaydb.core.Flyway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.stereotype.Component;

/**
 * Creates the database in development, makes sure the connection goes to it, then migrates.
 *
 * <p>A migration strategy, because Spring Boot calls it before anything else uses the connection, so
 * a missing database can still be created.
 *
 * <p>Development shares the Postgres server with GATA-Intake. The name check stops a wrong setting
 * from running GATA-CHAT's migrations in Intake's database.
 */
@Component
@EnableConfigurationProperties(DatabaseProperties.class)
public class DatabaseSetup implements FlywayMigrationStrategy {

    private static final Logger LOG = LoggerFactory.getLogger(DatabaseSetup.class);

    private final DatabaseProperties database;
    private final DataSourceProperties connection;
    private final boolean devSetup;

    public DatabaseSetup(DatabaseProperties database, DataSourceProperties connection,
                         @Value("${gata.chat.dev-setup:false}") boolean devSetup) {
        this.database = database;
        this.connection = connection;
        this.devSetup = devSetup;
    }

    @Override
    public void migrate(Flyway flyway) {
        if (devSetup) {
            createIfMissing();
        }
        String actual = JdbcClient.create(flyway.getConfiguration().getDataSource())
                .sql("SELECT current_database()").query(String.class).single();
        if (!database.name().equals(actual)) {
            throw new IllegalStateException("spring.datasource connects to database '" + actual
                    + "', but GATA-CHAT migrates only '" + database.name() + "' (gata.chat.database.name)");
        }
        flyway.migrate();
    }

    private void createIfMissing() {
        JdbcClient admin = JdbcClient.create(new DriverManagerDataSource(
                database.adminUrl(), connection.determineUsername(), connection.determinePassword()));
        boolean exists = admin.sql("SELECT EXISTS (SELECT 1 FROM pg_database WHERE datname = :name)")
                .param("name", database.name()).query(Boolean.class).single();
        if (!exists) {
            // template0: template1 can hold local objects, and Postgres refuses to copy it when the
            // operating system's collation version differs from the one it was created with.
            admin.sql("CREATE DATABASE \"" + database.name() + "\" TEMPLATE template0").update();
            LOG.info("Created database {}", database.name());
        }
    }
}
