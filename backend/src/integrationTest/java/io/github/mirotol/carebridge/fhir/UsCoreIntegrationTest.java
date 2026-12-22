package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.hl7.fhir.common.hapi.validation.support.CommonCodeSystemsTerminologyService;
import org.hl7.fhir.common.hapi.validation.support.InMemoryTerminologyServerValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.NpmPackageValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.ValidationSupportChain;
import org.hl7.fhir.common.hapi.validation.validator.FhirInstanceValidator;
import org.hl7.fhir.r4.model.Address;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.ContactPoint;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.DiagnosticReport.DiagnosticReportStatus;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Encounter.EncounterStatus;
import org.hl7.fhir.r4.model.Enumerations.AdministrativeGender;
import org.hl7.fhir.r4.model.HumanName;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Identifier.IdentifierUse;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Observation.ObservationStatus;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Patient.LinkType;
import org.hl7.fhir.r4.model.PrimitiveType;
import org.hl7.fhir.r4.model.Resource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.testcontainers.postgresql.PostgreSQLContainer;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.support.DefaultProfileValidationSupport;
import ca.uhn.fhir.context.support.IValidationSupport;
import ca.uhn.fhir.parser.StrictErrorHandler;
import ca.uhn.fhir.rest.api.CacheControlDirective;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.client.api.ServerValidationModeEnum;
import ca.uhn.fhir.validation.FhirValidator;
import ca.uhn.fhir.validation.ResultSeverityEnum;
import io.github.mirotol.carebridge.ComposeFile;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageIssue.Code;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.security.Role;
import io.github.mirotol.carebridge.security.TestLogins;
import io.github.mirotol.carebridge.security.TestSenders;

