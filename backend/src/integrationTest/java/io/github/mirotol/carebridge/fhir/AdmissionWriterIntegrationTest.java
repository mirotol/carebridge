package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import org.hl7.fhir.r4.model.Address;
import org.hl7.fhir.r4.model.Address.AddressUse;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.ContactPoint;
import org.hl7.fhir.r4.model.ContactPoint.ContactPointSystem;
import org.hl7.fhir.r4.model.ContactPoint.ContactPointUse;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Enumerations.AdministrativeGender;
import org.hl7.fhir.r4.model.HumanName.NameUse;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.PrimitiveType;
import org.hl7.fhir.r4.model.Resource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.api.CacheControlDirective;
import ca.uhn.fhir.rest.client.api.IClientInterceptor;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.client.api.IHttpRequest;
import ca.uhn.fhir.rest.client.api.IHttpResponse;
import io.github.mirotol.carebridge.hl7.Admission;
import io.github.mirotol.carebridge.hl7.AdmissionMessages;
import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.ContactDetails;
import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.hl7.FieldValue.Absent;
import io.github.mirotol.carebridge.hl7.FieldValue.Present;
import io.github.mirotol.carebridge.hl7.PersonName;
import io.github.mirotol.carebridge.hl7.RaceAndEthnicity;
import io.github.mirotol.carebridge.mapping.AdmissionChanges;
import io.github.mirotol.carebridge.mapping.AdmissionMapper;
import io.github.mirotol.carebridge.mapping.AdmissionPart;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageIssue.Code;
import io.github.mirotol.carebridge.messaging.MessageType;

/** Each test uses its own record and visit numbers, so that they can share one server. */
class AdmissionWriterIntegrationTest {

    private static final FhirStack STACK = new FhirStack();
    private static final FhirContext CONTEXT = FhirContext.forR4();
    private static final String MRN_SYSTEM = "https://a.example/mrn";
    private static final String VISIT_SYSTEM = "https://a.example/visit";
    private static final String US_CORE = "http://hl7.org/fhir/us/core/StructureDefinition/";

    private static final Set<AdmissionPart> EVERYTHING = EnumSet.allOf(AdmissionPart.class);
    private static final Set<AdmissionPart> ONLY_THE_VISIT = Set.of(AdmissionPart.VISIT);
    private static final Set<AdmissionPart> ONLY_THE_PATIENT = Set.of(AdmissionPart.PATIENT);
    private static final Set<AdmissionPart> ONLY_THE_END = Set.of(AdmissionPart.END);
    private static final Set<AdmissionPart> NOTHING = Set.of();

    private static IGenericClient client;
    private static AdmissionWriter writer;

    @BeforeAll
    static void start() {
        STACK.start();
        client = CONTEXT.newRestfulGenericClient(STACK.baseUrl());
        writer = writerUsing(client);
    }

    @AfterAll
    static void stop() {
        STACK.close();
    }

    @Test
    void createsThePatientAndTheVisit() {
        assertThat(writer.write(admission("new-1", "new-v1", "Example", "19700517"), EVERYTHING)).isEmpty();

        Patient patient = onlyPatient("new-1");
        Encounter encounter = onlyVisit("new-v1");
        assertThat(patient.getNameFirstRep().getFamily()).isEqualTo("Example");
        assertThat(encounter.getSubject().getReference()).isEqualTo("Patient/" + idOf(patient));
        assertThat(encounter.getClass_().getCode()).isEqualTo("IMP");
    }

    @Test
    void keepsWhatTheMessageDoesNotMention() {
        Patient existing = existingPatient("merge-1");
        existing.addTelecom().setSystem(ContactPointSystem.PHONE).setValue("555-0100");
        client.create().resource(existing).execute();

        assertThat(writer.write(admission("merge-1", "merge-v1", "Married", null), EVERYTHING)).isEmpty();

        Patient patient = onlyPatient("merge-1");
        assertThat(patient.getNameFirstRep().getFamily()).isEqualTo("Married");
        assertThat(patient.getTelecomFirstRep().getValue()).isEqualTo("555-0100");
        assertThat(patient.getBirthDateElement().getValueAsString()).isEqualTo("1970-05-17");
    }

