package net.peaxy.gata.chat.core;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;

/**
 * Keeps gata-chat-core a plain library on gata-core. The POM already keeps Spring and gata-intake
 * off the classpath; this test also fails when a dependency added there brings something in that
 * the code then uses.
 */
class ModuleBoundaryTest {

    private static final String CHAT_CORE = "net.peaxy.gata.chat.core..";
    private static final String CORE = "net.peaxy.gata.core..";

    private static final JavaClasses ALL = new ClassFileImporter().importPackages("net.peaxy.gata");

    /** Main classes only: the tests may use JUnit, AssertJ and the JDK's HTTP server. */
    private static final JavaClasses MAIN = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("net.peaxy.gata.chat");

    @Test
    void everyClassIsInThisModuleOrGataCore() {
        classes().should().resideInAnyPackage(CHAT_CORE, CORE)
                .because("each module has its own root package, and chat depends on gata-core only")
                .check(ALL);
    }

    @Test
    void dependsOnlyOnGataCoreTheJdkJacksonSlf4jAndJspecify() {
        classes().that().resideInAPackage(CHAT_CORE)
                .should().onlyDependOnClassesThat().resideInAnyPackage(
                        CHAT_CORE, CORE, "java..", "tools.jackson..", "com.fasterxml.jackson.annotation..",
                        "org.slf4j..", "org.jspecify..")
                .because("every GATA-CHAT flavor uses gata-chat-core, the tablet included")
                .check(MAIN);
    }
}
