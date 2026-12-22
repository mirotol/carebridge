package io.github.mirotol.carebridge.fhir;

import static io.github.mirotol.carebridge.fhir.TestValidators.BOTH;
import static io.github.mirotol.carebridge.fhir.TestValidators.CONTEXT;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.StringType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.mirotol.carebridge.hl7.AdmissionMessages;
import io.github.mirotol.carebridge.hl7.LabMessages;
import io.github.mirotol.carebridge.mapping.AdmissionMapper;
import io.github.mirotol.carebridge.mapping.MappedAdmission;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * The race and ethnicity of a patient, from the message to FHIR and message after message (ADR 30). Every patient that
 * comes out has to follow US Core, the version that we claim and the current one.
 */
class RaceAndEthnicityTest {

    private static final String US_CORE = "http://hl7.org/fhir/us/core/StructureDefinition/";
    private static final String RACE = US_CORE + "us-core-race";
    private static final String ETHNICITY = US_CORE + "us-core-ethnicity";
    private static final String CDC = "urn:oid:2.16.840.1.113883.6.238";

    private static final String NOTHING = "";
    private static final String REMOVED = "\"\"";
    private static final String WHITE = "2106-3^White^HL70005";
    private static final String ASIAN_AND_WHITE = "2028-9^Asian^HL70005~2106-3^White^HL70005";
    private static final String HISPANIC = "H^Hispanic or Latino^HL70189";
    private static final String NOT_HISPANIC = "N^Not Hispanic or Latino^HL70189";

