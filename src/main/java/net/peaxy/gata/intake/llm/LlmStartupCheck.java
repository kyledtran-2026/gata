package net.peaxy.gata.intake.llm;

import net.peaxy.gata.core.llm.LlmException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * At startup, asks the chat and vision model servers which models they serve ({@code GET /models})
 * and logs the answer next to the configured model, so a wrong URL, a stopped server, or a model
 * name the server does not know shows up in the startup log instead of as failed steps later.
 *
 * <pre>
 * Chat model server http://localhost:8789/v1 serves 3 models [gemma-4-31B-it-Q3_K_M, ...]; using gemma-4-31B-it-Q3_K_M
 * Vision model server http://localhost:8790/v1 does not list gemma-4-31B-it-Q3_K_M; it serves [qwen3-vl-8b]
 * </pre>
 *
 * <p>An ApplicationRunner, not a listener on ApplicationReadyEvent, so that with mode FAIL a
 * problem stops startup before the ingestion worker claims runs that would only fail. In mode WARN
 * (the default) problems are logged and startup goes on: the model server may simply start later,
 * and the steps retry while it is down. When chat and vision use the same server, it is asked once.
 */
@Component
@Order(0)
@EnableConfigurationProperties(LlmStartupCheckProperties.class)
public class LlmStartupCheck implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(LlmStartupCheck.class);

    private final LlmService llm;
    private final LlmStartupCheckProperties props;

    public LlmStartupCheck(LlmService llm, LlmStartupCheckProperties props) {
        this.llm = llm;
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (props.mode() == LlmStartupCheckProperties.Mode.OFF) {
            return;
        }
        List<String> problems = new ArrayList<>();
        Map<URI, List<String>> served = new HashMap<>(); // servers already asked, so a shared one is asked once
        for (LlmService.Role role : LlmService.Role.values()) {
            URI server = llm.serverUrl(role);
            try {
                List<String> available = served.get(server);
                if (available == null) {
                    available = llm.listModels(role, props.timeout()).available();
                    served.put(server, available);
                }
                LlmService.ModelList models = new LlmService.ModelList(role, server, llm.configuredModel(role), available);
                if (models.configuredAvailable()) {
                    LOG.info("{} model server {} serves {} model(s) {}; using {}", label(role), models.server(),
                            models.available().size(), models.available(), models.configured());
                } else {
                    String problem = "%s model server %s does not list %s; it serves %s".formatted(label(role),
                            models.server(), models.configured(), models.available());
                    LOG.warn(problem);
                    problems.add(problem);
                }
            } catch (LlmException e) {
                String problem = "%s model server %s cannot be reached: %s".formatted(label(role), server, e.getMessage());
                LOG.warn(problem);
                problems.add(problem);
            }
        }
        if (!problems.isEmpty() && props.mode() == LlmStartupCheckProperties.Mode.FAIL) {
            throw new IllegalStateException("LLM startup check failed (gata.llm.startup-check.mode=FAIL): "
                    + String.join("; ", problems));
        }
    }

    private static String label(LlmService.Role role) {
        return role == LlmService.Role.CHAT ? "Chat" : "Vision";
    }
}
