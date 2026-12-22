package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Observation.ObservationStatus;
import org.hl7.fhir.r4.model.PrimitiveType;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import ca.uhn.fhir.context.FhirContext;
import io.github.mirotol.carebridge.hl7.LabMessages;
import io.github.mirotol.carebridge.hl7.LabResults;
import io.github.mirotol.carebridge.mapping.LabResultsMapper;
import io.github.mirotol.carebridge.mapping.MappedLabResults;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/** Whether the validator agrees with the mapping of lab results, and what the validator does not check. */
class LabResultsValidationTest {

    private static final FhirContext CONTEXT = FhirContext.forR4();
    private static final ResourceValidator VALIDATOR = new ResourceValidator(CONTEXT);
    private static final ResourceValidator NEWER_US_CORE =
            new ResourceValidator(CONTEXT, "us-core/hl7.fhir.us.core-9.0.0.tgz");
    private static final UcumUnits UNITS = new UcumUnits();

    private static final String OBR = "OBR|1||L1^LAB1|24326-1^Electrolytes^LN|||202612190905|202612190910"
            + "||||||||||||||20261219104000.1234||CH|F";

    @ParameterizedTest
    @ValueSource(strings = {
            "oru-r01-electrolytes.hl7", "oru-r01-electrolytes-correction.hl7", "oru-r01-other-value-types.hl7"})
    void acceptsTheExampleMessages(String fixture) {
        LabResults results = LabMessages.read(LabMessages.fixture(fixture));

        assertThat(LabResultsMapper.map(results, UNITS::isValid).issues()).isEmpty();
        // The version that we claim, and the current one.
        for (ResourceValidator validator : List.of(VALIDATOR, NEWER_US_CORE)) {
            assertThat(resourcesOf(results)).hasSizeGreaterThan(1).allSatisfy(resource -> {
                assertThat(validator.validate(resource)).isEmpty();
                assertThat(resource.getMeta().getProfile()).singleElement().extracting(PrimitiveType::getValue)
                        .isEqualTo(UsCoreProfile.ofType(resource).url());
            });
        }
    }

    /**
     * US Core demands a value or a reason why there is none, and CareBridge writes no reasons. Such results are written
     * without the claim.
     */
    @Test
    void doesNotClaimUsCoreForAResultWithoutAValue() {
        List<Resource> resources = resourcesOf(LabMessages.readOrder(OBR,
                observation(1, "NM|NA^Na^L||5.10|mmol/L^^UCUM|3.5-5.1||||F"),
                observation(2, "|NA^Na^L|||||A|||F"),
                observation(3, "|NA^Na^L||||||||I"),
                observation(4, "|NA^Na^L||||||||X")));

        assertThat(resources).extracting(resource -> VALIDATOR.validate(resource).orElse("follows"))
                .containsExactly("follows", "follows", "Observation", "Observation", "Observation");
    }

    @Test
    void doesNotClaimUsCoreForAReportWithoutATime() {
        List<Resource> resources = resourcesOf(LabMessages.readOrder(
                OBR.replace("20261219104000.1234", ""), observation(1, "NM|NA^Na^L||5.10||||||F")));

        assertThat(VALIDATOR.validate(resources.getFirst())).contains("DiagnosticReport");
        assertThat(resources.getFirst().getMeta().hasProfile()).isFalse();
    }

    @Test
    void acceptsEveryKindOfValue() {
        assertValid(LabMessages.readOrder(OBR,
                observation(1, "NM|NA^Na^L||5.10|mmol/L^^UCUM|3.5-5.1||||F"),
                observation(2, "NM|NA^Na^L||5.10|MMOL/L^^UCUM|||||F"),
                observation(3, "SN|NA^Na^L||>=^100|mg/dL|||||F"),
                observation(4, "SN|NA^Na^L||^1^:^160||||||F"),
                observation(5, "SN|NA^Na^L||^10^-^20|mg/dL^^UCUM|||||F"),
                observation(6, "SN|NA^Na^L||^2^+||||||F"),
                observation(7, "FT|NA^Na^L||one\\.br\\  two||||||F"),
                observation(8, "CWE|NA^Na^L||NEG^Negative^L||||||F"),
                observation(9, "|NA^Na^L|||||A|||F"),
                observation(10, "|NA^Na^L||||||||X|||2026")));
    }

