package net.peaxy.gata.intake.tenant;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Soft-deleted projects are invisible through every method except the inherited ones. */
public interface ProjectRepository extends JpaRepository<Project, UUID> {

    @Query("select p from Project p where p.id = :id and p.deletedAt is null")
    Optional<Project> findActive(UUID id);

    /**
     * The project row locked until the transaction ends. Disabling, enabling and deleting take this
     * lock, so two requests at once make one change and one event.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Project p where p.id = :id and p.deletedAt is null")
    Optional<Project> lockActive(UUID id);

    @Query("select p from Project p where p.customerId = :customerId and p.deletedAt is null order by lower(p.name)")
    List<Project> findAllActive(UUID customerId);

    // lower() on both sides matches the unique index gata_projects_name_uk.
    @Query("""
            select p from Project p
            where p.customerId = :customerId and p.deletedAt is null and lower(p.name) = lower(:name)
            """)
    Optional<Project> findActiveByName(UUID customerId, String name);

    /**
     * Soft deletes every active project of the customer in one statement. Pending changes are
     * flushed first, and the persistence context is cleared afterwards so no loaded project keeps
     * a stale deleted_at.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Project p set p.deletedAt = :at where p.customerId = :customerId and p.deletedAt is null")
    int softDeleteByCustomer(UUID customerId, Instant at);
}
