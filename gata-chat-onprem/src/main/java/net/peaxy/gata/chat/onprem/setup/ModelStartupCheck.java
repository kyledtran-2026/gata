package net.peaxy.gata.chat.onprem.setup;

import net.peaxy.gata.chat.core.model.ModelServer;
import net.peaxy.gata.chat.core.model.ModelServerCheck;
import net.peaxy.gata.chat.onprem.setup.ModelProperties.StartupCheck.Mode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;

/** Checks the chat and embedding servers once at startup; the mode decides what a problem does. */
@Component
@Order(2)
@EnableConfigurationProperties(ModelProperties.class)
public class ModelStartupCheck implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(ModelStartupCheck.class);

    private final ModelProperties props;
    private final ModelServerCheck check;

    public ModelStartupCheck(ModelProperties props, JsonMapper json) {
        this.props = props;
        this.check = new ModelServerCheck(json, props.startupCheck().timeout());
    }

    @Override
    public void run(ApplicationArguments args) {
        Mode mode = props.startupCheck().mode();
        if (mode == Mode.OFF) {
            return;
        }
        List<String> problems = new ArrayList<>();
        for (ModelServer server : props.servers()) {
            String problem = check.check(server).problem();
            if (problem == null) {
                LOG.info("{} is ready", server);
            } else {
                LOG.warn(problem);
                problems.add(problem);
            }
        }
        if (mode == Mode.FAIL && !problems.isEmpty()) {
            throw new IllegalStateException("Model server check failed (gata.chat.models.startup-check.mode=FAIL): "
                    + String.join("; ", problems));
        }
    }
}
