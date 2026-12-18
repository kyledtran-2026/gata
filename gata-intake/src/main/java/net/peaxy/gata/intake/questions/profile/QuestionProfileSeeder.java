package net.peaxy.gata.intake.questions.profile;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Stores the built-in question profiles at startup. An ApplicationRunner, so it finishes before
 * the worker starts (on ApplicationReadyEvent) and step 600 always finds the default profile. An
 * invalid built-in or a default that names none stops startup, because both are configuration or
 * packaging errors that would otherwise fail every run at step 600.
 */
@Component
public class QuestionProfileSeeder implements ApplicationRunner {

    private final QuestionProfileService profiles;

    public QuestionProfileSeeder(QuestionProfileService profiles) {
        this.profiles = profiles;
    }

    @Override
    public void run(ApplicationArguments args) {
        profiles.seedBuiltins();
    }
}