    /** The second write has to see the first one, not a search result that the server remembered. */
    @Test
    void updatesAPatientThatWasCreatedAMomentAgo() {
        writer.write(admission("twice-1", "twice-v1", "First", "19700517"), EVERYTHING);
        writer.write(admission("twice-1", "twice-v2", "Second", "19700517"), EVERYTHING);

        assertThat(onlyPatient("twice-1").getNameFirstRep().getFamily()).isEqualTo("Second");
        assertThat(onlyVisit("twice-v2").getSubject().getReference())
                .isEqualTo(onlyVisit("twice-v1").getSubject().getReference());
    }

    @Test
    void changesNothingWhenTheSameAdmissionIsWrittenAgain() {
        writer.write(admission("same-1", "same-v1", "Example", "19700517"), EVERYTHING);
        assertThat(writer.write(admission("same-1", "same-v1", "Example", "19700517"), EVERYTHING)).isEmpty();

        assertThat(onlyPatient("same-1").getMeta().getVersionId()).isEqualTo("1");
        assertThat(onlyVisit("same-v1").getMeta().getVersionId()).isEqualTo("1");
    }

    @Test
    void claimsUsCoreForWhatFollowsIt() {
        assertThat(writer.write(admission("claim-1", "claim-v1", "Example", "19700517"), EVERYTHING)).isEmpty();

        assertThat(claimsOf(onlyPatient("claim-1"))).containsExactly(US_CORE + "us-core-patient");
        assertThat(claimsOf(onlyVisit("claim-v1"))).containsExactly(US_CORE + "us-core-encounter");
    }

    /** The server has to give back what we wrote, or every repeat would look like a change. */
    @Test
    void marksWhatIsMissingAsUnknownAndRepeatsNothing() {
        AdmissionChanges changes = message(MessageType.ADMISSION, "missing-1", "missing-v1", null, "19700517",
                new Absent<>(), new Absent<>(), new Absent<>());

        assertThat(writer.write(changes, EVERYTHING))
                .extracting(MessageIssue::isError, MessageIssue::code, MessageIssue::location).containsExactly(
                        tuple(false, Code.MISSING_VALUE, "PID-5"), tuple(false, Code.MISSING_VALUE, "PID-8"));
        assertThat(writer.write(changes, EVERYTHING)).isEmpty();

        Patient patient = onlyPatient("missing-1");
        assertThat(patient.getMeta().getVersionId()).isEqualTo("1");
        assertThat(patient.getName()).singleElement().satisfies(name -> {
            assertThat(name.getNameAsSingleString()).isNullOrEmpty();
            assertThat(name.hasExtension()).isTrue();
        });
        assertThat(patient.getGender()).isEqualTo(AdministrativeGender.UNKNOWN);
        assertThat(claimsOf(patient)).containsExactly(US_CORE + "us-core-patient");
        Encounter visit = onlyVisit("missing-v1");
        assertThat(visit.getMeta().getVersionId()).isEqualTo("1");
        assertThat(visit.getTypeFirstRep().getCodingFirstRep().getCode()).isEqualTo("unknown");
        assertThat(claimsOf(visit)).containsExactly(US_CORE + "us-core-encounter");

        assertThat(writer.write(admission("missing-1", "missing-v1", "Example", "19700517"), EVERYTHING)).isEmpty();
        assertThat(onlyPatient("missing-1").getName()).singleElement().satisfies(name -> {
            assertThat(name.getFamily()).isEqualTo("Example");
            assertThat(name.hasExtension()).isFalse();
        });
        assertThat(onlyPatient("missing-1").getGender()).isEqualTo(AdministrativeGender.FEMALE);
        assertThat(onlyVisit("missing-v1").getTypeFirstRep().getCodingFirstRep().getCode()).isEqualTo("E");
    }

