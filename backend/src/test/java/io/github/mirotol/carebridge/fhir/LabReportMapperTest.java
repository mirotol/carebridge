package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Observation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import ca.uhn.fhir.context.FhirContext;

/** Parsed from JSON, because that is how reports arrive from the server. */
class LabReportMapperTest {

    private static final FhirContext CONTEXT = FhirClientConfiguration.tolerantContext();

    @Test
    void mapsACompleteReport() {
        LabReport report = LabReportMapper.toReport(
                report("""
                        "id": "r1",
                        "identifier": [
                          {"type": {"coding": [{"system": "http://terminology.hl7.org/CodeSystem/v2-0203", "code": "FILL"}]},
                           "system": "https://lab.example/order", "value": "L-1"},
                          {"type": {"coding": [{"system": "http://terminology.hl7.org/CodeSystem/v2-0203", "code": "PLAC"}]},
                           "system": "https://ward.example/order", "value": "W-1"}],
                        "status": "corrected",
                        "code": {"text": "Electrolytes"},
                        "effectiveDateTime": "2026-12-19T09:00:00-05:00",
                        "issued": "2026-12-19T11:15:00.000-05:00",
                        "result": [{"reference": "Observation/o1"}]"""),
                reference -> observation("""
                        "status": "corrected",
                        "code": {"coding": [{"code": "2823-3", "display": "Potassium"}]},
                        "effectivePeriod": {"start": "2026-12-19T09:00:00-05:00"},
                        "valueQuantity": {"value": 4.30, "unit": "mmol/L"},
                        "interpretation": [{"coding": [{"code": "N", "display": "Normal"}]}, {"text": "Checked twice"}],
                        "referenceRange": [{"low": {"value": 3.5, "unit": "mmol/L"}, "high": {"value": 5.10, "unit": "mmol/L"}}]
                        """));

        assertThat(report).isEqualTo(new LabReport(
                "r1",
                List.of(new LabReport.OrderNumber("https://lab.example/order", "L-1")),
                "Electrolytes",
                "corrected",
                new LabReport.Time("2026-12-19T09:00:00-05:00", null, null),
                "2026-12-19T11:15:00.000-05:00",
                List.of(new LabReport.Result(
                        true,
                        "Potassium",
                        "corrected",
                        new LabReport.Value("Quantity", "4.30 mmol/L", null),
                        null,
                        List.of("Normal", "Checked twice"),
                        List.of("3.5 to 5.10 mmol/L"),
                        new LabReport.Time(null, "2026-12-19T09:00:00-05:00", null),
                        false)),
                false));
    }

    @Test
    void acceptsAReportWithNoDetails() {
        assertThat(LabReportMapper.toReport(report("\"id\": \"empty\""), reference -> null))
                .isEqualTo(new LabReport("empty", List.of(), null, null, null, null, List.of(), false));
    }

    /** The last two are not in FHIR R4. */
    @ParameterizedTest
    @ValueSource(strings = {"registered", "preliminary", "final", "amended", "corrected", "cancelled",
            "entered-in-error", "unknown", "not-a-status", "FINAL"})
    void passesOnEveryStatusOfAResult(String status) {
        assertThat(result("\"status\": \"" + status + "\", \"valueString\": \"x\"")).satisfies(result -> {
            assertThat(result.status()).isEqualToIgnoringCase(status);
            assertThat(result.value().text()).isEqualTo("x");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"registered", "partial", "preliminary", "final", "amended", "corrected", "appended",
            "cancelled", "entered-in-error", "unknown", "not-a-status"})
    void passesOnEveryStatusOfAReport(String status) {
        assertThat(LabReportMapper.toReport(report("\"status\": \"" + status + "\""), reference -> null).status())
                .isEqualTo(status);
    }

    @Test
    void saysWhyThereIsNoValue() {
        LabReport.Result result = result("\"dataAbsentReason\": {\"coding\": [{\"code\": \"error\", \"display\": \"Error\"}]}");

        assertThat(result.value()).isNull();
        assertThat(result.absentReason()).isEqualTo("Error");
    }

    /** The two that CareBridge writes (ADR 28). "Temporarily Unknown", the official text, would help nobody. */
    @ParameterizedTest
    @CsvSource(nullValues = "none", value = {"unknown, none", "temp-unknown, Not known yet"})
    void putsOurOwnReasonsInPlainWords(String code, String words) {
        LabReport.Result result = result("""
                "dataAbsentReason": {"coding": [{"code": "%s", "display": "Something",
                    "system": "http://terminology.hl7.org/CodeSystem/data-absent-reason"}]}""".formatted(code));

        assertThat(result.absentReason()).isEqualTo(words);
    }

    @Test
    void keepsAReferenceToAResultThatIsNotThere() {
        LabReport report = LabReportMapper.toReport(
                report("\"result\": [{\"reference\": \"Observation/gone\", \"display\": \"Potassium\"}]"),
                reference -> null);

        assertThat(report.results()).singleElement().satisfies(result -> {
            assertThat(result.found()).isFalse();
            assertThat(result.test()).isEqualTo("Potassium");
        });
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', quoteCharacter = '`', textBlock = """
            "component": [{"code": {"text": "Part"}, "valueString": "x"}]
            "hasMember": [{"reference": "Observation/2"}]
            "note": [{"text": "Hemolyzed"}]
            "modifierExtension": [{"url": "urn:a", "valueBoolean": true}]
            "effectiveTiming": {"event": ["2026-12-19"]}
            """)
    void saysWhenAResultHasMoreThanIsShown(String json) {
        assertThat(result(json).hasMoreDetails()).isTrue();
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', quoteCharacter = '`', textBlock = """
            "conclusion": "Normal"
            "conclusionCode": [{"text": "Normal"}]
            "presentedForm": [{"contentType": "application/pdf"}]
            "media": [{"link": {"reference": "Media/1"}}]
            "modifierExtension": [{"url": "urn:a", "valueBoolean": true}]
            """)
    void saysWhenAReportHasMoreThanIsShown(String json) {
        assertThat(LabReportMapper.toReport(report(json), reference -> null).hasMoreDetails()).isTrue();
    }

    private static LabReport.Result result(String fields) {
        return LabReportMapper.toReport(
                report("\"result\": [{\"reference\": \"Observation/o1\"}]"), reference -> observation(fields))
                .results().getFirst();
    }

    private static DiagnosticReport report(String fields) {
        return CONTEXT.newJsonParser().parseResource(
                DiagnosticReport.class, "{\"resourceType\": \"DiagnosticReport\", " + fields + "}");
    }

    private static Observation observation(String fields) {
        return CONTEXT.newJsonParser().parseResource(
                Observation.class, "{\"resourceType\": \"Observation\", " + fields + "}");
    }
}
