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
    void onlyTheHl7PackageUsesTheHl7Library() {
        noClasses().that().resideOutsideOfPackage("..carebridge.hl7..")
                .should().dependOnClassesThat().resideInAPackage("ca.uhn.hl7v2..")
                .check(PRODUCTION_CODE);
    }

    @Test
    void mappingIsPure() {
        noClasses().that().resideInAPackage("..carebridge.mapping..")
                .should().dependOnClassesThat()
                .resideInAnyPackage("org.springframework..", "java.sql..", "java.net..", "java.io..", "ca.uhn.hl7v2..")
                .check(PRODUCTION_CODE);
    }

    @Test
    void nothingDependsOnTheEntryPoints() {
        classes().that().resideInAnyPackage("..carebridge.ingestion..", "..carebridge.api..")
                .should().onlyHaveDependentClassesThat()
                .resideInAnyPackage("..carebridge.ingestion..", "..carebridge.api..")
                .check(PRODUCTION_CODE);
    }

    /** Who may do what is decided in one place, by address. Controllers do not check roles themselves. */
    @Test
    void onlyTheSecurityPackageUsesSpringSecurity() {
        noClasses().that().resideOutsideOfPackage("..carebridge.security..")
                .should().dependOnClassesThat().resideInAPackage("org.springframework.security..")
                .check(PRODUCTION_CODE);
    }

    /** It names the addresses of the API as text, but needs none of the code behind them. */
    @Test
    void securityKnowsNothingAboutMessagesOrPatients() {
        noClasses().that().resideInAPackage("..carebridge.security..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "..carebridge.api..", "..carebridge.ingestion..", "..carebridge.messaging..",
                        "..carebridge.hl7..", "..carebridge.fhir..", "..carebridge.mapping..", "org.hl7.fhir..", "ca.uhn..")
                .check(PRODUCTION_CODE);
    }

    /** Any part may record what somebody did, so the audit trail depends on none of them. */
    @Test
    void theAuditTrailKnowsNothingElse() {
        noClasses().that().resideInAPackage("..carebridge.audit..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "..carebridge.api..", "..carebridge.ingestion..", "..carebridge.messaging..",
                        "..carebridge.hl7..", "..carebridge.fhir..", "..carebridge.mapping..",
                        "..carebridge.security..", "org.hl7.fhir..", "ca.uhn..")
                .check(PRODUCTION_CODE);
    }

    @Test
    void theMessageStoreKnowsNothingAboutHl7OrFhir() {
        noClasses().that().resideInAPackage("..carebridge.messaging..")
                .should().dependOnClassesThat()
                .resideInAnyPackage("..carebridge.hl7..", "..carebridge.fhir..", "org.hl7.fhir..", "ca.uhn..")
                .check(PRODUCTION_CODE);
    }
}
