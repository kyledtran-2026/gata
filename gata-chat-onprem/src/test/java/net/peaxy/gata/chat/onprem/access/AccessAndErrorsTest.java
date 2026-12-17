package net.peaxy.gata.chat.onprem.access;

import net.peaxy.gata.chat.core.error.ChatException;
import net.peaxy.gata.chat.onprem.access.Access.Audience;
import net.peaxy.gata.chat.onprem.api.ApiExceptionHandler;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The access decision per rule and the HTTP status per exception category. */
class AccessAndErrorsTest {

    /** AccessRuleTest leaves out controllers nested in tests, so the missing rule does not fail it. */
    @RestController
    static class Endpoints {

        @GetMapping("/no-rule")
        String noRule() {
            return "reached";
        }

        @GetMapping("/user")
        @Access(Audience.USER)
        String user() {
            return "reached";
        }

        @GetMapping("/admin")
        @Access(Audience.ADMIN)
        String admin() {
            return "reached";
        }

        @GetMapping("/fail/{category}")
        @Access(value = Audience.PUBLIC, reason = "test")
        String fail(@PathVariable String category) {
            throw switch (category) {
                case "invalid" -> new ChatException.InvalidRequest("told to the caller");
                case "missing" -> new ChatException.NotFound("told to the caller");
                case "conflict" -> new ChatException.Conflict("told to the caller");
                case "unavailable" -> new ChatException.Unavailable("told to the caller", new RuntimeException("hidden"));
                default -> new IllegalStateException("hidden");
            };
        }
    }

    private final MockMvc mvc = mvc(false);

    private static MockMvc mvc(boolean localAdmin) {
        return MockMvcBuilders.standaloneSetup(new Endpoints())
                .addInterceptors(new AccessInterceptor(localAdmin))
                .setControllerAdvice(new ApiExceptionHandler())
                .build();
    }

    @ParameterizedTest
    @CsvSource({
            "/no-rule,          403, no access rule",
            "/user,             401, signed-in user",
            "/admin,            401, signed-in user",
            "/fail/invalid,     400, told to the caller",
            "/fail/missing,     404, told to the caller",
            "/fail/conflict,    409, told to the caller",
            "/fail/unavailable, 503, told to the caller",
            "/fail/bug,         500, see the server log"})
    void answersWithAProblemDetail(String path, int status, String detail) throws Exception {
        mvc.perform(get(path))
                .andExpect(status().is(status))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(content().string(containsString(detail)))
                .andExpect(content().string(not(containsString("hidden"))));
    }

    /** A call from this machine, with one thing changed. */
    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "/admin, 127.0.0.1,       localhost,    -,               -,                     200",
            "/admin, 0:0:0:0:0:0:0:1, localhost,    -,               -,                     200",
            "/admin, 127.0.0.1,       localhost,    Origin,          http://localhost:3000, 200",
            "/user,  127.0.0.1,       localhost,    -,               -,                     401",
            "/admin, 10.0.0.7,        localhost,    -,               -,                     401",
            "/admin, 127.0.0.1,       evil.example, -,               -,                     401",
            "/admin, 127.0.0.1,       localhost,    Origin,          https://evil.example,  401",
            "/admin, 127.0.0.1,       localhost,    Origin,          null,                  401",
            "/admin, 127.0.0.1,       localhost,    X-Forwarded-For, 10.0.0.7,              401"})
    void localAdminOpensAdministratorEndpointsToThisMachineOnly(String path, String from, String host, String header,
                                                                String value, int status) throws Exception {
        var request = get(path).with(r -> {
            r.setRemoteAddr(from);
            r.setServerName(host);
            return r;
        });
        if (header != null) {
            request.header(header, value);
        }
        mvc(true).perform(request).andExpect(status().is(status));
    }
}
