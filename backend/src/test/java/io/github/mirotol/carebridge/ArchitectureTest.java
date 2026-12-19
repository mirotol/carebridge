package io.github.mirotol.carebridge;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import org.junit.jupiter.api.Test;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;

class ArchitectureTest {

    private static final JavaClasses PRODUCTION_CODE = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("io.github.mirotol.carebridge");

    @Test
    void onlyTheFhirPackageUsesTheHapiClient() {
        noClasses().that().resideOutsideOfPackage("..carebridge.fhir..")
                .should().dependOnClassesThat().resideInAPackage("ca.uhn.fhir.rest..")
                .check(PRODUCTION_CODE);
    }

    @Test
    void nothingDependsOnTheEntryPoints() {
        classes().that().resideInAnyPackage("..carebridge.ingestion..", "..carebridge.api..")
                .should().onlyHaveDependentClassesThat()
                .resideInAnyPackage("..carebridge.ingestion..", "..carebridge.api..")
                .check(PRODUCTION_CODE);
    }

    @Test
    void theMessageStoreKnowsNothingAboutFhir() {
        noClasses().that().resideInAPackage("..carebridge.messaging..")
                .should().dependOnClassesThat().resideInAnyPackage("..carebridge.fhir..", "org.hl7.fhir..", "ca.uhn..")
                .check(PRODUCTION_CODE);
    }
}