    /**
     * The server has to keep our extension, or nobody could tell any more which field an entry came from, and a repeat
     * would look like a change.
     */
    @Test
    void changesOnlyTheAddressesAndNumbersOfTheFieldAndRepeatsNothing() {
        String home = "^PRN^PH^^1^212^5550100~^PRN^CP^^1^212^5550102~^NET^Internet^ada@example.com";
        String address = "12 Example Street^Apt 4^Exampletown^NY^99999^USA^H^^^^^^20260101";
        Patient existing = existingPatient("12345");
        existing.addAddress().setUse(AddressUse.OLD).addLine("1 Former Street");
        existing.addTelecom().setSystem(ContactPointSystem.PHONE).setUse(ContactPointUse.MOBILE).setValue("555-0199");
        client.create().resource(existing).execute();

        assertThat(writeContacts(address, home, "^WPN^PH^^1^212^5550123^45")).isEmpty();
        assertThat(writeContacts(address, home, "^WPN^PH^^1^212^5550123^45")).isEmpty();
        assertThat(writeContacts("", "", "")).isEmpty();

        Patient written = onlyPatient("12345");
        assertThat(written.getMeta().getVersionId()).isEqualTo("2");
        assertThat(claimsOf(written)).containsExactly(US_CORE + "us-core-patient");
        assertThat(written.getAddress()).extracting(entry -> entry.getLine().getFirst().getValue())
                .containsExactly("1 Former Street", "12 Example Street");
        assertThat(written.getAddress().getLast().getPeriod().getStartElement().getValueAsString())
                .isEqualTo("2026-01-01");
        assertThat(numbersOf(written)).containsExactly(
                "555-0199", "+1 212 5550100", "+1 212 5550102", "ada@example.com", "+1 212 5550123 X45");

        assertThat(writeContacts("7 Sample Road", "", "\"\"")).isEmpty();
        assertThat(writeContacts("7 Sample Road", "", "\"\"")).isEmpty();
        assertThat(onlyPatient("12345").getMeta().getVersionId()).isEqualTo("3");
        assertThat(onlyPatient("12345").getAddress()).extracting(entry -> entry.getLine().getFirst().getValue())
                .containsExactly("1 Former Street", "7 Sample Road");
        assertThat(numbersOf(onlyPatient("12345")))
                .containsExactly("555-0199", "+1 212 5550100", "+1 212 5550102", "ada@example.com");

        assertThat(writeContacts("\"\"", "\"\"", "")).isEmpty();
        Patient left = onlyPatient("12345");
        assertThat(left.getMeta().getVersionId()).isEqualTo("4");
        assertThat(left.getAddress()).singleElement().extracting(Address::getUse).isEqualTo(AddressUse.OLD);
        assertThat(numbersOf(left)).containsExactly("555-0199");
    }

    private static List<MessageIssue> writeContacts(String address, String home, String work) {
        AdmissionChanges changes = AdmissionMapper.map(
                AdmissionMessages.withContacts(address, home, work), Instant.parse("2026-12-19T13:30:00Z")).changes();
        // The parser uses the real settings, and this test the ones of the others.
        return writer.write(
                changes.withMedicalRecordNumber(new AssignedIdentifier(MRN_SYSTEM, "12345")), EVERYTHING);
    }

    private static List<String> numbersOf(Patient patient) {
        return patient.getTelecom().stream().map(ContactPoint::getValue).toList();
    }

    /** The server has to give back both extensions as we wrote them, or every repeat would look like a change. */
    @Test
    void keepsRaceAndEthnicityAndRepeatsNothing() {
        Patient existing = existingPatient("race-1");
        existing.addExtension(US_CORE + "us-core-birthsex", new CodeType("F"));
        client.create().resource(existing).execute();
        String races = "2028-9^Asian^HL70005~2034-7^Chinese^CDCREC~2106-3";

        for (int i = 0; i < 2; i++) {
            assertThat(writeRaceAndEthnicity(races, "U", EVERYTHING)).isEmpty();
        }
        assertThat(writeRaceAndEthnicity("", "", EVERYTHING)).isEmpty();
        Patient written = onlyPatient("race-1");
        assertThat(written.getMeta().getVersionId()).isEqualTo("2");
        assertThat(claimsOf(written)).containsExactly(US_CORE + "us-core-patient");
        assertThat(extensionsOf(written)).containsExactly("us-core-birthsex: F",
                "us-core-race: ombCategory 2028-9, ombCategory 2106-3, detailed 2034-7, text Asian, Chinese, White",
                "us-core-ethnicity: ombCategory UNK, text unknown");

        for (int i = 0; i < 2; i++) {
            assertThat(writeRaceAndEthnicity("\"\"", "N", EVERYTHING)).isEmpty();
        }
        // An outdated message brings nothing back.
        assertThat(writeRaceAndEthnicity(races, "U", NOTHING)).isEmpty();
        written = onlyPatient("race-1");
        assertThat(written.getMeta().getVersionId()).isEqualTo("3");
        assertThat(claimsOf(written)).containsExactly(US_CORE + "us-core-patient");
        assertThat(extensionsOf(written)).containsExactly("us-core-birthsex: F",
                "us-core-ethnicity: ombCategory 2186-5, text Not Hispanic or Latino");
        assertThat(STACK.serverLog()).doesNotContain("2028-9", "2034-7", "Chinese", "2186-5", "Latino");
    }

