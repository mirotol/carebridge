package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.hl7.fhir.r4.model.Address;
import org.hl7.fhir.r4.model.Address.AddressUse;
import org.hl7.fhir.r4.model.ContactPoint;
import org.hl7.fhir.r4.model.ContactPoint.ContactPointSystem;
import org.hl7.fhir.r4.model.ContactPoint.ContactPointUse;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.StringType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import ca.uhn.fhir.context.FhirContext;
import io.github.mirotol.carebridge.hl7.AdmissionMessages;
import io.github.mirotol.carebridge.hl7.LabMessages;
import io.github.mirotol.carebridge.mapping.AdmissionMapper;
import io.github.mirotol.carebridge.mapping.MappedAdmission;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * The address, phone numbers and email addresses of a patient, from the message to FHIR and message after message
 * (ADR 29). Every patient that comes out has to follow US Core, the version that we claim and the current one.
 */
class ContactDetailsTest {

    private static final FhirContext CONTEXT = FhirContext.forR4();
    private static final List<ResourceValidator> VALIDATORS = List.of(new ResourceValidator(CONTEXT),
            new ResourceValidator(CONTEXT, "us-core/hl7.fhir.us.core-9.0.0.tgz"));
    private static final String SOURCE_FIELD = "https://carebridge.example/fhir/StructureDefinition/hl7-v2-field";

    private static final String NOTHING = "";
    private static final String REMOVED = "\"\"";

    private static final String HOME_ADDRESS = "12 Example Street^Apt 4^Exampletown^NY^99999^USA^H";
    private static final String NEW_ADDRESS = "7 Sample Road^^Exampletown^NY^99999^USA^H"
            + "~PO Box 9^^Exampletown^NY^99999^USA^M";
    private static final String PHONE = "^PRN^PH^^1^212^5550100";
    private static final String MOBILE_AND_EMAIL = "^PRN^CP^^1^212^5550102~^NET^Internet^ada@example.com";
    private static final String WORK_PHONE = "^WPN^PH^^1^212^5550123^45";
    private static final String WORK_MOBILE = "^WPN^CP^^1^212^5550102~^WPN^FX^^1^212^5550124";

    @Test
    void mapsTheExampleMessage() {
        var patient = new Patient();

        MappedAdmission mapped = AdmissionMapper.map(
                AdmissionMessages.read(LabMessages.fixture("adt-a01-admission.hl7")),
                Instant.parse("2026-12-19T13:31:00Z"));
        assertThat(mapped.issues()).isEmpty();
        assertThat(mapped.changes().applyTo(patient)).isEmpty();

        assertFollowsUsCore(patient);
        assertThat(addresses(patient))
                .containsExactly("PID-11 home: 12 Example Street, Apt 4, Exampletown NY 99999, USA");
        assertThat(contacts(patient)).containsExactly(
                "PID-13 phone home: +1 212 5550100",
                "PID-13 phone mobile: +1 212 5550102",
                "PID-13 email home: ada.example@example.com",
                "PID-14 phone work: +1 212 5550123 X45");
    }

    /**
     * Every two messages after each other, with each field empty, removed, or with one of two values. Each field has to
     * end up with the last thing that it said, whatever the other two do. What another system wrote stays.
     */
    @Test
    void keepsReplacesAndRemovesEachFieldForItself() {
        List<String[]> messages = new ArrayList<>();
        for (String address : List.of(NOTHING, REMOVED, HOME_ADDRESS, NEW_ADDRESS)) {
            for (String home : List.of(NOTHING, REMOVED, PHONE, MOBILE_AND_EMAIL)) {
                for (String work : List.of(NOTHING, REMOVED, WORK_PHONE, WORK_MOBILE)) {
                    messages.add(new String[] {address, home, work});
                }
            }
        }
        var results = new HashMap<String, Patient>();
        for (String[] first : messages) {
            for (String[] second : messages) {
                Patient patient = knownToAnotherSystem();
                apply(patient, first);
                apply(patient, second);

                String[] last = new String[3];
                for (int field = 0; field < 3; field++) {
                    last[field] = second[field].equals(NOTHING) ? first[field] : second[field];
                }
                String messagesSent = List.of(first) + ", " + List.of(second);
                assertThat(addresses(patient)).as(messagesSent).containsExactlyInAnyOrderElementsOf(
                        Stream.concat(Stream.of("- old: 1 Former Street"), said(last[0])).toList());
                assertThat(contacts(patient)).as(messagesSent).containsExactlyInAnyOrderElementsOf(
                        Stream.of(Stream.of("- phone mobile: +1 212 5550102"), said(last[1]), said(last[2]))
                                .flatMap(entries -> entries).toList());

                Patient repeated = sentAndReadBack(patient);
                apply(repeated, second);
                assertThat(repeated.equalsDeep(patient)).as(messagesSent).isTrue();
                results.put(encoded(patient), patient);
            }
        }
        results.values().forEach(ContactDetailsTest::assertFollowsUsCore);
    }