    @Test
    void mapsTheExampleMessage() {
        var patient = new Patient();

        MappedAdmission mapped = AdmissionMapper.map(
                AdmissionMessages.read(LabMessages.fixture("adt-a01-admission.hl7")),
                Instant.parse("2026-12-19T13:31:00Z"));
        assertThat(mapped.issues()).isEmpty();
        assertThat(mapped.changes().applyTo(patient)).isEmpty();

        assertFollowsUsCore(patient);
        assertThat(race(patient)).isEqualTo("category 2028-9, category 2106-3: Asian, White");
        assertThat(ethnicity(patient)).isEqualTo("category 2186-5: Not Hispanic or Latino");
        assertThat(patient.getExtension()).extracting(Extension::getUrl).containsExactly(RACE, ETHNICITY);
        assertThat(patient.getExtensionByUrl(RACE).getExtensionFirstRep().getValue().equalsDeep(
                new Coding(CDC, "2028-9", "Asian"))).isTrue();
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {
            // HL7 table 0005, with the name of the table, without it, and by the name of the CDC's list.
            "1002-5^American Indian or Alaska Native^HL70005; category 1002-5: American Indian or Alaska Native",
            "2028-9^Asian^HL70005; category 2028-9: Asian",
            "2054-5^Black or African American^HL70005; category 2054-5: Black or African American",
            "2076-8^Native Hawaiian or Other Pacific Islander^HL70005; "
                    + "category 2076-8: Native Hawaiian or Other Pacific Islander",
            "2106-3^White^HL70005; category 2106-3: White",
            "2131-1^Other Race^HL70005; category 2131-1: Other Race",
            "2106-3; category 2106-3: White",
            "2131-1; category 2131-1: Other Race",
            "2106-3^^CDCREC; category 2106-3: White",
            // The text of the sender comes first.
            "2106-3^Caucasian^HL70005; category 2106-3: Caucasian",
            // A detail stays what it is. Its category is not added.
            "2034-7^Chinese^CDCREC; detail 2034-7: Chinese",
            "2034-7^^CDCREC; detail 2034-7: Chinese",
            "2034-7^Chinese^CDCREC^2028-9^Asian^HL70005; category 2028-9, detail 2034-7: Chinese",
            // HL7 wants the code of a government in the second place, after one of the sender's own.
            "W^White^L^2106-3^Caucasian^CDCREC; category 2106-3: White",
            "W^^L^2106-3^Caucasian^CDCREC; category 2106-3: Caucasian",
            "W^^L^2106-3^^CDCREC; category 2106-3: White",
            // Only a text.
            "^Prefers to describe it; : Prefers to describe it",
            "^^^^Second text; : Second text",
            // Several.
            "2028-9~2106-3; category 2028-9, category 2106-3: Asian, White",
            "2106-3~2028-9; category 2106-3, category 2028-9: White, Asian",
            "2106-3~2034-7^^CDCREC~2039-6^^CDCREC; category 2106-3, detail 2034-7, detail 2039-6: White, Chinese, Japanese",
            "2106-3~^Also something else; category 2106-3: White, Also something else",
            // Duplicates.
            "2106-3~2106-3; category 2106-3: White",
            "2106-3^White^HL70005~2106-3^White^CDCREC; category 2106-3: White",
            "2106-3^White~2106-3^Caucasian; category 2106-3: White, Caucasian",
            "2106-3^White^HL70005^2106-3^White^CDCREC; category 2106-3: White",
            // Five are allowed in both versions. The sixth, "other", is a detail then.
            "1002-5~2028-9~2054-5~2076-8~2131-1; category 1002-5, category 2028-9, category 2054-5, category 2076-8, "
                    + "category 2131-1: American Indian or Alaska Native, Asian, Black or African American, "
                    + "Native Hawaiian or Other Pacific Islander, Other Race",
            "2131-1~1002-5~2028-9~2054-5~2076-8~2106-3; category 1002-5, category 2028-9, category 2054-5, "
                    + "category 2076-8, category 2106-3, detail 2131-1: Other Race, American Indian or Alaska Native, "
                    + "Asian, Black or African American, Native Hawaiian or Other Pacific Islander, White",
            // Nothing, in different ways.
            "~2106-3; category 2106-3: White",
            "~~2106-3~^^^~; category 2106-3: White",
            "\"\"~2106-3; category 2106-3: White",
            "2106-3^\"\"^\"\"; category 2106-3: White",
            "' 2106-3 ^ White\t\u0007 '; category 2106-3: White"})
    void understandsARace(String field, String expected) {
        var patient = new Patient();

        assertThat(apply(patient, field, NOTHING)).isEmpty();

        assertThat(race(patient)).isEqualTo(expected);
        assertThat(ethnicity(patient)).isNull();
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {
            // HL7 table 0189, with and without the name of the table.
            "H^Hispanic or Latino^HL70189; category 2135-2: Hispanic or Latino",
            "N^Not Hispanic or Latino^HL70189; category 2186-5: Not Hispanic or Latino",
            "U^Unknown^HL70189; category UNK: Unknown",
            "H; category 2135-2: Hispanic or Latino",
            "N; category 2186-5: Not Hispanic or Latino",
            "U; category UNK: unknown",
            // The CDC's list.
            "2135-2^^CDCREC; category 2135-2: Hispanic or Latino",
            "2186-5^^CDCREC; category 2186-5: Not Hispanic or Latino",
            "2148-5^^CDCREC; detail 2148-5: Mexican",
            "H^^HL70189^2148-5^Mexican^CDCREC; category 2135-2, detail 2148-5: Mexican",
            "H^Hispanic^HL70189^2135-2^Hispanic or Latino^CDCREC; category 2135-2: Hispanic",
            "X^Local^L^2186-5^^CDCREC; category 2186-5: Local",
            // Several that agree.
            "H~H; category 2135-2: Hispanic or Latino",
            "H~2135-2^^CDCREC; category 2135-2: Hispanic or Latino",
            "2148-5^^CDCREC~2180-8^^CDCREC; detail 2148-5, detail 2180-8: Mexican, Puerto Rican",
            "H~2148-5^^CDCREC; category 2135-2, detail 2148-5: Hispanic or Latino, Mexican",
            "~\"\"~N; category 2186-5: Not Hispanic or Latino"})
    void understandsAnEthnicity(String field, String expected) {
        var patient = new Patient();

        assertThat(apply(patient, NOTHING, field)).isEmpty();

        assertThat(ethnicity(patient)).isEqualTo(expected);
        assertThat(race(patient)).isNull();
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {
            // Another list, or a code that is not in the one that the message names.
            "W^White^L; UNKNOWN_CODE PID-10; : White",
            "2106-3^White^99LOCAL; UNKNOWN_CODE PID-10; : White",
            "C^Caucasian^HL70005; UNKNOWN_CODE PID-10; : Caucasian",
            "9999-9^White^CDCREC; UNKNOWN_CODE PID-10; : White",
            // A detail is not in the table of HL7, and an ethnicity is not a race.
            "2034-7^Chinese^HL70005; UNKNOWN_CODE PID-10; : Chinese",
            "2034-7^Chinese; UNKNOWN_CODE PID-10; : Chinese",
            "2135-2^Hispanic^CDCREC; UNKNOWN_CODE PID-10; : Hispanic",
            // One warning for the field, however many of its values have the problem.
            "W^White^L~A^Asian^L; UNKNOWN_CODE PID-10; : White, Asian",
            // The others are still used.
            "W^White^L~2028-9; UNKNOWN_CODE PID-10; category 2028-9: White, Asian",
            "W^^L~2028-9; UNKNOWN_CODE PID-10; category 2028-9: Asian",
            "^^HL70005~2028-9; INVALID_VALUE PID-10; category 2028-9: Asian",
            // A part of the text, the code or the name of the list is lost.
            "2054-5^Black & African American^HL70005; INVALID_VALUE PID-10; category 2054-5: Black or African American",
            "2106&3^White^HL70005; INVALID_VALUE PID-10; : White",
            "2106-3^White^HL70005&1; INVALID_VALUE PID-10; : White",
            "^Black & White~2028-9; INVALID_VALUE PID-10; category 2028-9: Asian"})
    void warnsAboutARaceThatItCannotUse(String field, String warning, String expected) {
        var patient = new Patient();
        patient.addExtension(raceOfAnotherSystem());

        assertThat(apply(patient, field, NOTHING)).containsExactly(warning);

        assertThat(race(patient)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {
            "X^Something^HL70189; UNKNOWN_CODE PID-22; : Something",
            "h^Hispanic; UNKNOWN_CODE PID-22; : Hispanic",
            "2135-2^Hispanic^HL70189; UNKNOWN_CODE PID-22; : Hispanic",
            "2106-3^White^CDCREC; UNKNOWN_CODE PID-22; : White",
            // US Core allows only one category, and nobody says which one is right.
            "H~N; INVALID_VALUE PID-22; : Hispanic or Latino, Not Hispanic or Latino",
            "N~U; INVALID_VALUE PID-22; : Not Hispanic or Latino, unknown",
            "N^No^HL70189^2135-2^Yes^CDCREC; INVALID_VALUE PID-22; : No",
            // All details are kinds of "Hispanic or Latino".
            "N~2148-5^^CDCREC; INVALID_VALUE PID-22; : Not Hispanic or Latino, Mexican"})
    void warnsAboutAnEthnicityThatItCannotUse(String field, String warning, String expected) {
        var patient = new Patient();

        assertThat(apply(patient, NOTHING, field)).containsExactly(warning);

        assertThat(ethnicity(patient)).isEqualTo(expected);
    }

    /** A value that we do not understand is no reason to remove the one that we know. */
    @ParameterizedTest
    @CsvSource({"X, UNKNOWN_CODE", "X^^L, UNKNOWN_CODE", "X^\"\"^L, UNKNOWN_CODE", "9999-9^^CDCREC, UNKNOWN_CODE",
            "^^HL70005, INVALID_VALUE", "\"\"^^HL70005, INVALID_VALUE", "^this & that, INVALID_VALUE",
            "\"\"~X, UNKNOWN_CODE"})
    void keepsWhatIsKnownIfNothingCanBeUsed(String field, String warning) {
        var patient = new Patient();
        apply(patient, ASIAN_AND_WHITE, HISPANIC);
        Patient before = patient.copy();

        assertThat(apply(patient, field, NOTHING)).containsExactly(warning + " PID-10");
        assertThat(apply(patient, NOTHING, field)).containsExactly(warning + " PID-22");

        assertThat(patient.equalsDeep(before)).isTrue();
    }

    /**
     * Every three messages after each other, with each field empty, removed, or with one of two values. Each field has
     * to end up with the last thing that it said, whatever the other one does. What another system wrote stays.
     */
    @Test
    void keepsReplacesAndRemovesEachFieldForItself() {
        Map<String, String> races = new HashMap<>();
        races.put(NOTHING, null);
        races.put(REMOVED, null);
        races.put(WHITE, "category 2106-3: White");
        races.put(ASIAN_AND_WHITE, "category 2028-9, category 2106-3: Asian, White");
        Map<String, String> ethnicities = new HashMap<>();
        ethnicities.put(NOTHING, null);
        ethnicities.put("~", null);
        ethnicities.put(REMOVED, null);
        ethnicities.put(HISPANIC, "category 2135-2: Hispanic or Latino");
        ethnicities.put(NOT_HISPANIC, "category 2186-5: Not Hispanic or Latino");
        List<String[]> messages = races.keySet().stream().flatMap(race ->
                ethnicities.keySet().stream().map(ethnicity -> new String[] {race, ethnicity})).toList();

        // Reading a message takes most of the time, and there are 8,000 sequences of these 20.
        Map<String[], MappedAdmission> mapped = messages.stream()
                .collect(Collectors.toMap(message -> message, message -> map(message[0], message[1])));

        var results = new HashMap<String, Patient>();
        for (String[] first : messages) {
            for (String[] second : messages) {
                for (String[] third : messages) {
                    var patient = new Patient();
                    patient.addExtension("http://example.org/first", new BooleanType(true));
                    String race = null;
                    String ethnicity = null;
                    for (String[] message : List.of(first, second, third)) {
                        mapped.get(message).changes().applyTo(patient);
                        race = message[0].isEmpty() ? race : races.get(message[0]);
                        ethnicity = message[1].isEmpty() || message[1].equals("~")
                                ? ethnicity : ethnicities.get(message[1]);
                    }
                    assertThat(race(patient)).isEqualTo(race);
                    assertThat(ethnicity(patient)).isEqualTo(ethnicity);
                    assertThat(patient.hasExtension("http://example.org/first")).isTrue();
                    results.put(encoded(patient), patient);
                }
            }
        }
        results.values().forEach(RaceAndEthnicityTest::assertFollowsUsCore);
        assertThat(results).hasSizeGreaterThan(8);
    }

    /** There can be only one of each, so the message speaks about the whole of it, like about the gender. */
    @Test
    void replacesAndRemovesWhatAnotherSystemWroteAndNothingElse() {
        var patient = new Patient();
        patient.addExtension("http://example.org/before", new StringType("White"));
        patient.addExtension(raceOfAnotherSystem());
        patient.addExtension(US_CORE + "us-core-birthsex", new CodeType("F"));

        apply(patient, NOTHING, HISPANIC);
        assertThat(race(patient)).isEqualTo("category 2028-9, detail 2034-7: Chinese");

        apply(patient, WHITE, NOTHING);
        assertThat(race(patient)).isEqualTo("category 2106-3: White");
        assertThat(patient.getExtension()).extracting(Extension::getUrl).containsExactly(
                "http://example.org/before", RACE, US_CORE + "us-core-birthsex", ETHNICITY);

        apply(patient, REMOVED, REMOVED);
        assertThat(patient.getExtension()).extracting(Extension::getUrl)
                .containsExactly("http://example.org/before", US_CORE + "us-core-birthsex");
    }

    /** What another system writes can lack anything, or be there twice. */
    @Test
    void copesWithIncompleteExtensionsOfAnotherSystem() {
        for (String said : List.of(NOTHING, REMOVED, WHITE)) {
            var patient = new Patient();
            patient.addExtension();
            patient.addExtension().setValue(new StringType("no address"));
            patient.addExtension().setUrl(RACE);
            patient.addExtension().setUrl(RACE).setValue(new StringType("not the right form"));
            patient.addExtension().setUrl(RACE).addExtension();
            patient.addExtension().setUrl(RACE).addExtension("ombCategory", null);
            patient.addExtension().setUrl(RACE).addExtension("ombCategory", new Coding());
            patient.addExtension().setUrl(ETHNICITY).addExtension("text", new StringType());
            Patient before = patient.copy();

            map(said, NOTHING).changes().applyTo(patient);

            long left = patient.getExtension().stream().filter(known -> RACE.equals(known.getUrl())).count();
            assertThat(left).isEqualTo(said.equals(NOTHING) ? 5 : said.equals(REMOVED) ? 0 : 1);
            assertThat(patient.getExtension()).hasSize((int) left + 3);
            assertThat(patient.getExtension().getLast().equalsDeep(before.getExtension().getLast())).isTrue();
        }
    }

    /** It must not stop the message. Only the claim is lost, until a message says it right. */
    @Test
    void takesBackTheClaimForAWrongExtensionOfAnotherSystem() {
        var patient = new Patient();
        apply(patient, NOTHING, NOTHING);
        patient.addExtension().setUrl(RACE).addExtension("ombCategory", new Coding(CDC, "9999-9", "Zqx"));

        for (ResourceValidator validator : BOTH) {
            assertThat(validator.validate(patient)).hasValueSatisfying(places ->
                    assertThat(places).contains("Patient.extension[0]").doesNotContain("9999-9", "Zqx"));
        }

        apply(patient, WHITE, NOTHING);
        assertThat(race(patient)).isEqualTo("category 2106-3: White");
    }

    /** There is no placeholder and no warning, because US Core does not demand them. */
    @ParameterizedTest
    @ValueSource(strings = {NOTHING, REMOVED, "~", "^^", "~^^~\"\"^\"\""})
    void leavesOutWhatIsMissing(String field) {
        var patient = new Patient();

        assertThat(apply(patient, field, field)).isEmpty();

        assertThat(patient.hasExtension()).isFalse();
    }

    private static Extension raceOfAnotherSystem() {
        var race = new Extension(RACE);
        race.addExtension("text", new StringType("Chinese"));
        race.addExtension("ombCategory", new Coding(CDC, "2028-9", null));
        race.addExtension("detailed", new Coding(CDC, "2034-7", null));
        return race;
    }

    /**
     * Applies an update with these fields, and returns its warnings. The result must follow US Core, and the same
     * update must not change it again.
     */
    private static List<String> apply(Patient patient, String race, String ethnicity) {
        MappedAdmission mapped = map(race, ethnicity);
        assertThat(mapped.changes().applyTo(patient)).isEmpty();
        assertFollowsUsCore(patient);
        Patient repeated = CONTEXT.newJsonParser().parseResource(Patient.class, encoded(patient));
        map(race, ethnicity).changes().applyTo(repeated);
        assertThat(repeated.equalsDeep(patient)).isTrue();

        var warnings = new ArrayList<String>();
        for (MessageIssue issue : mapped.issues()) {
            assertThat(issue.isError()).isFalse();
            assertThat(issue.description()).doesNotContainPattern("\\d")
                    .doesNotContainIgnoringCase("white", "asian", "black", "hispanic", "latino", "mexican", "chinese",
                            "caucasian", "something", "local");
            warnings.add(issue.code() + " " + issue.location());
        }
        return warnings;
    }

    private static MappedAdmission map(String race, String ethnicity) {
        return AdmissionMapper.map(
                AdmissionMessages.withRaceAndEthnicity(race, ethnicity), Instant.parse("2026-12-19T13:31:00Z"));
    }

    private static void assertFollowsUsCore(Patient patient) {
        for (ResourceValidator validator : BOTH) {
            assertThat(validator.validate(patient.copy())).as(encoded(patient)).isEmpty();
        }
    }

    private static String encoded(Patient patient) {
        return CONTEXT.newJsonParser().encodeResourceToString(patient);
    }

    private static String race(Patient patient) {
        return shown(patient, RACE);
    }

    private static String ethnicity(Patient patient) {
        return shown(patient, ETHNICITY);
    }

    /** The codes and the text, such as "category 2106-3: White", or null if there is no such extension. */
    private static String shown(Patient patient, String url) {
        List<Extension> found = patient.getExtension().stream().filter(known -> url.equals(known.getUrl())).toList();
        if (found.isEmpty()) {
            return null;
        }
        assertThat(found).hasSize(1);
        Stream<String> categories = found.getFirst().getExtensionsByUrl("ombCategory").stream()
                .map(part -> "category " + ((Coding) part.getValue()).getCode());
        Stream<String> details = found.getFirst().getExtensionsByUrl("detailed").stream()
                .map(part -> "detail " + ((Coding) part.getValue()).getCode());
        return Stream.concat(categories, details).collect(Collectors.joining(", "))
                + ": " + found.getFirst().getExtensionString("text");
    }
}
