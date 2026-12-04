package com.chabagan.ops.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** Hexagonal boundary: the pure domain module imports no framework, driver or adapter code. */
@AnalyzeClasses(packages = "com.chabagan.ops", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule core_has_no_framework_or_adapter_dependencies =
            noClasses().that().resideInAPackage("com.chabagan.ops.core..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "org.springframework..",
                            "java.sql..",
                            "javax.sql..",
                            "jakarta.persistence..",
                            "com.chabagan.ops.app..",
                            "..adapter..")
                    .because("core is pure Java; adapters and frameworks live in the app module");
}