    /** What the values above mean. Not the mobile number, because the other system has the same one already. */
    private static Stream<String> said(String field) {
        return Map.of(
                NOTHING, Stream.<String>of(),
                REMOVED, Stream.<String>of(),
                HOME_ADDRESS, Stream.of("PID-11 home: 12 Example Street, Apt 4, Exampletown NY 99999, USA"),
                NEW_ADDRESS, Stream.of("PID-11 home: 7 Sample Road, Exampletown NY 99999, USA",
                        "PID-11 (postal): PO Box 9, Exampletown NY 99999, USA"),
                PHONE, Stream.of("PID-13 phone home: +1 212 5550100"),
                MOBILE_AND_EMAIL, Stream.of("PID-13 email home: ada@example.com"),
                WORK_PHONE, Stream.of("PID-14 phone work: +1 212 5550123 X45"),
                WORK_MOBILE, Stream.of("PID-14 fax work: +1 212 5550124")).get(field);
    }

    @Test
    void keepsTheMobileNumberOfOneFieldIfTheOtherIsRemoved() {
        var patient = new Patient();
        apply(patient, NOTHING, MOBILE_AND_EMAIL, WORK_MOBILE);
        assertThat(contacts(patient)).containsExactly(
                "PID-13 phone mobile: +1 212 5550102", "PID-13 email home: ada@example.com",
                "PID-14 phone mobile: +1 212 5550102", "PID-14 fax work: +1 212 5550124");

        apply(patient, NOTHING, REMOVED, NOTHING);
        assertThat(contacts(patient)).containsExactly(
                "PID-14 phone mobile: +1 212 5550102", "PID-14 fax work: +1 212 5550124");

        apply(patient, NOTHING, MOBILE_AND_EMAIL, REMOVED);
        assertThat(contacts(patient)).containsExactly(
                "PID-13 phone mobile: +1 212 5550102", "PID-13 email home: ada@example.com");
    }

    /** The first of several is the primary one, so a new order is news. The entries of the others do not move. */
    @Test
    void keepsTheOrderOfTheMessageInThePlaceWhereItWas() {
        var patient = new Patient();
        apply(patient, NOTHING, "5550100~5550101", WORK_PHONE);
        patient.addTelecom().setSystem(ContactPointSystem.PHONE).setValue("5550199");

        apply(patient, NOTHING, "5550101~5550100", NOTHING);

        assertThat(contacts(patient)).containsExactly("PID-13 phone home: 5550101", "PID-13 phone home: 5550100",
                "PID-14 phone work: +1 212 5550123 X45", "- phone: 5550199");
    }

    @Test
    void doesNotRepeatWhatAnotherSystemSaysAlready() {
        var patient = new Patient();
        apply(patient, HOME_ADDRESS, PHONE, WORK_PHONE);
        // As a system leaves it that does not keep extensions which it does not know.
        patient.getAddress().forEach(address -> address.setExtension(null));
        patient.getTelecom().forEach(contact -> contact.setExtension(null));
        Patient before = patient.copy();

        apply(patient, HOME_ADDRESS, PHONE, WORK_PHONE);
        assertThat(patient.equalsDeep(before)).isTrue();

        // Nothing says any more that these came from the message, so it cannot take them back.
        apply(patient, REMOVED, REMOVED, REMOVED);
        assertThat(patient.equalsDeep(before)).isTrue();
    }

