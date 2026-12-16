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

    /**
     * Key of the transaction-scoped advisory lock that serializes customer creation while the
     * single-customer guard is on. Any fixed number works; it only has to differ from other
     * advisory locks GATA takes.
     */
    long CREATE_LOCK_KEY = 7_461_001L;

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

    @Query("select count(c) from Customer c where c.deletedAt is null")
    long countActive();

    /**
     * Takes the customer-creation advisory lock until the transaction ends.
     *
     * <p>Why: the guard counts active customers, then inserts. Two creates running at once would
     * both count zero and both insert. Row locks cannot help, because there is no row yet to lock;
     * a transaction-scoped advisory lock makes the second create wait until the first commits, and
     * then it counts one. Postgres releases the lock at commit or rollback, so nothing can leak it.
     *
     * @return always 1; the select needs a column for JPA to map
     */
    @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(" + CREATE_LOCK_KEY + ")) l", nativeQuery = true)
    int lockCustomerCreation();
}