    private static List<MessageIssue> writeRaceAndEthnicity(String race, String ethnicity, Set<AdmissionPart> parts) {
        AdmissionChanges changes = AdmissionMapper.map(AdmissionMessages.withRaceAndEthnicity(race, ethnicity),
                Instant.parse("2026-12-19T13:30:00Z")).changes();
        return writer.write(
                changes.withMedicalRecordNumber(new AssignedIdentifier(MRN_SYSTEM, "race-1")), parts);
    }

    private static List<String> extensionsOf(Patient patient) {
        return patient.getExtension().stream().map(extension ->
                extension.getUrl().replace(US_CORE, "") + ": " + (extension.hasValue()
                        ? extension.getValue().primitiveValue()
                        : extension.getExtension().stream().map(part -> part.getUrl() + " "
                                        + (part.getValue() instanceof Coding coding
                                                ? coding.getCode() : part.getValue().primitiveValue()))
                                .collect(Collectors.joining(", ")))).toList();
    }

    /** Another system may write a name without a family or a given name, which US Core does not allow. */
    @Test
    void writesAPatientWhoBreaksOnlyUsCoreWithoutTheClaim() {
        Patient existing = existingPatient("nameless-1");
        existing.addName().setUse(NameUse.MAIDEN).setText("Maiden");
        client.create().resource(existing).execute();
        AdmissionChanges changes = update("nameless-1", null, "Example", "19700517");

        assertThat(writer.write(changes, EVERYTHING)).singleElement().satisfies(issue -> {
            assertThat(issue).extracting(MessageIssue::isError, MessageIssue::code, MessageIssue::location)
                    .containsExactly(false, Code.PROFILE_NOT_MET, "PID");
            assertThat(issue.description()).doesNotContain("nameless-1", "Example", "Maiden", "1970");
        });
        assertThat(claimsOf(onlyPatient("nameless-1"))).isEmpty();
        assertThat(writer.write(changes, EVERYTHING)).isEmpty();
        assertThat(onlyPatient("nameless-1").getMeta().getVersionId()).isEqualTo("2");
    }

    /** What another system has added can break base FHIR, and its server does not check that either. */
    @Test
    void stopsAtAPatientWhoIsNotValidFhir() {
        Patient existing = existingPatient("broken-1");
        existing.addContact().setGender(AdministrativeGender.FEMALE);
        client.create().resource(existing).execute();

        assertThatExceptionOfType(InvalidResourceException.class).isThrownBy(() ->
                writer.write(admission("broken-1", "broken-v1", "Married", "19700517"), EVERYTHING))
                .withMessageNotContaining("Married");

        assertThat(onlyPatient("broken-1").getMeta().getVersionId()).isEqualTo("1");
        assertThat(find(Encounter.class, VISIT_SYSTEM, "broken-v1")).isEmpty();
    }

    @Test
    void refusesAPatientWithAnotherBirthDate() {
        client.create().resource(existingPatient("birth-1")).execute();

        assertThat(writer.write(admission("birth-1", "birth-v1", "Other", "19800101"), EVERYTHING))
                .singleElement().satisfies(issue -> {
                    assertThat(issue.code()).isEqualTo(Code.AMBIGUOUS_PATIENT);
                    assertThat(issue.location()).isEqualTo("PID-7");
                });
        assertThat(onlyPatient("birth-1").getNameFirstRep().getFamily()).isEqualTo("Existing");
        assertThat(find(Encounter.class, VISIT_SYSTEM, "birth-v1")).isEmpty();
    }

    @Test
    void refusesToChooseBetweenTwoPatients() {
        client.create().resource(existingPatient("double-1")).execute();
        client.create().resource(existingPatient("double-1")).execute();

        assertThat(writer.write(admission("double-1", "double-v1", "Example", "19700517"), EVERYTHING))
                .singleElement().extracting(MessageIssue::location).isEqualTo("PID-3");
    }

