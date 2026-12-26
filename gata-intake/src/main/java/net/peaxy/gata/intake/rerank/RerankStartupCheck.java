package net.peaxy.gata.intake.rerank;

import net.peaxy.gata.intake.llm.LlmStartupCheckProperties;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Probes the reranker at startup, under the mode of the other model servers
 * ({@code gata.llm.startup-check.mode}). Switched off, or in mode OFF, it does nothing: the first search
 * probes then. In mode WARN a problem is logged and searches keep the fused order.
 */
@Component
@Order(0)
@EnableConfigurationProperties(LlmStartupCheckProperties.class)
public class RerankStartupCheck implements ApplicationRunner {

    private final RerankService rerank;
    private final LlmStartupCheckProperties props;

    public RerankStartupCheck(RerankService rerank, LlmStartupCheckProperties props) {
        this.rerank = rerank;
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (props.mode() == LlmStartupCheckProperties.Mode.OFF) {
            return;
        }
        rerank.check().filter(p -> props.mode() == LlmStartupCheckProperties.Mode.FAIL).ifPresent(problem -> {
            throw new IllegalStateException("Reranker startup check failed (gata.llm.startup-check.mode=FAIL): " + problem);
        });
    }
}