    @Test
    void changesNothingIfAnotherSystemSaysTheSameLater() {
        var patient = new Patient();
        apply(patient, NOTHING, PHONE, NOTHING);
        ContactPoint same = patient.getTelecomFirstRep().copy();
        same.setExtension(null);
        patient.addTelecom(same);
        Patient before = patient.copy();

        apply(patient, NOTHING, PHONE, NOTHING);
        assertThat(patient.equalsDeep(before)).isTrue();

        apply(patient, NOTHING, REMOVED, NOTHING);
        assertThat(contacts(patient)).containsExactly("- phone home: +1 212 5550100");
    }

    /** US Core wants the two-letter code of a US state, but allows any other text if none of them fits. */
    @ParameterizedTest
    @ValueSource(strings = {"ON", "Bavaria", "New York", "ny"})
    void keepsAStateAsSentAndTheClaimOfUsCore(String state) {
        var patient = new Patient();
        patient.addAddress().setCity("Sampletown").setState(state);

        assertThat(apply(patient, "12 Example Street^^Exampletown^" + state, PHONE, NOTHING)).isEmpty();

        assertThat(patient.getAddress()).extracting(Address::getState).containsExactly(state, state);
    }

    /** What another system writes can lack anything, and it can use extensions of its own. */
    @Test
    void copesWithIncompleteEntriesOfAnotherSystem() {
        var patient = new Patient();
        patient.addTelecom().setValue("5550199");
        patient.addTelecom().addExtension(SOURCE_FIELD, null);
        patient.addTelecom().setUse(ContactPointUse.HOME)
                .addExtension("http://example.org/ours", new StringType("PID-13"));
        patient.addAddress().addExtension().setValue(new StringType("PID-11"));
        Patient before = patient.copy();

        for (String said : List.of(REMOVED, NOTHING)) {
            AdmissionMapper.map(AdmissionMessages.withContacts(said, said, said), Instant.now())
                    .changes().applyTo(patient);
            assertThat(patient.getTelecom()).hasSize(3);
            assertThat(patient.getAddress()).hasSize(1);
            assertThat(patient.getTelecomFirstRep().equalsDeep(before.getTelecomFirstRep())).isTrue();
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {
            // One text, an unformatted number, and pieces. The pieces come first, then the unformatted number.
            "(212)555-0100; phone home: (212)555-0100",
            "^^^^^^^^^^^1-212-555-0100; phone home: 1-212-555-0100",
            "(212)555-0199^^^^^^^^^^^212 555 0100; phone home: 212 555 0100",
            "(212)555-0199^PRN^PH^^1^212^5550100^^^^^212 555 0199; phone home: +1 212 5550100",
            "^^^^^^555-0100; phone home: 555-0100",
            "^^^^^212^5550100; phone home: 212 5550100",
            "^^^^+1^212^5550100; phone home: +1 212 5550100",
            "^^^^1^^5550100; phone home: +1 5550100",
            "^^^^^212^5550100^45; phone home: 212 5550100 X45",
            "(212)555-0100^^^^^^^45; phone home: (212)555-0100 X45",
            "(212)555-0100X45^^^^^^^45; phone home: (212)555-0100X45",
            "(212)555-0100 ext. 45^^^^^^^45; phone home: (212)555-0100 ext. 45",
            "^^^^^^5550100^^Not after 5PM; phone home: 5550100",
            // What the use says.
            "5550100^PRN; phone home: 5550100",
            "5550100^WPN; phone work: 5550100",
            "5550100^ORN; phone: 5550100",
            "5550100^VHN; phone: 5550100",
            "5550100^ASN; phone: 5550100",
            "5550100^EMR; phone: 5550100",
            "5550100^BPN; pager home: 5550100",
            // What the equipment says.
            "5550100^PRN^PH; phone home: 5550100",
            "5550100^PRN^CP; phone mobile: 5550100",
            "5550100^WPN^CP; phone mobile: 5550100",
            "5550100^^FX; fax home: 5550100",
            "5550100^^BP; pager home: 5550100",
            "5550100^^MD; other home: 5550100",
            "5550100^^TDD; other home: 5550100",
            "5550100^^TTY; other home: 5550100",
            "5550100^NET^PH; phone home: 5550100",
            // An email address.
            "^NET^Internet^ada@example.com; email home: ada@example.com",
            "^NET^X.400^c=us\\S\\s=example; email home: c=us^s=example",
            "^^^ada@example.com; email home: ada@example.com",
            "^WPN^Internet^ada@example.com; email work: ada@example.com",
            "^ORN^Internet^ada@example.com; email: ada@example.com",
            "5550100^PRN^PH^ada@example.com; phone home: 5550100 | email home: ada@example.com",
            "5550100^PRN^CP^ada@example.com; phone mobile: 5550100 | email home: ada@example.com",
            // Nothing, in different ways.
            "~5550100; phone home: 5550100",
            "~~5550100~^^^~; phone home: 5550100",
            "\"\"~5550100; phone home: 5550100",
            "5550100~5550100; phone home: 5550100",
            "\"\"^PRN^PH^\"\"^\"\"^212^5550100; phone home: 212 5550100",
            "' 555\t\u00070100 '; phone home: 555 0100"})
    void understandsEveryFormOfAPhoneNumber(String field, String expected) {
        var patient = new Patient();

        assertThat(apply(patient, NOTHING, field, NOTHING)).isEmpty();

        assertThat(contacts(patient)).containsExactly(Stream.of(expected.split(" \\| "))
                .map(contact -> "PID-13 " + contact).toArray(String[]::new));
    }

    /** The same value in the other field differs only if it does not say itself what it is for. */
    @ParameterizedTest
    @CsvSource({
            "5550100,                      phone work: 5550100",
            "5550100^PRN,                  phone home: 5550100",
            "5550100^^XX,                  phone work: 5550100",
            "^NET^Internet^ada@example.org, email work: ada@example.org"})
    void takesWhatIsNotSaidFromTheField(String field, String expected) {
        var patient = new Patient();

        apply(patient, NOTHING, NOTHING, field);

        assertThat(contacts(patient)).containsExactly("PID-14 " + expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {
            "5550100^HOME^PH; UNKNOWN_CODE PID-13; phone home: 5550100",
            "5550100^WPN^SAT; UNKNOWN_CODE PID-13; phone work: 5550100",
            // One warning for the field, however many of its values have the problem.
            "5550100^X^Y~5550101^Z; UNKNOWN_CODE PID-13; phone home: 5550100 | phone home: 5550101",
            // The code is not the one in the table, but the fourth component is always for an email address.
            "^NET^INTERNET^ada@example.com; UNKNOWN_CODE PID-13; email home: ada@example.com",
            "ada@example.com^NET^Internet~5550100; INVALID_VALUE PID-13; phone home: 5550100",
            "5550199^NET^Internet^ada@example.com; INVALID_VALUE PID-13; email home: ada@example.com",
            "^PRN^PH~5550100; INVALID_VALUE PID-13; phone home: 5550100",
            "5550100~5550&101; INVALID_VALUE PID-13; phone home: 5550100"})
    void warnsAboutWhatItCannotUse(String field, String warning, String expected) {
        var patient = new Patient();

        assertThat(apply(patient, NOTHING, field, NOTHING)).containsExactly(warning);

        assertThat(contacts(patient)).containsExactly(Stream.of(expected.split(" \\| "))
                .map(contact -> "PID-13 " + contact).toArray(String[]::new));
    }

    /** A value that we do not understand is no reason to remove the one that we know. */
    @ParameterizedTest
    @ValueSource(strings = {
            "^PRN^PH",
            "^^^^^^^45",
            "^^^^1^212",
            "^^^^^^^^Do not use after 5PM",
            "ada@example.com^NET^Internet",
            "ada@example.com^NET",
            "^^^ada&b@example.com",
            "\"\"~^PRN^PH"})
    void keepsTheKnownNumbersIfNoneOfTheNewOnesCanBeUsed(String field) {
        var patient = new Patient();
        apply(patient, NOTHING, PHONE, WORK_PHONE);
        Patient before = patient.copy();

        assertThat(apply(patient, NOTHING, field, NOTHING)).containsExactly("INVALID_VALUE PID-13");
        assertThat(apply(patient, NOTHING, NOTHING, field)).containsExactly("INVALID_VALUE PID-14");

        assertThat(patient.equalsDeep(before)).isTrue();
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {
            "^^^^^USA; : USA",
            "^^^^99999; : 99999",
            "12 Example Street; : 12 Example Street",
            "12 Example Street&Example Street&12^^Exampletown; : 12 Example Street, Exampletown",
            "12 example street&EXAMPLE STREET&12; : 12 example street",
            "Building 12&Example Street&2; : Building 12, Example Street, 2",
            "&Example Street&12^Apt 4; : Example Street, 12, Apt 4",
            "Smith &amp Sons; : Smith, amp Sons",
            "\"\"^\"\"^Exampletown; : Exampletown",
            "~1 A Street~^^^~; : 1 A Street",
            "1 A Street^^^^^^H~1 A Street^^^^^^H; home: 1 A Street",
            "1 A Street^^^^^^B; work: 1 A Street",
            "1 A Street^^^^^^O; work: 1 A Street",
            "1 A Street^^^^^^C; temp: 1 A Street",
            "1 A Street^^^^^^BA; old: 1 A Street",
            "1 A Street^^^^^^M; (postal): 1 A Street",
            "1 A Street^^^^^^L; : 1 A Street",
            "1 A Street^^^^^^P; : 1 A Street",
            "1 A Street^^^^^^H^^^^^^20260101^20261231; home: 1 A Street from 2026-01-01 until 2026-12-31",
            "1 A Street^^^^^^H^^^^^^202601010830&D; home: 1 A Street from 2026-01-01",
            "1 A Street^^^^^^H^^^^^^2026^2026; home: 1 A Street from 2026 until 2026",
            // Not where the patient is now.
            "1 A Street^^^^^^H~2 Birth Street^^^^^^N~3 C^^^^^^BDL~4 D^^^^^^BR~^^^^^FIN^F~5 E^^^^^^RH; "
                    + "home: 1 A Street"})
    void understandsAnAddress(String field, String expected) {
        var patient = new Patient();

        assertThat(apply(patient, field, NOTHING, NOTHING)).isEmpty();

        assertThat(addresses(patient)).containsExactly("PID-11" + (expected.startsWith(":") ? "" : " ") + expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {
            "1 A Street^^^^^^X; UNKNOWN_CODE PID-11; : 1 A Street",
            "1 A Street^^^^^^H^^^^^^soon; INVALID_VALUE PID-11; home: 1 A Street",
            "1 A Street^^^^^^H^^^^^^20261231^20260101; INVALID_VALUE PID-11; home: 1 A Street",
            "1 A Street^^^^^^H^^^^^^2026^202605; INVALID_VALUE PID-11; home: 1 A Street",
            "1 A Street^^^^^^H~^^^^^^H; INVALID_VALUE PID-11; home: 1 A Street",
            "1 A Street^^^^^^H~2 B Street^Floor 2 &3^^^^^H; INVALID_VALUE PID-11; home: 1 A Street"})
    void warnsAboutAnAddressThatItCannotUse(String field, String warning, String expected) {
        var patient = new Patient();

        assertThat(apply(patient, field, NOTHING, NOTHING)).containsExactly(warning);

        assertThat(addresses(patient)).containsExactly("PID-11" + (expected.startsWith(":") ? "" : " ") + expected);
    }

    @ParameterizedTest
    @CsvSource({"^^^^^^H, INVALID_VALUE PID-11", "2 Birth Street^^^^^^N, ''", "^^^, ''"})
    void keepsTheKnownAddressIfNoNewOneCanBeUsed(String field, String warning) {
        var patient = new Patient();
        apply(patient, HOME_ADDRESS, NOTHING, NOTHING);
        Patient before = patient.copy();

        assertThat(apply(patient, field, NOTHING, NOTHING))
                .isEqualTo(warning.isEmpty() ? List.of() : List.of(warning));

        assertThat(patient.equalsDeep(before)).isTrue();
    }

    /** There is no placeholder and no warning, because US Core does not demand them. */
    @Test
    void leavesOutWhatIsMissing() {
        var patient = new Patient();

        assertThat(apply(patient, NOTHING, NOTHING, NOTHING)).isEmpty();

        assertThat(patient.hasAddress()).isFalse();
        assertThat(patient.hasTelecom()).isFalse();
    }

    private static Patient knownToAnotherSystem() {
        var patient = new Patient();
        patient.addAddress().setUse(AddressUse.OLD).addLine("1 Former Street");
        patient.addTelecom()
                .setSystem(ContactPointSystem.PHONE).setUse(ContactPointUse.MOBILE).setValue("+1 212 5550102");
        return patient;
    }

    /**
     * Applies an update with these fields, and returns its warnings. The result must follow US Core, and the same
     * update must not change it again.
     */
    private static List<String> apply(Patient patient, String address, String home, String work) {
        List<String> warnings = apply(patient, new String[] {address, home, work});
        assertFollowsUsCore(patient);
        Patient repeated = sentAndReadBack(patient);
        apply(repeated, new String[] {address, home, work});
        assertThat(repeated.equalsDeep(patient)).isTrue();
        return warnings;
    }

    private static List<String> apply(Patient patient, String[] fields) {
        MappedAdmission mapped = AdmissionMapper.map(
                AdmissionMessages.withContacts(fields[0], fields[1], fields[2]), Instant.parse("2026-12-19T13:31:00Z"));
        assertThat(mapped.changes().applyTo(patient)).isEmpty();
        for (MessageIssue issue : mapped.issues()) {
            assertThat(issue.isError()).isFalse();
            assertThat(issue.description()).doesNotContain("555", "@", "Street", "Example", "212", "NET", "XX");
        }
        return mapped.issues().stream().map(issue -> issue.code() + " " + issue.location()).toList();
    }

    private static void assertFollowsUsCore(Patient patient) {
        for (ResourceValidator validator : VALIDATORS) {
            assertThat(validator.validate(patient.copy())).as(encoded(patient)).isEmpty();
        }
    }

    private static Patient sentAndReadBack(Patient patient) {
        return CONTEXT.newJsonParser().parseResource(Patient.class, encoded(patient));
    }

    private static String encoded(Patient patient) {
        return CONTEXT.newJsonParser().encodeResourceToString(patient);
    }

    /** The field that each address came from, its use and type, and what is in it. */
    private static List<String> addresses(Patient patient) {
        List<PatientAddress> shown = PatientContactMapper.addresses(patient);
        var texts = new ArrayList<String>();
        for (int i = 0; i < shown.size(); i++) {
            PatientAddress address = shown.get(i);
            Address original = patient.getAddress().get(i);
            texts.add(source(original.getExtensionByUrl(SOURCE_FIELD))
                    + (address.use() == null ? "" : " " + address.use())
                    + (address.type() == null ? "" : " (" + address.type() + ")")
                    + ": " + String.join(", ", address.lines())
                    + (address.from() == null ? "" : " from " + address.from())
                    + (address.until() == null ? "" : " until " + address.until()));
        }
        return texts;
    }

    private static List<String> contacts(Patient patient) {
        return patient.getTelecom().stream().map((ContactPoint contact) ->
                source(contact.getExtensionByUrl(SOURCE_FIELD))
                        + (contact.hasSystem() ? " " + contact.getSystem().toCode() : "")
                        + (contact.hasUse() ? " " + contact.getUse().toCode() : "")
                        + ": " + contact.getValue()).toList();
    }

    private static String source(Extension extension) {
        return extension == null ? "-" : extension.getValue().primitiveValue();
    }
}