    @Test
    void refusesAVisitThatBelongsToAnotherPatient() {
        writer.write(admission("owner-1", "shared-v1", "Owner", "19700517"), EVERYTHING);

        assertThat(writer.write(admission("owner-2", "shared-v1", "Intruder", "19800101"), EVERYTHING))
                .singleElement().extracting(MessageIssue::code).isEqualTo(Code.AMBIGUOUS_VISIT);
        assertThat(find(Patient.class, MRN_SYSTEM, "owner-2")).isEmpty();

        client.create().resource(existingPatient("owner-3")).execute();
        assertThat(writer.write(admission("owner-3", "shared-v1", "Intruder", "19700517"), EVERYTHING))
                .singleElement().extracting(MessageIssue::code).isEqualTo(Code.AMBIGUOUS_VISIT);
        assertThat(onlyPatient("owner-3").getNameFirstRep().getFamily()).isEqualTo("Existing");
    }

    @Test
    void findsRecordNumbersWithSpecialCharacters() {
        String awkward = "A,1|2$3+4&5 6";
        writer.write(admission(awkward, "awkward-v1", "First", "19700517"), EVERYTHING);
        writer.write(admission(awkward, "awkward-v2", "Second", "19700517"), EVERYTHING);

        assertThat(client.search().forResource(Patient.class).where(Patient.FAMILY.matches().value("Second"))
                .cacheControl(noCache()).returnBundle(Bundle.class).execute().getEntry())
                .anySatisfy(entry -> assertThat(((Patient) entry.getResource()).getIdentifierFirstRep().getValue())
                        .isEqualTo(awkward));
        assertThat(onlyVisit("awkward-v2").getSubject().getReference())
                .isEqualTo(onlyVisit("awkward-v1").getSubject().getReference());
    }

    @Test
    void createsOnePatientWhenSeveralVisitsArriveAtOnce() throws Exception {
        List<Callable<List<MessageIssue>>> writes = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            AdmissionChanges changes = admission("crowd-1", "crowd-v" + i, "Example", "19700517");
            writes.add(() -> writer.write(changes, EVERYTHING));
        }
        try (var senders = Executors.newFixedThreadPool(writes.size())) {
            for (var result : senders.invokeAll(writes)) {
                assertThat(result.get()).isEmpty();
            }
        }