    @Test
    void acceptsEveryAbnormalFlagOfTheMap() {
        String flags = "<~>~A~AA~B~CAR~D~DET~E~EX~EXP~H~HH~HU~I~IE~IND~L~LL~LU~MS~N~NCL~ND~NEG~NR~NS~POS~R~RR~S~SDD"
                + "~SYN-R~SYN-S~U~VS~UNE~W~WR";

        assertValid(LabMessages.readOrder(OBR, "OBX|1|NM|NA^Na^L||5|||" + flags + "|||F"));
    }

    @Test
    void acceptsEveryServiceSectionOfTheMap() {
        List<String> sections = List.of("AU", "BG", "BLB", "CG", "CUS", "CTH", "CT", "CH", "CP", "EC", "EN", "GE", "HM",
                "ICU", "IMM", "LAB", "MB", "MCB", "MYC", "NMS", "NMR", "NRS", "OUS", "OT", "OTH", "OSL", "PHR", "PT",
                "PHY", "PF", "RAD", "RX", "RUS", "RC", "RT", "SR", "SP", "TX", "VUS", "VR", "XRC");

        assertValid(LabMessages.readOrder(IntStream.range(0, sections.size())
                .mapToObj(i -> OBR.replace("L1^", "L" + i + "^").replace("|CH|", "|" + sections.get(i) + "|"))
                .toArray(String[]::new)));
    }

    /** So a unit must be checked before it is called UCUM. A wrong one would stop the message as our own fault. */
    @Test
    void refusesAUnitThatIsNotUcum() {
        assertThatCode(() -> VALIDATOR.validate(withUnit("mmol/L"))).doesNotThrowAnyException();
        assertThatExceptionOfType(InvalidResourceException.class)
                .isThrownBy(() -> VALIDATOR.validate(withUnit("MMOL/L")));
    }

    /** It has no list of LOINC codes, so a code with a typing error is not noticed. */
    @Test
    void doesNotCheckLoincCodes() {
        Observation observation = withUnit("mmol/L");
        observation.setCode(new CodeableConcept(new Coding("http://loinc.org", "not-a-code", null)));

        assertThatCode(() -> VALIDATOR.validate(observation)).doesNotThrowAnyException();
    }

    private static Observation withUnit(String code) {
        return new Observation()
                .setStatus(ObservationStatus.FINAL)
                .setCode(new CodeableConcept(new Coding("http://loinc.org", "2951-2", null)))
                .setValue(new Quantity().setValue(5).setSystem("http://unitsofmeasure.org").setCode(code));
    }

    private static String observation(int subId, String fields) {
        return "OBX|" + subId + "|" + fields.replaceFirst("\\^L\\|", "^L|" + subId);
    }

    private static void assertValid(LabResults results) {
        MappedLabResults mapped = LabResultsMapper.map(results, UNITS::isValid);
        assertThat(mapped.issues()).noneMatch(MessageIssue::isError)
                .noneMatch(issue -> issue.code() == MessageIssue.Code.UNKNOWN_CODE);
        resourcesOf(results).forEach(VALIDATOR::validate);
    }

    /** Each report, followed by its results. */
    private static List<Resource> resourcesOf(LabResults results) {
        var patient = new Reference("Patient/1");
        var resources = new ArrayList<Resource>();
        LabResultsMapper.map(results, UNITS::isValid).changes().reports().forEach(changes -> {
            var report = new DiagnosticReport();
            changes.applyTo(report, changes.status(), patient, null, List.of(new Reference("Observation/1")));
            resources.add(report);
            changes.observations().forEach(change -> {
                var observation = new Observation();
                change.applyTo(observation, change.status(), patient, null);
                resources.add(observation);
            });
        });
        return resources;
    }
}