/**
 * Proves the claims of US Core (ADR 27) from the outside: sends the example messages over HTTP as a hospital does, reads
 * back every version of every resource that the FHIR server then has, and checks each one against the official packages of
 * 6.1.0 and 9.0.0.
 *
 * <p>The check here is not the one that decides about the claim. It believes nothing, takes the profiles from the
 * resource that the server returns, and forgives no error.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "carebridge.retry.poll-interval=1h")
@AutoConfigureRestTestClient
@ExtendWith(OutputCaptureExtension.class)
// Its rules take a lot of memory, and no other test can use this application.
@DirtiesContext
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class UsCoreIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Database {

        @Bean
        @ServiceConnection
        PostgreSQLContainer appDatabase() {
            return new PostgreSQLContainer(ComposeFile.image("app-db"));
        }
    }

    private static final String US_CORE = "http://hl7.org/fhir/us/core/StructureDefinition/";
    private static final Map<String, String> PROFILES = Map.of(
            "Patient", US_CORE + "us-core-patient",
            "Encounter", US_CORE + "us-core-encounter",
            "DiagnosticReport", US_CORE + "us-core-diagnosticreport-lab",
            "Observation", US_CORE + "us-core-observation-lab");

    private static final String MRN = "https://hospital-a.example/mrn";
    private static final String SODIUM = "||139|mmol/L^^UCUM|136-145|N|||F";
    private static final String CHLORIDE = "||103|mmol/L^^UCUM|98-107|N|||F";

    /** The numbers in the example messages that belong to one story: message, patient, visit and order. */
    private static final Pattern NUMBERS =
            Pattern.compile("(?<=\\|)((?:MSG|LAB)\\d{5}(?=\\|)|\\d{5}(?=\\^\\^\\^HOSP_A)|V\\d{4}|L26-\\d{4})");

    private static final FhirStack FHIR = new FhirStack();

    /** Does not skip what it does not understand, so that nothing the server returns escapes the check. */
    private static final FhirContext CONTEXT = strict();
    private static IGenericClient direct;
    private static Map<String, FhirValidator> rules;

    @DynamicPropertySource
    static void fhirServer(DynamicPropertyRegistry registry) {
        registry.add("carebridge.fhir.base-url", FHIR::baseUrl);
    }

    @BeforeAll
    static void start() throws IOException {
        FHIR.start();
        direct = CONTEXT.newRestfulGenericClient(FHIR.baseUrl());
        var baseRules = new DefaultProfileValidationSupport(CONTEXT);
        rules = Map.of("6.1.0", rules(baseRules, "6.1.0"), "9.0.0", rules(baseRules, "9.0.0"));
    }

    @AfterAll
    static void stop() {
        FHIR.close();
        rules = null;
    }

    private static FhirContext strict() {
        FhirContext context = FhirContext.forR4();
        context.setParserErrorHandler(new StrictErrorHandler());
        context.getRestfulClientFactory().setServerValidationMode(ServerValidationModeEnum.NEVER);
        return context;
    }

    private static FhirValidator rules(IValidationSupport baseRules, String version) throws IOException {
        var usCore = new NpmPackageValidationSupport(CONTEXT);
        usCore.loadPackageFromClasspath("us-core/hl7.fhir.us.core-" + version + ".tgz");
        var validator = new FhirInstanceValidator(new ValidationSupportChain(baseRules, usCore,
                UsCoreCodeLists.support(CONTEXT), new CommonCodeSystemsTerminologyService(CONTEXT),
                new InMemoryTerminologyServerValidationSupport(CONTEXT)));
        validator.setErrorForUnknownProfiles(true);
        return CONTEXT.newValidator().registerValidatorModule(validator);
    }

    @Autowired
    private RestTestClient http;

    @Autowired
    private JdbcClient jdbc;

    private RestTestClient sender;

    @BeforeEach
    void createSender() {
        sender = TestSenders.sender(http, jdbc);
    }

    /** Every file in fixtures/hl7, in the order in which a hospital would send them. */
    @Test
    void whatTheExamplesWriteFollowsUsCoreAndSaysSo() {
        var story = new Story("ALL");
        story.send("adt-a01-admission.hl7");
        story.sendRejected("adt-a01-missing-mrn.hl7");
        story.send("oru-r01-electrolytes.hl7");
        story.send("oru-r01-electrolytes-correction.hl7");
        story.send("oru-r01-other-value-types.hl7");
        story.send("adt-a03-discharge.hl7");
        story.send("adt-a13-cancel-discharge.hl7");
        story.send("adt-a08-new-name.hl7");
        story.send("adt-a01-later-admission.hl7");
        story.send("adt-a01-second-record.hl7");
        story.send("adt-a40-merge.hl7");
        story.send("oru-r01-retired-number.hl7");
        // These two contradict the story above, so they get patients of their own.
        var cancelled = new Story("CANCELLED");
        cancelled.send("adt-a01-admission.hl7");
        cancelled.send("adt-a11-cancel-admission.hl7");
        var approved = new Story("APPROVED");
        approved.send("adt-a01-admission.hl7");
        approve(approved.sendRejected("adt-a08-corrected-birth-date.hl7"));

        assertThat(Stream.of(story, cancelled, approved).flatMap(one -> one.sent.stream()).collect(Collectors.toSet()))
                .as("a new example belongs into one of these stories").isEqualTo(exampleFiles());

        String ada = story.patient("12345");
        List<Resource> written = everyVersionOf(ada, story.patient("67890"));
        assertFollowUsCoreAndSaySo(written);
        assertThat(latest(written, Patient.class)).hasSize(2);
        assertThat(latest(written, Encounter.class)).extracting(Encounter::getStatus)
                .containsOnly(EncounterStatus.INPROGRESS).hasSize(3);
        // The steps in between count too, such as the visit that had ended and the result before its correction.
        assertThat(versions(written, Encounter.class)).extracting(Encounter::getStatus)
                .contains(EncounterStatus.FINISHED);
        assertThat(latest(written, DiagnosticReport.class)).extracting(DiagnosticReport::getStatus)
                .containsExactlyInAnyOrder(DiagnosticReportStatus.CORRECTED, DiagnosticReportStatus.FINAL,
                        DiagnosticReportStatus.PRELIMINARY, DiagnosticReportStatus.FINAL);
        // Four electrolytes, three antibodies, a culture, and one for the retired number.
        assertThat(latest(written, Observation.class)).hasSize(9);
        assertThat(versions(written, Observation.class)).extracting(Observation::getStatus)
                .contains(ObservationStatus.FINAL, ObservationStatus.CORRECTED, ObservationStatus.PRELIMINARY);

        written = everyVersionOf(cancelled.patient("12345"), approved.patient("12345"));
        assertFollowUsCoreAndSaySo(written);
        assertThat(latest(written, Encounter.class)).extracting(Encounter::getStatus)
                .containsExactlyInAnyOrder(EncounterStatus.CANCELLED, EncounterStatus.INPROGRESS);
        assertThat(latest(written, Patient.class)).extracting(patient ->
                patient.getBirthDateElement().getValueAsString()).containsExactlyInAnyOrder("1970-05-17", "1970-07-15");
    }

    /** The examples have only final, corrected and preliminary results. */
    @Test
    void resultsThatArePendingCancelledOrWithdrawnFollowUsCoreToo() {
        var story = new Story("STATES");
        story.send("adt-a01-admission.hl7");
        // Sodium is pending and chloride cannot be obtained. Neither has a value.
        story.send("oru-r01-electrolytes.hl7", "||CH|F", "||CH|P", SODIUM, "||||||||I", CHLORIDE, "||||||||X");
        List<Resource> written = everyVersionOf(story.patient("12345"));
        assertThat(latest(written, Observation.class)).extracting(Observation::getStatus).containsExactlyInAnyOrder(
                ObservationStatus.REGISTERED, ObservationStatus.FINAL, ObservationStatus.CANCELLED,
                ObservationStatus.FINAL);

        // Then sodium arrives, and everything is withdrawn.
        story.send("oru-r01-electrolytes.hl7", "LAB00001", "LAB00011", CHLORIDE, "||||||||X");
        story.send("oru-r01-electrolytes.hl7", "LAB00001", "LAB00012", "||CH|F", "||CH|C", "|||F\r", "|||W\r");
        written = everyVersionOf(story.patient("12345"));
        assertThat(latest(written, Observation.class)).extracting(Observation::getStatus)
                .hasSize(4).containsOnly(ObservationStatus.ENTEREDINERROR);
        assertThat(latest(written, DiagnosticReport.class)).singleElement()
                .extracting(DiagnosticReport::getStatus).isEqualTo(DiagnosticReportStatus.ENTEREDINERROR);
        assertFollowUsCoreAndSaySo(written);
    }

    /** Name, gender and visit type are missing, then sent, then removed. */
    @Test
    void whatIsMarkedAsMissingFollowsUsCoreToo() {
        var story = new Story("MISSING");
        story.send("adt-a01-admission.hl7", "Example^Ada^M^^^^L", "", "|F||2028", "|||2028");
        assertHasNoNameAndNoGender(read(story.patient("12345")));
        story.send("adt-a08-new-name.hl7");
        assertThat(read(story.patient("12345")).getGender()).isEqualTo(AdministrativeGender.FEMALE);
        story.send("adt-a08-new-name.hl7", "MSG00005", "MSG00025", "20261220090000", "20261220093000",
                "Married^Ada^M^^^^L", "\"\"", "|F\r", "|\"\"\r");
        assertHasNoNameAndNoGender(read(story.patient("12345")));

        assertFollowUsCoreAndSaySo(everyVersionOf(story.patient("12345")));
    }

    /** The other direction: what does not follow a profile must not claim it. */
    @Test
    void whatDoesNotFollowItsProfileClaimsNothing() {
        var story = new Story("OTHER");
        story.send("adt-a01-admission.hl7");
        InboundMessage radiology = story.send("oru-r01-electrolytes.hl7", "||CH|F", "||RAD|F");
        assertThat(radiology.issues()).isEmpty();
        List<Resource> written = everyVersionOf(story.patient("12345"));
        assertThat(written).filteredOn(resource -> resource instanceof DiagnosticReport || resource instanceof Observation)
                .hasSize(5).allSatisfy(resource -> assertThat(claimsOf(resource)).isEmpty());

        // A final report without the time when it was released.
        InboundMessage incomplete = story.send("oru-r01-electrolytes-correction.hl7",
                "L26-1001", "L26-1005", "20261219131000", "", "||CH|C", "||CH|F", "|||C\r", "|||F\r");
        assertThat(incomplete.issues()).extracting(MessageIssue::code).containsExactly(Code.PROFILE_NOT_MET);
        List<DiagnosticReport> reports = latest(everyVersionOf(story.patient("12345")), DiagnosticReport.class);
        assertThat(reports).hasSize(2).allSatisfy(report -> assertThat(claimsOf(report)).isEmpty());
        DiagnosticReport untimed = reports.stream().filter(report -> !report.hasIssued()).findFirst().orElseThrow();
        untimed.getMeta().addProfile(PROFILES.get("DiagnosticReport"));
        assertBreaksUsCore(untimed);
    }

    /** Each record keeps its own data, and everything that the server has moved is still true. */
    @Test
    void bothRecordsFollowUsCoreAfterAMergeAndAfterLaterMessages(CapturedOutput log) {
        var story = new Story("MERGE");
        story.send("adt-a01-admission.hl7");
        story.send("adt-a01-second-record.hl7", "|19700517|F\r", "|19700517|M||2054-5^Black or African American^HL70005"
                + "|7 Sample Road^^Sampleville^CA^99998^USA^H||^PRN^PH^^1^415^5550199|||||||||H^Hispanic or Latino^HL70189\r");
        story.send("oru-r01-electrolytes.hl7", "12345", "67890", "V9001", "V9004");
        String survivor = story.patient("12345");
        String retired = story.patient("67890");
        Patient survivorBefore = read(survivor);
        Patient retiredBefore = read(retired);
        assertThat(retiredBefore.getExtension()).hasSize(2);

        assertThat(story.send("adt-a40-merge.hl7").issues()).isEmpty();

        assertThat(everyVersionOf(retired)).hasOnlyElementsOfType(Patient.class);
        List<Resource> moved = everyVersionOf(survivor);
        assertThat(latest(moved, Encounter.class)).hasSize(2);
        assertThat(latest(moved, DiagnosticReport.class)).hasSize(1);
        assertThat(latest(moved, Observation.class)).hasSize(4);
        assertFollowUsCoreAndSaySo(everyVersionOf(survivor, retired));
        assertSameData(survivorBefore, read(survivor));
        assertSameData(retiredBefore, read(retired));

        // The hospital and the laboratory learn of it late. What they say about the patient does not count.
        InboundMessage late = story.send("adt-a08-new-name.hl7", "MSG00005", "MSG00015", "12345", "67890", "V9001",
                "V9004", "|F\r", "|M||1002-5|9 Late Lane^^Lateville^TX||^PRN^PH^^1^512^5550111\r");
        assertThat(late.issues()).extracting(MessageIssue::code).contains(Code.RETIRED_NUMBER);
        story.send("oru-r01-retired-number.hl7");
        assertSameData(survivorBefore, read(survivor));
        assertSameData(retiredBefore, read(retired));

        story.send("adt-a08-new-name.hl7", "20261220090000", "20261222090000",
                "|F\r", "|F||2106-3|3 New Street^^Newtown^NJ||^PRN^PH^^1^201^5550122\r");
        Patient updated = read(survivor);
        assertThat(updated.getNameFirstRep().getFamily()).isEqualTo("Married");
        assertThat(updated.getAddress()).extracting(Address::getCity).containsExactly("Newtown");
        assertThat(updated.getTelecom()).extracting(ContactPoint::getValue)
                .containsExactly("+1 201 5550122", "+1 212 5550123 X45");
        assertThat(updated.getLink()).singleElement().extracting(Patient.PatientLinkComponent::getType)
                .isEqualTo(LinkType.REPLACES);
        assertThat(updated.getIdentifier()).extracting(Identifier::getUse).contains(IdentifierUse.OLD);
        assertSameData(retiredBefore, read(retired));

        List<Resource> written = everyVersionOf(survivor, retired);
        assertThat(latest(written, DiagnosticReport.class)).hasSize(2);
        assertFollowUsCoreAndSaySo(written);
        assertThat(log.getAll() + FHIR.serverLog()).doesNotContain("Sampleville", "Lateville", "Newtown", "5550199",
                "5550111", "5550122", "2054-5", "1002-5", "African", "Hispanic", "Married");
        assertThat(late.issues().toString()).doesNotContain("Lateville", "5550111", "1002-5", "Married");
    }

    /** A placeholder is not replaced by what the other record knows, and it still counts as an answer. */
    @Test
    void mergesRecordsWithPlaceholders() {
        String[] nothingKnown = {"Example^Ada^M^^^^L", "", "|19700517|F", "|19700517|"};
        var survivorUnknown = new Story("BLANK1");
        survivorUnknown.send("adt-a01-admission.hl7", nothingKnown);
        survivorUnknown.send("adt-a01-second-record.hl7");
        survivorUnknown.send("adt-a40-merge.hl7");
        assertHasNoNameAndNoGender(read(survivorUnknown.patient("12345")));
        assertThat(read(survivorUnknown.patient("67890")).getNameFirstRep().getFamily()).isEqualTo("Example");

        var retiredUnknown = new Story("BLANK2");
        retiredUnknown.send("adt-a01-admission.hl7");
        retiredUnknown.send("adt-a01-second-record.hl7", nothingKnown);
        retiredUnknown.send("adt-a40-merge.hl7");
        assertThat(read(retiredUnknown.patient("12345")).getGender()).isEqualTo(AdministrativeGender.FEMALE);
        assertHasNoNameAndNoGender(read(retiredUnknown.patient("67890")));

        for (Story story : List.of(survivorUnknown, retiredUnknown)) {
            story.send("adt-a08-new-name.hl7", "20261220090000", "20261222090000");
            assertThat(read(story.patient("12345")).getName()).singleElement()
                    .extracting(HumanName::getFamily).isEqualTo("Married");
            assertFollowUsCoreAndSaySo(everyVersionOf(story.patient("12345"), story.patient("67890")));
        }
    }

    /** The server does not add a claim, and CareBridge does not add one for what it has not written. */
    @Test
    void aMergeGivesNoClaimToARecordWithoutOne() {
        var story = new Story("UNCLAIMED");
        story.send("adt-a01-admission.hl7");
        story.send("adt-a01-second-record.hl7");
        for (String number : List.of("12345", "67890")) {
            Patient old = read(story.patient(number)).setGender(null);
            old.getMeta().setProfile(null);
            direct.update().resource(old).execute();
        }

        assertThat(story.send("adt-a40-merge.hl7").issues()).isEmpty();
        assertThat(claimsOf(read(story.patient("12345")))).isEmpty();
        assertThat(claimsOf(read(story.patient("67890")))).isEmpty();

        story.send("adt-a08-new-name.hl7", "20261220090000", "20261222090000");
        assertFollowUsCoreAndSaySo(List.of(read(story.patient("12345"))));
        assertThat(claimsOf(read(story.patient("67890")))).as("nobody writes to a retired record").isEmpty();
    }

    /** The server moves an identifier without asking anybody. US Core demands that each one says who assigned it. */
    @Test
    void aMergeDoesNotLeaveAFalseClaim() {
        var story = new Story("FALSE");
        story.send("adt-a01-admission.hl7");
        story.send("adt-a01-second-record.hl7");
        // As another system may have written it. The server does not check that.
        Patient other = read(story.patient("67890"));
        other.addIdentifier().setValue("no system");
        other.getMeta().setProfile(null);
        direct.update().resource(other).execute();

        InboundMessage merge = story.send("adt-a40-merge.hl7");

        Patient survivor = read(story.patient("12345"));
        assertThat(survivor.getIdentifier()).hasSize(3);
        assertThat(claimsOf(survivor)).isEmpty();
        assertThat(merge.issues()).singleElement().satisfies(issue -> {
            assertThat(issue).extracting(MessageIssue::isError, MessageIssue::code, MessageIssue::location)
                    .containsExactly(false, Code.PROFILE_NOT_MET, "PID");
            assertThat(issue.description()).contains("Patient.identifier").doesNotContain("no system", "12345", "67890");
        });
        // Only the claim is gone. The other record never lost anything.
        assertThat(survivor.getAddress()).hasSize(1);
        assertThat(survivor.getLink()).hasSize(1);

        // Sent again: it is done, and there is nothing left to say.
        assertThat(story.send("adt-a40-merge.hl7", "MSG00010", "MSG00020").issues()).isEmpty();
        assertThat(version(read(story.patient("12345")))).isEqualTo(version(survivor));
    }

    /** As CareBridge wrote them before it knew US Core. */
    @Test
    void theNextMessageThatChangesAnOldResourceAddsWhatIsMissing() {
        var story = new Story("BEFORE");
        story.send("adt-a01-admission.hl7");
        story.send("oru-r01-electrolytes.hl7");
        String id = story.patient("12345");
        List<Resource> current = everyVersionOf(id);
        for (Resource resource : current) {
            resource.getMeta().setProfile(null);
            switch (resource) {
                case Patient patient -> patient.setGender(null);
                case Encounter visit -> visit.setType(null);
                case DiagnosticReport report -> report.getCategory().removeIf(category ->
                        category.getCodingFirstRep().getCode().equals("LAB"));
                default -> { }
            }
            direct.update().resource(resource).execute();
            resource.getMeta().addProfile(PROFILES.get(resource.fhirType()));
            if (!(resource instanceof Observation)) {
                assertBreaksUsCore(resource);
            }
        }

        // This one says nothing about the gender, and the laboratory corrects only the potassium.
        story.send("adt-a03-discharge.hl7", "Example^Ada", "Later^Ada", "|F\r", "|\r");
        story.send("oru-r01-electrolytes-correction.hl7");

        List<Resource> written = everyVersionOf(id);
        assertThat(latest(written, Patient.class)).singleElement()
                .extracting(Patient::getGender).isEqualTo(AdministrativeGender.UNKNOWN);
        List<Resource> changed = written.stream().filter(resource -> version(resource) == 3).toList();
        assertThat(changed).extracting(Resource::fhirType)
                .containsExactlyInAnyOrder("Patient", "Encounter", "DiagnosticReport", "Observation");
        assertFollowUsCoreAndSaySo(changed);
        // Nobody has said anything about the other results, so they stay as they were.
        assertThat(latest(written, Observation.class)).filteredOn(result -> version(result) == 2)
                .hasSize(3).allSatisfy(result -> assertThat(claimsOf(result)).isEmpty());
    }

    /** Whoever wrote it, also in the tests above: whatever claims a profile follows it. */
    @Test
    @Order(Integer.MAX_VALUE)
    void nothingOnTheServerClaimsWhatItDoesNotFollow() {
        for (String type : PROFILES.keySet()) {
            List<Resource> all = everyPage(type + "?_count=200");
            assertThat(all).as(type).hasSizeGreaterThan(5);
            assertThat(all).filteredOn(Resource::hasMeta).filteredOn(resource -> resource.getMeta().hasProfile())
                    .isNotEmpty().allSatisfy(resource -> assertThat(errors(resource)).isEmpty());
        }
    }

    /** A check that finds nothing proves something only if it would find a mistake. */
    @Test
    void theCheckNoticesWhatIsMissing() {
        var story = new Story("CHECK");
        story.send("adt-a01-admission.hl7");
        story.send("oru-r01-electrolytes.hl7");
        List<Resource> written = everyVersionOf(story.patient("12345"));
        assertFollowUsCoreAndSaySo(written);

        assertBreaksUsCore(latest(written, Patient.class).getFirst().setName(null));
        assertBreaksUsCore(latest(written, Encounter.class).getFirst().setType(null));
        assertBreaksUsCore(latest(written, DiagnosticReport.class).getFirst().setIssued(null));
        assertBreaksUsCore(latest(written, Observation.class).getFirst().setValue(null));
        Patient wrongRace = latest(everyVersionOf(story.patient("12345")), Patient.class).getFirst();
        ((Coding) wrongRace.getExtensionByUrl(US_CORE + "us-core-race").getExtensionFirstRep().getValue())
                .setCode("9999-9");
        assertBreaksUsCore(wrongRace);
    }

    /**
     * A copy of the example messages with numbers of its own, so that no story meets the patients, visits and orders of
     * another one.
     */
    private final class Story {

        private final String name;
        private final Set<String> sent = new HashSet<>();

        Story(String name) {
            this.name = name;
        }

        /** @param replacements what to change in the example, in pairs. The numbers are still those of the example */
        InboundMessage send(String file, String... replacements) {
            InboundMessage message = post(file, replacements);
            assertThat(message.status()).as(file + " " + message.issues()).isEqualTo(MessageStatus.SUCCEEDED);
            return message;
        }

        InboundMessage sendRejected(String file) {
            InboundMessage message = post(file);
            assertThat(message.status()).as(file).isEqualTo(MessageStatus.REJECTED);
            return message;
        }

        private InboundMessage post(String file, String... replacements) {
            sent.add(file);
            String message = example(file);
            for (int i = 0; i < replacements.length; i += 2) {
                assertThat(message).as(file).contains(replacements[i]);
                message = message.replace(replacements[i], replacements[i + 1]);
            }
            message = NUMBERS.matcher(message).replaceAll(Matcher.quoteReplacement(name) + "-$1");
            return sender.post().uri("/api/messages/hl7").contentType(MediaType.valueOf("application/hl7-v2"))
                    .body(message.getBytes(StandardCharsets.US_ASCII)).exchange()
                    .expectBody(InboundMessage.class).returnResult().getResponseBody();
        }

        /** The ID of the patient who has this number from the examples as the current one. */
        String patient(String recordNumber) {
            String number = name + "-" + recordNumber;
            return search("Patient?identifier=" + MRN + "|" + number).stream().map(Patient.class::cast)
                    .filter(patient -> patient.getIdentifier().stream().anyMatch(identifier ->
                            number.equals(identifier.getValue()) && identifier.getUse() != IdentifierUse.OLD))
                    .map(UsCoreIntegrationTest::idOf).findFirst().orElseThrow();
        }
    }

    private void approve(InboundMessage message) {
        TestLogins.as(Role.SUPERVISOR, http, jdbc).post()
                .uri("/api/messages/{id}/birth-date-approval", message.id()).exchange().expectStatus().isOk();
    }

    /** Reads the patients and everything that is about them, with all earlier versions, from the FHIR server. */
    private static List<Resource> everyVersionOf(String... patients) {
        var written = new ArrayList<Resource>();
        for (String patient : patients) {
            written.addAll(history("Patient/" + patient + "/_history"));
            for (String type : List.of("Encounter", "DiagnosticReport", "Observation")) {
                for (Resource resource : search(type + "?subject=Patient/" + patient)) {
                    written.addAll(history(type + "/" + idOf(resource) + "/_history"));
                }
            }
        }
        return written;
    }

    private static List<Resource> history(String path) {
        return everyPage(path + "?_count=200");
    }

    private static List<Resource> search(String query) {
        return everyPage(query + "&_count=200");
    }

    private static List<Resource> everyPage(String path) {
        var found = new ArrayList<Resource>();
        Bundle page = direct.search().byUrl(FHIR.baseUrl() + "/" + path)
                .cacheControl(new CacheControlDirective().setNoCache(true)).returnBundle(Bundle.class).execute();
        while (page != null) {
            page.getEntry().forEach(entry -> found.add(entry.getResource()));
            page = page.getLink(Bundle.LINK_NEXT) == null ? null : direct.loadPage().next(page).execute();
        }
        return found;
    }

    private static Patient read(String id) {
        return direct.read().resource(Patient.class).withId(id).execute();
    }

    private static <T extends Resource> List<T> versions(List<Resource> written, Class<T> type) {
        return written.stream().filter(type::isInstance).map(type::cast).toList();
    }

    private static <T extends Resource> List<T> latest(List<Resource> written, Class<T> type) {
        return List.copyOf(versions(written, type).stream().collect(Collectors.toMap(
                UsCoreIntegrationTest::idOf, resource -> resource,
                (one, other) -> version(one) > version(other) ? one : other)).values());
    }

    private static void assertFollowUsCoreAndSaySo(List<Resource> written) {
        assertThat(written).isNotEmpty().allSatisfy(resource -> {
            assertThat(claimsOf(resource)).containsExactly(PROFILES.get(resource.fhirType()));
            assertThat(errors(resource)).isEmpty();
        });
    }

    /** In both versions. The resource has to claim its profile, or nobody would look at it. */
    private static void assertBreaksUsCore(Resource resource) {
        assertThat(claimsOf(resource)).containsExactly(PROFILES.get(resource.fhirType()));
        assertThat(errors(resource)).as(resource.fhirType()).anyMatch(error -> error.startsWith("6.1.0"));
    }

    /** What the two versions of US Core and base FHIR say about a resource and the profiles that it claims. */
    private static List<String> errors(Resource resource) {
        return rules.entrySet().stream().flatMap(version ->
                version.getValue().validateWithResult(resource).getMessages().stream()
                        .filter(message -> message.getSeverity().compareTo(ResultSeverityEnum.ERROR) >= 0)
                        .map(message -> version.getKey() + " " + message.getLocationString() + ": "
                                + message.getMessage())).toList();
    }

    private static void assertHasNoNameAndNoGender(Patient patient) {
        assertThat(patient.getName()).singleElement().satisfies(name -> {
            assertThat(name.hasFamily() || name.hasGiven() || name.hasText()).isFalse();
            assertThat(name.getExtension()).hasSize(1);
        });
        assertThat(patient.getGender()).isEqualTo(AdministrativeGender.UNKNOWN);
    }

    /** Everything that a message can say about a patient, except the numbers. */
    private static void assertSameData(Patient before, Patient after) {
        assertThat(dataOf(after)).isEqualTo(dataOf(before));
    }

    private static String dataOf(Patient patient) {
        Patient data = patient.copy();
        data.setId((String) null);
        data.setMeta(null).setImplicitRules(null);
        data.setIdentifier(null).setLink(null).setActiveElement(null);
        return CONTEXT.newJsonParser().encodeResourceToString(data);
    }

    private static List<String> claimsOf(Resource resource) {
        return resource.getMeta().getProfile().stream().map(PrimitiveType::getValue).toList();
    }

    private static String idOf(Resource resource) {
        return resource.getIdElement().getIdPart();
    }

    private static int version(Resource resource) {
        return Integer.parseInt(resource.getMeta().getVersionId());
    }

    private static Set<String> exampleFiles() {
        try (Stream<Path> files = Files.list(ComposeFile.REPO_ROOT.resolve("fixtures/hl7"))) {
            return files.map(file -> file.getFileName().toString()).collect(Collectors.toSet());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String example(String file) {
        try {
            return Files.readString(ComposeFile.REPO_ROOT.resolve("fixtures/hl7").resolve(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
