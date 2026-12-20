package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;

import org.hl7.fhir.r4.model.Observation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import ca.uhn.fhir.context.FhirContext;

/** Parsed from JSON, because that is how results arrive from the server. */
class ValueTextsTest {

    private static final FhirContext CONTEXT = FhirClientConfiguration.tolerantContext();

    @ParameterizedTest
    @CsvSource(delimiter = ';', quoteCharacter = '\u0060', textBlock = """
            "valueQuantity": {"value": 4.30, "unit": "mmol/L"};                                4.30 mmol/L
            "valueQuantity": {"value": 0.00000010};                                            0.00000010
            "valueQuantity": {"value": 100, "comparator": ">=", "code": "mg/dL"};              >= 100 mg/dL
            "valueQuantity": {"value": 100, "comparator": "ad"};                               ad 100
            "valueRange": {"low": {"value": 10, "unit": "g"}, "high": {"value": 20, "unit": "g"}}; 10 to 20 g
            "valueRange": {"high": {"value": 20, "unit": "g"}};                                unknown to 20 g
            "valueRatio": {"numerator": {"value": 1}, "denominator": {"value": 160}};          1:160
            "valueCodeableConcept": {"text": "Negative", "coding": [{"code": "NEG"}]};         Negative
            "valueCodeableConcept": {"coding": [{"system": "urn:a", "code": "2"}]};            2 (a code from urn:a)
            "valueString": "clear";                                                            clear
            "valueBoolean": false;                                                             false
            "valueInteger": 7;                                                                 7
            "valueTime": "08:15:00";                                                           08:15:00
            """)
    void keepsEveryPartOfAValue(String json, String text) {
        assertThat(ValueTexts.toValue(observation(json).getValue()).text()).isEqualTo(text);
    }

    @Test
    void namesATypeThatItCannotShow() {
        var value = observation("""
                "valueSampledData": {"origin": {"value": 0}, "period": 10, "dimensions": 1, "data": "1 2"}""").getValue();

        assertThat(ValueTexts.toValue(value)).isEqualTo(new LabReport.Value("SampledData", null, null));
    }

    /** As the server sent them, with the offset and the precision. */
    @ParameterizedTest
    @CsvSource(delimiter = ';', quoteCharacter = '\u0060', nullValues = "-", textBlock = """
            "valueDateTime": "2026-12-19T08:15:00-05:00";         2026-12-19T08:15:00-05:00; -;       -
            "valueDateTime": "2026-12";                           2026-12;                   -;       -
            "valuePeriod": {"start": "2026", "end": "2026-12-19"}; -;                         2026;    2026-12-19
            "valuePeriod": {"end": "2026-12-19"};                 -;                         -;       2026-12-19
            """)
    void keepsTimesAsWritten(String json, String at, String start, String end) {
        LabReport.Value value = ValueTexts.toValue(observation(json).getValue());

        assertThat(value.text()).isNull();
        assertThat(value.time()).isEqualTo(new LabReport.Time(at, start, end));
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', quoteCharacter = '\u0060', nullValues = "-", textBlock = """
            "low": {"value": 3.5, "unit": "g"}, "high": {"value": 5.10, "unit": "g"}; 3.5 to 5.10 g
            "low": {"value": 500, "unit": "mg"}, "high": {"value": 1, "unit": "g"};   500 mg to 1 g
            "low": {"value": 60, "unit": "g"};                                        at least 60 g
            "high": {"value": 5, "unit": "g"};                                        at most 5 g
            "text": "negative", "low": {"value": 1};                                  negative
            "low": {"value": 1}, "high": {"value": 2}, "appliesTo": [{"text": "Women"}], "age": {"low": {"value": 18, "unit": "a"}, "high": {"value": 40, "unit": "a"}}; 1 to 2 (Women, age 18 to 40 a)
            "appliesTo": [{"text": "Women"}];                                         -
            """)
    void writesAReferenceRange(String json, String text) {
        var range = observation("\"referenceRange\": [{" + json + "}]").getReferenceRangeFirstRep();

        assertThat(ValueTexts.ofReferenceRange(range)).isEqualTo(text);
    }

    private static Observation observation(String field) {
        return CONTEXT.newJsonParser().parseResource(
                Observation.class, "{\"resourceType\": \"Observation\", " + field + "}");
    }
}
