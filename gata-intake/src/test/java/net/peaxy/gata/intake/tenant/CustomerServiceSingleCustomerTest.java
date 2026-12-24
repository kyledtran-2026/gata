package net.peaxy.gata.intake.tenant;

import net.peaxy.gata.intake.security.access.AccessGuard;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The single-customer guard in {@link CustomerService#create}. Unit tests with mocks: the count
 * query and the advisory lock run against Postgres in the integration tests.
 *
 * <p>The cases that pass the guard are stopped at the name check (a taken name, 409 "already
 * exists"), so they need no real {@code Customer}; reaching that check is what shows the guard let
 * the request through.
 */
class CustomerServiceSingleCustomerTest {

    private final CustomerRepository customers = mock(CustomerRepository.class);

    private CustomerService service(boolean singleCustomer) {
        return new CustomerService(customers, mock(ProjectRepository.class), mock(TenantMetaWriter.class),
                mock(AccessGuard.class), new TenancyProperties(singleCustomer), mock(TenantKeyRevoker.class),
                mock(TenantEventRepository.class));
    }

    private static TenantRequests.Create request(String name) {
        TenantRequests.Create request = mock(TenantRequests.Create.class);
        when(request.name()).thenReturn(name);
        return request;
    }

    private void nameAlwaysTaken() {
        Customer other = mock(Customer.class);
        when(other.getId()).thenReturn(UUID.randomUUID()); // the name check compares ids; a stored row always has one
        when(customers.findActiveByName(anyString())).thenReturn(Optional.of(other));
    }

    @Test
    void aSecondActiveCustomerIsRefusedWhenTheGuardIsOn() {
        when(customers.countActive()).thenReturn(1L);

        assertThatThrownBy(() -> service(true).create(request("Second")))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getReason()).contains("gata.tenancy.single-customer");
                });
        verify(customers, never()).saveAndFlush(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void theLockIsTakenBeforeCounting() {
        when(customers.countActive()).thenReturn(1L);

        assertThatThrownBy(() -> service(true).create(request("Second"))).isInstanceOf(ResponseStatusException.class);

        var order = inOrder(customers);
        order.verify(customers).lockCustomerCreation();
        order.verify(customers).countActive();
    }

    @Test
    void theFirstCustomerPassesTheGuard() {
        when(customers.countActive()).thenReturn(0L);
        nameAlwaysTaken();

        assertThatThrownBy(() -> service(true).create(request("First")))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getReason()).contains("already exists"));
        verify(customers).lockCustomerCreation();
    }

    @Test
    void withTheGuardOffNothingIsCountedOrLocked() {
        nameAlwaysTaken();

        assertThatThrownBy(() -> service(false).create(request("Another")))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getReason()).contains("already exists"));
        verify(customers, never()).lockCustomerCreation();
        verify(customers, never()).countActive();
    }
}
