package net.peaxy.gata.chat.onprem.api;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import net.peaxy.gata.chat.onprem.access.Access;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.info.BuildProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The OpenAPI description, generated from the controllers. Each operation ends with its access rule,
 * read from the same annotation that is enforced, so the description cannot disagree with it.
 */
@Configuration
@ConditionalOnBooleanProperty("springdoc.api-docs.enabled")
public class OpenApiConfig {

    @Bean
    OpenAPI gataChatOpenApi(ObjectProvider<BuildProperties> build) {
        BuildProperties properties = build.getIfAvailable();
        return new OpenAPI().info(new Info()
                .title("GATA-CHAT API")
                .version(properties == null ? "unknown" : properties.getVersion())
                .description("Answers questions over released technical documents. "
                        + "Errors are RFC 9457 problem details (application/problem+json)."));
    }

    @Bean
    OperationCustomizer accessRuleInDescription() {
        return (operation, handler) -> {
            Access access = handler.getMethodAnnotation(Access.class);
            if (access != null) {
                String rule = "Access: " + access.value() + (access.reason().isBlank() ? "" : " (" + access.reason() + ")");
                String text = operation.getDescription();
                operation.setDescription(text == null || text.isBlank() ? rule : text + "\n\n" + rule);
            }
            return operation;
        };
    }
}
