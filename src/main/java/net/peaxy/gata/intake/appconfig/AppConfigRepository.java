package net.peaxy.gata.intake.appconfig;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * The type is the @Id, so findById, existsById and deleteById replace the old findBy/existsBy/deleteBy
 * methods.
 */
@Repository
public interface AppConfigRepository extends JpaRepository<AppConfig, AppConfigType> {

    /** Creates an empty row unless one exists. Safe when two requests create the same type at once. */
    @Modifying
    @Query(value = """
            INSERT INTO gata_app_config (config_type) VALUES (:type)
            ON CONFLICT (config_type) DO NOTHING
            """, nativeQuery = true)
    void insertIfAbsent(@Param("type") String type);
}
