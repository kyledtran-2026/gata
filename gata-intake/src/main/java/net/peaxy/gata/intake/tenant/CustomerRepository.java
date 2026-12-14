package net.peaxy.gata.intake.tenant;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Soft-deleted customers are invisible through every method except the inherited ones. */
public interface CustomerRepository extends JpaRepository<Customer, UUID> {

    @Query("select c from Customer c where c.id = :id and c.deletedAt is null")
    Optional<Customer> findActive(UUID id);

    /**
     * The customer row locked until the transaction ends. Deleting a customer and creating a project
     * under it both take this lock, so a project cannot be created under a customer being deleted.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Customer c where c.id = :id and c.deletedAt is null")
    Optional<Customer> lockActive(UUID id);

    @Query("select c from Customer c where c.deletedAt is null order by lower(c.name)")
    List<Customer> findAllActive();

    // lower() on both sides matches the unique index gata_customers_name_uk.
    @Query("select c from Customer c where c.deletedAt is null and lower(c.name) = lower(:name)")
    Optional<Customer> findActiveByName(String name);
}
