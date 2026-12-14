package net.peaxy.gata.intake.llm;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "llm.chat")
public class LlmChatProperties extends LlmBaseProperties {
}
