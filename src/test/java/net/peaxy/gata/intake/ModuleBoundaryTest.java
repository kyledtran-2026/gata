package net.peaxy.gata.intake;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;

/**
 * The boundary between {@code gata-core} and {@code gata-intake}, checked while both still live in
 * one Maven module. Phase 3 of the module split turns core into its own jar; these rules make sure
 * that move is mechanical.
 *
 * <p>Uses the plain ArchUnit library with ordinary JUnit tests rather than ArchUnit's own JUnit
 * engine, so the test runs on whatever JUnit Platform version Spring Boot manages.
 */
class ModuleBoundaryTest {

    private static final String ROOT = "net.peaxy.gata";
    private static final String CORE = "net.peaxy.gata.core..";
    private static final String INTAKE = "net.peaxy.gata.intake..";

    /** Main and test classes: the package layout applies to both. */
    private static final JavaClasses ALL = new ClassFileImporter().importPackages(ROOT);

    /** Main classes only: core's tests may use JUnit and AssertJ, core itself may not. */
    private static final JavaClasses MAIN = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages(ROOT);

    /**
     * Each module has its own root package and nothing sits directly in {@code net.peaxy.gata}, so a
     * package always tells which jar owns a class and no package is split across jars.
     */
    @Test
    void everyClassBelongsToOneModule() {
        ArchRule rule = classes()
                .should().resideInAnyPackage(CORE, INTAKE)
                .because("each module has its own root package under net.peaxy.gata");
        rule.check(ALL);
    }

    /**
     * Core is a plain library that every GATA-CHAT flavor can use, the tablet included: no Spring,
     * no JPA, no AWS SDK, and nothing from intake. Jackson 3 lives in {@code tools.jackson}; its
     * annotations stayed in {@code com.fasterxml.jackson.annotation}.
     *
     * <p>Passes while core is empty ({@code allowEmptyShould}); as classes move in, the violations
     * list what still has to be untangled.
     */
    @Test
    void coreDependsOnlyOnTheJdkJacksonSlf4jAndJspecify() {
        ArchRule rule = classes()
                .that().resideInAPackage(CORE)
                .should().onlyDependOnClassesThat().resideInAnyPackage(
                        CORE,
                        "java..",
                        "tools.jackson..",
                        "com.fasterxml.jackson.annotation..",
                        "org.slf4j..",
                        "org.jspecify..")
                .allowEmptyShould(true)
                .because("gata-core is shared with GATA-CHAT and must stay framework-free");
        rule.check(MAIN);
    }
}