        String patient = "Patient/" + idOf(onlyPatient("crowd-1"));
        for (int i = 0; i < writes.size(); i++) {
            assertThat(onlyVisit("crowd-v" + i).getSubject().getReference()).isEqualTo(patient);
        }
    }

    @Test
    void keepsAChangeThatSomebodyMadeAfterWeReadThePatient() {
        client.create().resource(existingPatient("changed-1")).execute();

        var issues = writerInterruptedBy(() -> {
            Patient patient = onlyPatient("changed-1");
            patient.addTelecom().setSystem(ContactPointSystem.PHONE).setValue("555-0100");
            client.update().resource(patient).execute();
        }).write(admission("changed-1", "changed-v1", "Married", "19700517"), EVERYTHING);

        assertThat(issues).isEmpty();
        Patient patient = onlyPatient("changed-1");
        assertThat(patient.getNameFirstRep().getFamily()).isEqualTo("Married");
        assertThat(patient.getTelecomFirstRep().getValue()).isEqualTo("555-0100");
    }

    @Test
    void updatesAPatientThatSomebodyCreatedAfterWeLooked() {
        var issues = writerInterruptedBy(() -> client.create().resource(existingPatient("created-1")).execute())
                .write(admission("created-1", "created-v1", "Married", "19700517"), EVERYTHING);

        assertThat(issues).isEmpty();
        assertThat(onlyPatient("created-1").getNameFirstRep().getFamily()).isEqualTo("Married");
        assertThat(onlyVisit("created-v1").getSubject().getReference())
                .isEqualTo("Patient/" + idOf(onlyPatient("created-1")));
    }

    @Test
    void neverAttachesAVisitToSomebodyElseCreatedAfterWeLooked() {
        writerInterruptedBy(() -> client.create().resource(existingPatient("stranger-1")).execute())
                .write(admission("stranger-1", "stranger-v1", "Example", "19800101"), EVERYTHING);

        String owner = onlyVisit("stranger-v1").getSubject().getReferenceElement().getIdPart();
        assertThat(find(Patient.class, MRN_SYSTEM, "stranger-1"))
                .filteredOn(patient -> idOf(patient).equals(owner))
                .singleElement().satisfies(patient ->
                        assertThat(patient.getBirthDateElement().getValueAsString()).isEqualTo("1980-01-01"));
        assertThat(writer.write(admission("stranger-1", "stranger-v2", "Example", "19800101"), EVERYTHING))
                .singleElement().extracting(MessageIssue::code).isEqualTo(Code.AMBIGUOUS_PATIENT);
    }

    @Test
    void writesOnlyTheVisitIfThePatientIsOutdated() {
        client.create().resource(existingPatient("visit-only")).execute();

        assertThat(writer.write(admission("visit-only", "visit-only-v1", "Outdated", null), ONLY_THE_VISIT)).isEmpty();

        assertThat(onlyPatient("visit-only").getNameFirstRep().getFamily()).isEqualTo("Existing");
        assertThat(onlyPatient("visit-only").getMeta().getVersionId()).isEqualTo("1");
        assertThat(onlyVisit("visit-only-v1").getSubject().getReference())
                .isEqualTo("Patient/" + idOf(onlyPatient("visit-only")));
    }

    @Test
    void writesOnlyThePatientIfTheVisitIsOutdated() {
        writer.write(admission("patient-only", "patient-only-v1", "Before", "19700517"), EVERYTHING);
        Encounter ended = onlyVisit("patient-only-v1").setStatus(Encounter.EncounterStatus.FINISHED);
        client.update().resource(ended).execute();

        assertThat(writer.write(admission("patient-only", "patient-only-v1", "After", "19700517"), ONLY_THE_PATIENT))
                .isEmpty();

        assertThat(onlyPatient("patient-only").getNameFirstRep().getFamily()).isEqualTo("After");
        assertThat(onlyVisit("patient-only-v1").getStatus()).isEqualTo(Encounter.EncounterStatus.FINISHED);
    }

    /** An outdated message can still be about the wrong person. */
    @Test
    void checksWhomAnAdmissionIsAboutWhateverIsWritten() {
        client.create().resource(existingPatient("check-1")).execute();
        writer.write(admission("check-2", "check-v2", "Owner", "19700517"), EVERYTHING);

        for (Set<AdmissionPart> parts : List.of(ONLY_THE_VISIT, ONLY_THE_PATIENT, NOTHING)) {
            assertThat(writer.write(admission("check-1", "check-v1", "Other", "19800101"), parts))
                    .singleElement().extracting(MessageIssue::location).isEqualTo("PID-7");
            assertThat(writer.write(admission("check-1", "check-v2", "Existing", "19700517"), parts))
                    .singleElement().extracting(MessageIssue::location).isEqualTo("PV1-19");
        }
        assertThat(find(Encounter.class, VISIT_SYSTEM, "check-v1")).isEmpty();
        assertThat(writer.write(admission("check-1", "check-v1", "Outdated", "19700517"), NOTHING)).isEmpty();
        assertThat(onlyPatient("check-1").getMeta().getVersionId()).isEqualTo("1");
    }

    /** Somebody has removed the patient that a newer message wrote. */
    @Test
    void neverCreatesAPatientFromOutdatedData() {
        assertThatExceptionOfType(UnknownPatientException.class).isThrownBy(() ->
                writer.write(admission("removed-1", "removed-v1", "Outdated", "19700517"), ONLY_THE_VISIT));
        assertThat(writer.write(admission("removed-1", "removed-v1", "Outdated", "19700517"), NOTHING)).isEmpty();

        assertThat(find(Patient.class, MRN_SYSTEM, "removed-1")).isEmpty();
        assertThat(find(Encounter.class, VISIT_SYSTEM, "removed-v1")).isEmpty();
    }

    @Test
    void writesOnlyThePatientIfAnUpdateHasNoVisit() {
        assertThat(writer.write(update("no-visit", null, "Before", "19700517"), EVERYTHING)).isEmpty();
        assertThat(writer.write(update("no-visit", null, "After", "19700517"), EVERYTHING)).isEmpty();

        Patient patient = onlyPatient("no-visit");
        assertThat(patient.getNameFirstRep().getFamily()).isEqualTo("After");
        assertThat(client.search().forResource(Encounter.class).where(Encounter.PATIENT.hasId(idOf(patient)))
                .cacheControl(noCache()).returnBundle(Bundle.class).execute().getEntry()).isEmpty();

        assertThat(writer.write(update("no-visit", null, "Outdated", "19700517"), NOTHING)).isEmpty();
        assertThat(writer.write(update("no-visit", null, "Other", "19800101"), EVERYTHING))
                .singleElement().extracting(MessageIssue::location).isEqualTo("PID-7");
        assertThat(onlyPatient("no-visit").getMeta().getVersionId()).isEqualTo("2");
    }

    /** Another system may have ended the visit, and CareBridge then has no message that says so. */
    @Test
    void neverReopensAVisitThatSomebodyElseHasEnded() {
        writer.write(admission("ended-1", "ended-v1", "Example", "19700517"), EVERYTHING);
        client.update().resource(onlyVisit("ended-v1").setStatus(Encounter.EncounterStatus.FINISHED)).execute();

        writer.write(admission("ended-1", "ended-v1", "Example", "19700517"), EVERYTHING);

        assertThat(onlyVisit("ended-v1").getStatus()).isEqualTo(Encounter.EncounterStatus.FINISHED);
        assertThat(onlyVisit("ended-v1").getMeta().getVersionId()).isEqualTo("2");
    }

    /** A newer message has written the visit, but has not said that it ended. */
    @Test
    void writesOnlyTheEndIfTheRestIsOutdated() {
        writer.write(admission("end-only", "end-only-v1", "Before", "19700517"), EVERYTHING);

        assertThat(writer.write(discharge("end-only", "end-only-v1", "After", "202612191640"), ONLY_THE_END))
                .isEmpty();

        Encounter visit = onlyVisit("end-only-v1");
        assertThat(visit.getStatus()).isEqualTo(Encounter.EncounterStatus.FINISHED);
        assertThat(visit.getPeriod().getEndElement().getValueAsString()).isEqualTo("2026-12-19T16:40:00-05:00");
        assertThat(onlyPatient("end-only").getNameFirstRep().getFamily()).isEqualTo("Before");
    }

    /** Somebody has removed the visit that a newer message wrote. */
    @Test
    void neverCreatesAVisitFromAnEndAlone() {
        writer.write(admission("no-end", "no-end-v0", "Example", "19700517"), EVERYTHING);

        assertThatExceptionOfType(UnknownVisitException.class).isThrownBy(() ->
                writer.write(discharge("no-end", "no-end-v1", "Example", "202612191640"), ONLY_THE_END));
        assertThatExceptionOfType(UnknownVisitException.class).isThrownBy(() ->
                writer.write(admission("no-end", "no-end-v1", "Example", "19700517"),
                        Set.of(AdmissionPart.TAKES_PLACE)));

        assertThat(find(Encounter.class, VISIT_SYSTEM, "no-end-v1")).isEmpty();
        assertThat(onlyPatient("no-end").getMeta().getVersionId()).isEqualTo("1");
    }

    @Test
    void writesNothingIfTheVisitWouldEndBeforeItStarts() {
        writer.write(admission("early-1", "early-v1", "Before", "19700517"), EVERYTHING);

        assertThat(writer.write(discharge("early-1", "early-v1", "After", "202612190800"), EVERYTHING))
                .singleElement().extracting(MessageIssue::isError, MessageIssue::location)
                .containsExactly(true, "PV1-45");

        assertThat(onlyPatient("early-1").getNameFirstRep().getFamily()).isEqualTo("Before");
        assertThat(onlyVisit("early-v1").getStatus()).isEqualTo(Encounter.EncounterStatus.INPROGRESS);
    }

    /** The server and the validator accept the visit, and a repeat changes nothing. */
    @Test
    void endsAVisitOnTheDayOfTheAdmissionWithoutATime() {
        for (int i = 0; i < 2; i++) {
            assertThat(writer.write(discharge("day-1", "day-v1", "Example", "20261219"), EVERYTHING))
                    .singleElement().extracting(MessageIssue::isError, MessageIssue::location)
                    .containsExactly(false, "PV1-45");
        }

        Encounter visit = onlyVisit("day-v1");
        assertThat(visit.getStatus()).isEqualTo(Encounter.EncounterStatus.FINISHED);
        assertThat(visit.getPeriod().hasStart()).isTrue();
        assertThat(visit.getPeriod().hasEnd()).isFalse();
        assertThat(visit.getMeta().getVersionId()).isEqualTo("1");
    }

    @Test
    void reportsAServerThatCannotBeReached() {
        var nobody = writerUsing(CONTEXT.newRestfulGenericClient("http://127.0.0.1:1/fhir"));

        assertThatExceptionOfType(FhirServerException.class)
                .isThrownBy(() -> nobody.write(admission("secret-1", "v", "Example", "19700517"), EVERYTHING))
                .withMessageNotContaining("secret-1");
    }

    /** A writer for which something else happens on the server just before its first transaction. */
    private static AdmissionWriter writerInterruptedBy(Runnable interruption) {
        var interrupted = new AtomicBoolean();
        IGenericClient slowClient = CONTEXT.newRestfulGenericClient(STACK.baseUrl());
        slowClient.registerInterceptor(new IClientInterceptor() {
            @Override
            public void interceptRequest(IHttpRequest request) {
                if (FhirRequests.isWrite(request) && interrupted.compareAndSet(false, true)) {
                    interruption.run();
                }
            }

            @Override
            public void interceptResponse(IHttpResponse response) {
                // Nothing to do.
            }
        });
        return writerUsing(slowClient);
    }

    static AdmissionWriter writerUsing(IGenericClient client) {
        return new AdmissionWriter(new ResourceWriter(client, new ResourceValidator(CONTEXT)));
    }

    static AdmissionChanges admission(String recordNumber, String visitNumber, String family, String birthDate) {
        return message(MessageType.ADMISSION, recordNumber, visitNumber, family, birthDate, new Absent<>());
    }

    private static AdmissionChanges discharge(String recordNumber, String visitNumber, String family, String end) {
        return message(MessageType.DISCHARGE, recordNumber, visitNumber, family, "19700517", new Present<>(end));
    }

    /** @param visitNumber null if the update is about the patient only */
    private static AdmissionChanges update(String recordNumber, String visitNumber, String family, String birthDate) {
        return message(MessageType.PATIENT_UPDATE, recordNumber, visitNumber, family, birthDate, new Absent<>());
    }

    private static AdmissionChanges message(MessageType type, String recordNumber, String visitNumber, String family,
            String birthDate, FieldValue<String> dischargedAt) {
        return message(type, recordNumber, visitNumber, family, birthDate, dischargedAt, new Present<>("F"),
                new Present<>("E"));
    }

    /** @param family null if the message has no name */
    private static AdmissionChanges message(MessageType type, String recordNumber, String visitNumber, String family,
            String birthDate, FieldValue<String> dischargedAt, FieldValue<String> gender,
            FieldValue<String> admissionType) {
        FieldValue<String> birth = birthDate == null ? new Absent<>() : new Present<>(birthDate);
        return AdmissionMapper.map(new Admission(
                type,
                new Present<>("20261219083000"),
                new AssignedIdentifier(MRN_SYSTEM, recordNumber),
                family == null ? new Absent<>() : new Present<>(new PersonName(family, "Ada", null, null, null)),
                birth, gender, ContactDetails.NOT_MENTIONED, RaceAndEthnicity.NOT_MENTIONED,
                visitNumber == null ? null : new AssignedIdentifier(VISIT_SYSTEM, visitNumber), "I",
                admissionType, new Present<>("202612190815"), dischargedAt, new Absent<>(),
                ZoneId.of("America/New_York")),
                Instant.parse("2026-12-19T13:30:00Z")).changes();
    }

    private static Patient existingPatient(String recordNumber) {
        var patient = new Patient();
        patient.addIdentifier().setSystem(MRN_SYSTEM).setValue(recordNumber);
        patient.addName().setFamily("Existing");
        patient.getBirthDateElement().setValueAsString("1970-05-17");
        return patient;
    }

    private static Patient onlyPatient(String recordNumber) {
        List<Patient> found = find(Patient.class, MRN_SYSTEM, recordNumber);
        assertThat(found).hasSize(1);
        return found.getFirst();
    }

    private static Encounter onlyVisit(String visitNumber) {
        List<Encounter> found = find(Encounter.class, VISIT_SYSTEM, visitNumber);
        assertThat(found).hasSize(1);
        return found.getFirst();
    }

    private static <T extends Resource> List<T> find(Class<T> type, String system, String value) {
        return client.search().forResource(type).where(Patient.IDENTIFIER.exactly().systemAndCode(system, value))
                .cacheControl(noCache()).returnBundle(Bundle.class).execute().getEntry().stream()
                .map(Bundle.BundleEntryComponent::getResource).map(type::cast).toList();
    }

    private static List<String> claimsOf(Resource resource) {
        return resource.getMeta().getProfile().stream().map(PrimitiveType::getValue).toList();
    }

    private static CacheControlDirective noCache() {
        return new CacheControlDirective().setNoCache(true);
    }

    private static String idOf(Resource resource) {
        return resource.getIdElement().getIdPart();
    }
}
