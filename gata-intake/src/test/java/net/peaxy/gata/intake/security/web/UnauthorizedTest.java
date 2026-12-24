package net.peaxy.gata.intake.security.web;

import net.peaxy.gata.intake.security.KeyEvent;
import net.peaxy.gata.intake.security.KeyEventRecord;
import net.peaxy.gata.intake.security.keys.ApiKeyService;
import net.peaxy.gata.intake.security.keys.KeyInfoController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.ArrayList;
import java.util.List;

import static net.peaxy.gata.intake.security.web.TestKeys.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Authentication through HTTP: the filter, the entry point and the response headers. The rules
 * behind each decision (lookup, throttling, last use) are unit-tested in ApiKeyAuthenticatorTest;
 * this test proves what a caller sees, and that the refusals of known keys reach the event log.
 *
 * <p>Events are throttled per key for a minute in production. Here the resolution is one
 * millisecond, because the Spring context, and so the throttle, is shared by every test of the class.
 */
@WebMvcTest(controllers = KeyInfoController.class, properties = "gata.security.keys.event-resolution=PT0.001S")
@Import(AccessTestConfig.class)
class UnauthorizedTest {

    private static final String WHOAMI = "/api/v1/whoami";

    @DynamicPropertySource
    static void keys(DynamicPropertyRegistry registry) {
        AccessTestConfig.platformKeys(registry);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    TestKeys keys;
    @MockitoBean
    ApiKeyService apiKeys;

    @BeforeEach
    void clearEvents() {
        keys.events.clear();
    }

    @Test
    void everyRefusalIsTheSame401() throws Exception {
        List<MockHttpServletResponse> refusals = new ArrayList<>();
        refusals.add(call(get(WHOAMI)));
        for (String presented : List.of("", "   ", "not-a-key", UNKNOWN, REVOKED, EXPIRED, OFFICE_ONLY,
                OWNER_DELETED, OWNER_DISABLED)) {
            refusals.add(call(get(WHOAMI).header("X-API-Key", presented)));
        }

        MockHttpServletResponse first = refusals.getFirst();
        assertThat(first.getStatus()).isEqualTo(401);
        assertThat(first.getContentType()).startsWith("application/problem+json");
        assertThat(first.getHeader("WWW-Authenticate")).isEqualTo("ApiKey header=\"X-API-Key\"");
        for (MockHttpServletResponse r : refusals) {
            assertThat(r.getStatus()).isEqualTo(401);
            assertThat(r.getContentAsString()).as("a caller cannot tell why").isEqualTo(first.getContentAsString());
            assertThat(r.getHeader("WWW-Authenticate")).isEqualTo(first.getHeader("WWW-Authenticate"));
            assertThat(r.getHeader("Gata-Key-Expires")).isNull();
        }
    }

    @Test
    void refusalsOfKnownKeysAreRecordedAndUnknownKeysAreNot() throws Exception {
        call(get(WHOAMI).header("X-API-Key", REVOKED));
        call(get(WHOAMI).header("X-API-Key", EXPIRED));
        call(get(WHOAMI).header("X-API-Key", OFFICE_ONLY));
        call(get(WHOAMI).header("X-API-Key", OWNER_DELETED));
        call(get(WHOAMI).header("X-API-Key", OWNER_DISABLED));
        call(get(WHOAMI).header("X-API-Key", UNKNOWN));

        assertThat(keys.events).extracting(KeyEventRecord::event)
                .containsExactly(KeyEvent.REFUSED_REVOKED, KeyEvent.REFUSED_EXPIRED, KeyEvent.REFUSED_ADDRESS,
                        KeyEvent.REFUSED_REVOKED, KeyEvent.REFUSED_DISABLED);
        assertThat(keys.events.getFirst().keyId()).isEqualTo(keys.key(REVOKED).id());
        assertThat(keys.events.getFirst().details()).containsEntry("request", "GET " + WHOAMI);
        assertThat(keys.events.get(2).remoteAddr()).isEqualTo("127.0.0.1");
    }

    @Test
    void anAddressLimitedKeyWorksFromItsRange() throws Exception {
        MockHttpServletResponse office = call(get(WHOAMI).header("X-API-Key", OFFICE_ONLY).with(request -> {
            request.setRemoteAddr("10.1.2.3");
            return request;
        }));
        assertThat(office.getStatus()).isEqualTo(200);
        assertThat(keys.events).isEmpty();
    }

    @Test
    void aKeyCloseToExpiryIsToldWhen() throws Exception {
        MockHttpServletResponse soon = call(get(WHOAMI).header("X-API-Key", EXPIRING_SOON));
        assertThat(soon.getStatus()).isEqualTo(200);
        assertThat(soon.getHeader("Gata-Key-Expires")).isEqualTo(keys.key(EXPIRING_SOON).expiresAt().toString());

        assertThat(call(get(WHOAMI).header("X-API-Key", CUSTOMER_READ)).getHeader("Gata-Key-Expires"))
                .as("60 days left is outside the 14-day warning").isNull();
        assertThat(call(get(WHOAMI).header("X-API-Key", PLATFORM_PLAIN)).getHeader("Gata-Key-Expires"))
                .as("platform keys do not expire").isNull();
    }

    @Test
    void platformKeysAreNamedByPositionWhenUsed() throws Exception {
        assertThat(call(get(WHOAMI).header("X-API-Key", PLATFORM_PLAIN)).getStatus()).isEqualTo(200);
        assertThat(call(get(WHOAMI).header("X-API-Key", "  " + PLATFORM_HASHED + " ")).getStatus())
                .as("the header value is stripped").isEqualTo(200);

        assertThat(keys.events).extracting(KeyEventRecord::event).containsOnly(KeyEvent.PLATFORM_USED);
        assertThat(keys.events).extracting(KeyEventRecord::keyRef).containsExactly("config[0]", "config[1]");
        assertThat(keys.events).allSatisfy(e -> assertThat(e.toString()).doesNotContain(PLATFORM_PLAIN));
    }

    private MockHttpServletResponse call(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn().getResponse();
    }
}
