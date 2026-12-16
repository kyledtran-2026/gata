package net.peaxy.gata.chat.onprem;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/** GATA-CHAT is built on gata-core and gata-chat-core, and shares nothing else with GATA-Intake. */
class ModuleBoundaryTest {

    private static final String CORE = "net.peaxy.gata.core..";
    private static final String CHAT_CORE = "net.peaxy.gata.chat.core..";
    private static final String ONPREM = "net.peaxy.gata.chat.onprem..";

    private static final JavaClasses ALL = new ClassFileImporter().importPackages("net.peaxy.gata");

    /** Fails as soon as gata-intake is on this module's classpath, whether or not it is used. */
    @Test
    void everyClassIsInAModuleOnpremMayUse() {
        classes().should().resideInAnyPackage(CORE, CHAT_CORE, ONPREM)
                .because("chat depends on gata-core only, never on gata-intake")
                .check(ALL);
    }

    @Test
    void theLibrariesDoNotKnowTheApplication() {
        noClasses().that().resideInAnyPackage(CORE, CHAT_CORE)
                .should().dependOnClassesThat().resideInAPackage(ONPREM)
                .check(ALL);
    }
}
