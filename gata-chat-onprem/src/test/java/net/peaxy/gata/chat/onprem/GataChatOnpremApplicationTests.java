package net.peaxy.gata.chat.onprem;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Starts the application against the development Postgres and object store, in its own database and
 * bucket. Model servers are not needed.
 */
@Tag("integration")
@SpringBootTest(properties = {"gata.chat.dev-setup=true", "gata.chat.models.startup-check.mode=OFF"})
class GataChatOnpremApplicationTests {

    @Autowired
    JdbcClient jdbc;

    /** Lists what has no COMMENT; Flyway's own table is not ours to document. */
    @Test
    void everyTableAndColumnHasAComment() {
        assertThat(jdbc.sql("""
                SELECT c.relname || coalesce('.' || a.attname, '')
                FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                LEFT JOIN LATERAL (
                    SELECT 0::int2 AS attnum, NULL::name AS attname
                    UNION ALL
                    SELECT attnum, attname FROM pg_attribute
                    WHERE attrelid = c.oid AND attnum > 0 AND NOT attisdropped) a ON TRUE
                WHERE n.nspname IN ('public', 'catalog') AND c.relkind IN ('r', 'p')
                  AND c.relname <> 'flyway_schema_history'
                  AND NOT EXISTS (
                      SELECT 1 FROM pg_description d
                      WHERE d.classoid = 'pg_class'::regclass AND d.objoid = c.oid AND d.objsubid = a.attnum)
                """).query(String.class).list()).isEmpty();
    }

    @Test
    void theBaselineHasRun() {
        assertThat(jdbc.sql("SELECT extname FROM pg_extension").query(String.class).list())
                .contains("vector", "pg_trgm");
    }
}
