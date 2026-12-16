package net.peaxy.gata.intake.security.web;

import net.peaxy.gata.intake.feedback.FeedbackController;
import net.peaxy.gata.intake.feedback.FeedbackImportService;
import net.peaxy.gata.intake.feedback.FeedbackImportService.ImportResult;
import net.peaxy.gata.intake.release.ReleaseService;
import net.peaxy.gata.intake.security.ApiPrincipal;
import net.peaxy.gata.intake.security.CurrentCaller;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.AccessException;
import net.peaxy.gata.intake.security.access.AccessGuard;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static net.peaxy.gata.intake.security.web.TestKeys.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;

/**
 * A sideloaded bundle names its project inside the file, so the check runs inside the import, after
 * the bundle is validated and before anything is stored. The service is a mock whose sideload does
 * what the real one does around the check: it calls the check with the bundle's project, and stores
 * only if the check returns.
 */
class FeedbackUploadAccessTest {

    private static final Instant LATER = Instant.now().plus(Duration.ofDays(30));

    private final TestKeys owners = new TestKeys();
    private final FeedbackImportService feedback = mock(FeedbackImportService.class);
    private final AtomicBoolean stored = new AtomicBoolean();
    private ApiPrincipal caller;
    private Path spooled;

    @Test
    void aBundleForAnotherCustomersProjectIsNotFoundAndNothingIsStored() throws Exception {
        caller = new ApiPrincipal.Customer(UUID.randomUUID(), ACME, Level.WRITE, LATER);

        assertThatThrownBy(() -> upload(FOREIGN)).isInstanceOf(AccessException.NotFound.class)
                .hasMessage("Project " + FOREIGN + " not found");
        assertThat(stored).isFalse();
        assertThat(spooled).as("the spooled file is removed either way").doesNotExist();
    }

    @Test
    void aProjectKeyStoresFeedbackOnlyForItsProject() throws Exception {
        caller = new ApiPrincipal.Project(UUID.randomUUID(), ACME, MANUALS, Level.WRITE, LATER);

        assertThatThrownBy(() -> upload(DRAWINGS)).isInstanceOf(AccessException.NotFound.class);
        assertThat(stored).isFalse();

        assertThat(upload(MANUALS).projectId()).isEqualTo(MANUALS);
        assertThat(stored).isTrue();
    }

    @Test
    void aReadKeyStoresNothing() throws Exception {
        caller = new ApiPrincipal.Project(UUID.randomUUID(), ACME, MANUALS, Level.READ, LATER);

        assertThatThrownBy(() -> upload(MANUALS)).isInstanceOf(AccessException.Forbidden.class);
        assertThat(stored).isFalse();
    }

    @Test
    void aCustomerKeyStoresFeedbackForAnyOfItsProjects() throws Exception {
        caller = new ApiPrincipal.Customer(UUID.randomUUID(), ACME, Level.WRITE, LATER);

        assertThat(upload(DRAWINGS).projectId()).isEqualTo(DRAWINGS);
        assertThat(stored).isTrue();
    }

    /** Uploads a bundle about {@code bundleProject} through the controller, as the caller set by the test. */
    @SuppressWarnings("unchecked")
    private ImportResult upload(UUID bundleProject) throws Exception {
        spooled = Files.createTempFile("feedback-test-", ".gata.zip");
        // doReturn/doAnswer stub without calling the method. when(mock.sideload(...)) would call the
        // previous stub's answer with null matchers when a test uploads twice.
        doReturn(spooled).when(feedback).spool(any());
        doAnswer(call -> {
            Consumer<UUID> projectCheck = call.getArgument(1);
            projectCheck.accept(bundleProject);
            stored.set(true);
            return new ImportResult(UUID.randomUUID(), bundleProject, 3, 3, 0, null);
        }).when(feedback).sideload(any(), any());
        CurrentCaller current = new CurrentCaller() {
            @Override
            public ApiPrincipal get() {
                return caller;
            }
        };
        FeedbackController controller = new FeedbackController(feedback, mock(ReleaseService.class),
                new AccessGuard(current, owners));
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/feedback");
        request.setContent(new byte[]{1, 2, 3});
        return controller.upload(request);
    }
}
