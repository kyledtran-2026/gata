package net.peaxy.gata.intake.extraction.profile;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Stores the built-in profiles at startup. Runs as an ApplicationRunner, so it finishes before
 * the worker starts (on ApplicationReadyEvent) and step 400 always finds them. An invalid built-in
 * profile stops startup, because it is a packaging error.
 */
@Component
public class BuiltinProfileSeeder implements ApplicationRunner {

    private final ExtractionProfileService profiles;

    public BuiltinProfileSeeder(ExtractionProfileService profiles) {
        this.profiles = profiles;
    }

    @Override
    public void run(ApplicationArguments args) {
        profiles.seedBuiltins();
    }
}
