package io.github.mirotol.carebridge.mapping;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;

import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.DiagnosticReport.DiagnosticReportStatus;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Observation.ObservationStatus;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Quantity.QuantityComparator;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.hl7.LabMessages;
import io.github.mirotol.carebridge.messaging.MessageIssue;

class LabResultsMapperTest {

    private static final Reference PATIENT = new Reference("Patient/1");
    private static final Reference ENCOUNTER = new Reference("Encounter/1");
    private static final Set<String> UCUM = Set.of("mmol/L", "mg/dL");

    private static final String OBR =
            "OBR|1||L1^LAB1|24326-1^Electrolytes^LN|||202612190905|||||||||||||||20261219104000||CH|F";
    private static final String SODIUM = "OBX|1|NM|2951-2^Sodium^LN||139|mmol/L^^UCUM|136-145|N|||F";

    @Test
    void mapsAPanel() {
        LabResultsChanges changes = changes(map(LabMessages.fixture("oru-r01-electrolytes.hl7")));

        assertThat(changes.medicalRecordNumber().value()).isEqualTo("12345");
        assertThat(changes.visitNumber().value()).isEqualTo("V9001");
        assertThat(changes.reports()).singleElement().satisfies(report -> {
            assertThat(report.location()).isEqualTo("OBR[1]");
            assertThat(report.statusCode()).isEqualTo("F");
            assertThat(report.observations()).extracting(ObservationChanges::location)
                    .containsExactly("OBX[1]", "OBX[2]", "OBX[3]", "OBX[4]");
            assertThat(report.observations()).extracting(observation -> observation.identifier().value())
                    .containsExactly("L26-1001/LN/2951-2/1", "L26-1001/LN/2823-3/1",
                            "L26-1001/LN/2075-0/1", "L26-1001/LN/2028-9/1");
        });
    }

    @Test
    void mapsANewReport() {
        DiagnosticReport report = reportAfter(new DiagnosticReport(), OBR, SODIUM);

        assertThat(report.getIdentifier()).singleElement().satisfies(identifier -> {
            assertThat(identifier.getSystem()).isEqualTo("https://hospital-a.example/lab1/order");
            assertThat(identifier.getValue()).isEqualTo("L1");
            assertThat(identifier.getType().hasCoding("http://terminology.hl7.org/CodeSystem/v2-0203", "FILL")).isTrue();
        });
        assertThat(report.getStatus()).isEqualTo(DiagnosticReportStatus.FINAL);
        assertThat(categoriesOf(report)).containsExactly("CH", "LAB");
        assertThat(report.getCode().hasCoding("http://loinc.org", "24326-1")).isTrue();
        assertThat(report.getCode().getText()).isEqualTo("Electrolytes");
        assertThat(report.getSubject().getReference()).isEqualTo("Patient/1");
        assertThat(report.getEncounter().getReference()).isEqualTo("Encounter/1");
        assertThat(report.getEffectiveDateTimeType().getValueAsString()).isEqualTo("2026-12-19T09:05:00-05:00");
        assertThat(report.getIssuedElement().getValueAsString()).isEqualTo("2026-12-19T10:40:00-05:00");
        assertThat(report.getResult()).extracting(Reference::getReference).containsExactly("Observation/1");
    }

    @Test
    void mapsANewObservation() {
        Observation observation = observationAfter(new Observation(), OBR, SODIUM);

        assertThat(observation.getIdentifier()).singleElement().satisfies(identifier -> {
            assertThat(identifier.getSystem()).isEqualTo("https://hospital-a.example/lab1/result");
            assertThat(identifier.getValue()).isEqualTo("L1/LN/2951-2/1");
        });
        assertThat(observation.getStatus()).isEqualTo(ObservationStatus.FINAL);
        assertThat(observation.getCategory()).singleElement().satisfies(category -> assertThat(category.hasCoding(
                "http://terminology.hl7.org/CodeSystem/observation-category", "laboratory")).isTrue());
        assertThat(observation.getCode().hasCoding("http://loinc.org", "2951-2")).isTrue();
        assertThat(observation.getSubject().getReference()).isEqualTo("Patient/1");
        assertThat(observation.getEncounter().getReference()).isEqualTo("Encounter/1");
        assertThat(observation.getEffectiveDateTimeType().getValueAsString()).isEqualTo("2026-12-19T09:05:00-05:00");
        assertThat(observation.getValueQuantity().getValue()).isEqualTo("139");
        assertThat(observation.getInterpretationFirstRep().hasCoding(
                "http://terminology.hl7.org/CodeSystem/v3-ObservationInterpretation", "N")).isTrue();
        assertThat(observation.getReferenceRange()).singleElement().satisfies(range -> {
            assertThat(range.getText()).isEqualTo("136-145");
            assertThat(range.hasLow() || range.hasHigh()).isFalse();
        });
    }

    @Test
    void keepsEveryDigitOfANumber() {
        assertThat(valueOf("NM", "5.10", "").getValue().toPlainString()).isEqualTo("5.10");
        assertThat(valueOf("SN", ">^0.50", "").getValue().toPlainString()).isEqualTo("0.50");
    }

    @ParameterizedTest
    @CsvSource({
            // OBX-6,                     unit,                    code
            "mmol/L^^UCUM,                mmol/L,                  mmol/L",
            "mmol/L^millimol per L^UCUM,  millimol per L,          mmol/L",
            "MMOL^old unit^L^mmol/L^^UCUM, old unit,               mmol/L",
            "mmol/L,                      mmol/L,                  ",
            "mmol/L^^ISO+,                mmol/L,                  ",
            "^millimol per L,             millimol per L,          "})
    void usesAUnitAsACodeOnlyIfTheSenderSaysItIsUcum(String sent, String unit, String code) {
        Quantity quantity = valueOf("NM", "5", sent);

        assertThat(quantity.getUnit()).isEqualTo(unit);
        assertThat(quantity.getCode()).isEqualTo(code);
        assertThat(quantity.getSystem()).isEqualTo(code == null ? null : "http://unitsofmeasure.org");
    }

    @Test
    void keepsAnInvalidUcumUnitAsText() {
        MappedLabResults mapped = mapOrder(OBR, SODIUM.replace("|NM|", "|SN|").replace("|139|mmol/L^", "|^1^-^2|MMOL/L^"));

        assertThat(firstObservation(mapped).getValueRange().getLow().getUnit()).isEqualTo("MMOL/L");
        assertThat(firstObservation(mapped).getValueRange().getLow().hasSystem()).isFalse();
        assertWarning(mapped, "OBX[1]-6");
    }

    @Test
    void mapsStructuredNumbers() {
        assertThat(valueOf("SN", ">=^100", "mg/dL^^UCUM")).satisfies(quantity -> {
            assertThat(quantity.getComparator()).isEqualTo(QuantityComparator.GREATER_OR_EQUAL);
            assertThat(quantity.getCode()).isEqualTo("mg/dL");
        });
        assertThat(valueOf("SN", "<^1", "").getComparator()).isEqualTo(QuantityComparator.LESS_THAN);
        assertThat(valueOf("SN", "<=^1", "").getComparator()).isEqualTo(QuantityComparator.LESS_OR_EQUAL);
        assertThat(valueOf("SN", ">^1", "").getComparator()).isEqualTo(QuantityComparator.GREATER_THAN);
        assertThat(valueOf("SN", "=^1", "").hasComparator()).isFalse();
        assertThat(valueOf("SN", "^1", "").hasComparator()).isFalse();

        var ratio = observationWithValue("SN", "^1^:^160", "").getValueRatio();
        assertThat(ratio.getNumerator().getValue()).isEqualTo("1");
        assertThat(ratio.getDenominator().getValue()).isEqualTo("160");
        var range = observationWithValue("SN", "^10^-^20", "mg/dL^^UCUM").getValueRange();
        assertThat(range.getLow().getValue()).isEqualTo("10");
        assertThat(range.getHigh().getValue()).isEqualTo("20");
        assertThat(range.getHigh().getCode()).isEqualTo("mg/dL");
        assertThat(observationWithValue("SN", "^2^+", "").getValueStringType().getValue()).isEqualTo("2+");
        assertThat(observationWithValue("SN", "<>^5", "").getValueStringType().getValue()).isEqualTo("<>5");
    }

    @Test
    void mapsTextsAndCodes() {
        assertThat(observationWithValue("ST", "clear", "").getValueStringType().getValue()).isEqualTo("clear");

        CodeableConcept code = observationWithValue("CWE", "NEG^Negative^L", "").getValueCodeableConcept();
        assertThat(code.hasCoding("https://hospital-a.example/lab1/code", "NEG")).isTrue();
        assertThat(code.getText()).isEqualTo("Negative");
        assertThat(observationWithValue("CWE", "^^^^^^^^as written", "").getValueCodeableConcept().getText())
                .isEqualTo("as written");
    }

    @ParameterizedTest
    @CsvSource({
            // Not numbers. FHIR would read the second as 100000.
            "NM, abc,       '', 5",
            "NM, 1e5,       '', 5",
            "NM, '1,5',     '', 5",
            "SN, >^abc,     '', 5",
            // HL7 does not define what these mean.
            "SN, ~=^5,      '', 5",
            "SN, >,         '', 5",
            "SN, ^^^5,      '', 5",
            "SN, ^1^^2,     '', 5",
            "SN, ^1^.^2,    '', 5",
            "SN, ^1^*^2,    '', 5",
            "SN, >^1^:^160, '', 5",
            "SN, >^1^-^2,   '', 5",
            "SN, ^20^-^10,  '', 5",
            // FHIR has no place for the unit.
            "ST, high,      mg/dL, 6",
            "CE, A^B^L,     mg/dL, 6",
            "SN, ^1^:^160,  mg/dL, 6",
            "SN, ^2^+,      mg/dL, 6",
            // Neither a code nor a text that somebody could understand.
            "CE, A^^99X,    '', 5"})
    void rejectsAValueThatItCannotTranslateExactly(String type, String value, String unit, int field) {
        String escaped = value.replace("~", "\\R\\");

        MappedLabResults mapped = mapOrder(OBR, "OBX|1|" + type + "|2951-2^Sodium^LN||" + escaped + "|" + unit + "|||||F");

        assertError(mapped, "OBX[1]-" + field);
    }

    @Test
    void leavesOutACodeFromAnUnknownSystemButKeepsTheText() {
        MappedLabResults mapped = mapOrder(OBR, SODIUM.replace("2951-2^Sodium^LN", "NA^Natrium^99X^2951-2^Sodium^LN"));

        Observation observation = firstObservation(mapped);
        assertThat(observation.getCode().getCoding()).extracting(Coding::getSystem).containsExactly("http://loinc.org");
        assertThat(observation.getCode().getText()).isEqualTo("Natrium");
        assertWarning(mapped, "OBX[1]-3");
    }

    @Test
    void rejectsATestOrServiceThatNothingIdentifies() {
        assertError(mapOrder(OBR, SODIUM.replace("2951-2^Sodium^LN", "NA^^99X")), "OBX[1]-3");
        assertError(mapOrder(OBR.replace("24326-1^Electrolytes^LN", "EL"), SODIUM), "OBR[1]-4");
    }

    /** The validator would refuse both, and then the message would look like a fault of CareBridge. */
    @Test
    void refusesACodeThatFhirDoesNotAllow() {
        assertError(mapOrder(OBR, SODIUM.replace("2951-2^", "2951\t-2^")), "OBX[1]-3");
        assertError(mapOrder(OBR.replace("24326-1^", "24326  1^"), SODIUM), "OBR[1]-4");

        MappedLabResults unitAsTest = mapOrder(OBR, SODIUM.replace("2951-2^Sodium^LN", "2951-2^Sodium^UCUM"));
        assertThat(firstObservation(unitAsTest).getCode().hasCoding()).isFalse();
        assertWarning(unitAsTest, "OBX[1]-3");
    }

    @Test
    void leavesOutAnUnknownFlagWithAWarning() {
        MappedLabResults mapped = mapOrder(OBR, SODIUM.replace("|N|||F", "|H~??|||F"));

        assertThat(firstObservation(mapped).getInterpretation()).singleElement()
                .satisfies(flag -> assertThat(flag.getCodingFirstRep().getCode()).isEqualTo("H"));
        assertWarning(mapped, "OBX[1]-8");
    }

    @ParameterizedTest
    @ValueSource(strings = {"D", "W", "X", "I"})
    void allowsNoValueIfThereIsNoResult(String status) {
        ObservationChanges changes = firstOf(mapOrder(OBR, "OBX|1|NM|2951-2^Sodium^LN||||||||" + status));

        assertThat(changes.hasOutcome()).isFalse();
        assertThat(changes.statusCode()).isEqualTo(status);
    }

    @ParameterizedTest
    @ValueSource(strings = {"F", "C", "P", "R", "S"})
    void rejectsAResultWithoutAnOutcome(String status) {
        assertError(mapOrder(OBR, "OBX|1|NM|2951-2^Sodium^LN||||||||" + status), "OBX[1]-5");
        assertError(mapOrder(OBR, "OBX|1|NM|2951-2^Sodium^LN||\"\"||||||" + status), "OBX[1]-5");

        // The laboratory may say only that it was abnormal.
        Observation flagOnly = firstObservation(mapOrder(OBR, "OBX|1|NM|2951-2^Sodium^LN|||||A|||" + status));
        assertThat(flagOnly.hasValue()).isFalse();
        assertThat(flagOnly.getInterpretation()).hasSize(1);
    }

    @Test
    void rejectsAStatusThatItDoesNotUnderstand() {
        assertError(mapOrder(OBR, SODIUM.replace("|||F", "|||N")), "OBX[1]-11");
        assertError(mapOrder(OBR.replace("|CH|F", "|CH|?"), SODIUM), "OBR[1]-25");
    }

    @Test
    void usesTheReportCategoryThatTheMessageStates() {
        assertThat(reportAfter(new DiagnosticReport(), OBR.replace("|CH|", "||"), SODIUM)
                .getCategoryFirstRep().getCodingFirstRep().getCode()).isEqualTo("LAB");

        MappedLabResults unknown = mapOrder(OBR.replace("|CH|", "|??|"), SODIUM);
        assertWarning(unknown, "OBR[1]-24");
        assertThat(firstObservation(unknown).hasCategory()).isTrue();

        // A radiology report is not a laboratory result.
        assertThat(firstObservation(mapOrder(OBR.replace("|CH|", "|RAD|"), SODIUM)).hasCategory()).isFalse();
    }

    @Test
    void prefersTheTimeOfTheResult() {
        Observation observation = observationAfter(new Observation(), OBR, SODIUM + "|||202612190830");

        assertThat(observation.getEffectiveDateTimeType().getValueAsString()).isEqualTo("2026-12-19T08:30:00-05:00");
    }

    @Test
    void mapsAStartAndAnEndToAPeriod() {
        String timed = OBR.replace("|202612190905||", "|202612190905|202612200905|");

        assertThat(reportAfter(new DiagnosticReport(), timed, SODIUM).getEffectivePeriod()).satisfies(period -> {
            assertThat(period.getStartElement().getValueAsString()).isEqualTo("2026-12-19T09:05:00-05:00");
            assertThat(period.getEndElement().getValueAsString()).isEqualTo("2026-12-20T09:05:00-05:00");
        });
        assertThat(observationAfter(new Observation(), timed, SODIUM).hasEffectivePeriod()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
            "202612190905,      202612190904",
            "202612190905,      20261219",
            "202612190905-0500, 202612190905+0200",
            "20261219,          202612"})
    void rejectsAnEndThatMayBeBeforeTheStart(String start, String end) {
        assertError(mapOrder(OBR.replace("|202612190905||", "|" + start + "|" + end + "|"), SODIUM), "OBR[1]-8");
    }

    @Test
    void warnsIfNobodyKnowsWhenTheObservationWasMade() {
        MappedLabResults mapped = mapOrder(OBR.replace("202612190905", ""), SODIUM);

        assertThat(firstObservation(mapped).hasEffective()).isFalse();
        assertWarning(mapped, "OBX[1]-14");
    }

    @Test
    void leavesOutAnIssueTimeThatIsNotExact() {
        MappedLabResults mapped = mapOrder(OBR.replace("20261219104000", "202612191040"), SODIUM);

        assertThat(changes(mapped).reports().getFirst().issued()).isInstanceOf(FieldValue.Absent.class);
        assertWarning(mapped, "OBR[1]-22");
    }

    @Test
    void reportsEveryProblemOfAllResultsAtOnce() {
        MappedLabResults mapped = mapOrder(OBR.replace("|F", "|?").replace("202612190905", "20261341"),
                SODIUM.replace("|139|", "|abc|"), SODIUM.replace("2951-2", "2823-3").replace("|||F", "|||?"));

        assertThat(mapped.changes()).isNull();
        assertThat(mapped.issues()).filteredOn(MessageIssue::isError).extracting(MessageIssue::location)
                .containsExactlyInAnyOrder("OBR[1]-25", "OBR[1]-7", "OBX[1]-5", "OBX[2]-11");
        assertThat(mapped.issues().toString()).doesNotContain("abc").doesNotContain("20261341");
    }

    @Test
    void passesOnTheWarningsOfTheReader() {
        assertWarning(mapOrder(OBR, SODIUM, "NTE|1||hemolyzed"), "OBX[1]");
    }

    /** A new value with an old flag would call a normal value high. */
    @Test
    void replacesTheWholeOutcomeOfAnExistingObservation() {
        Observation existing = observationAfter(new Observation(), OBR,
                SODIUM.replace("|139|", "|160|").replace("|N|||F", "|H|||P"));
        existing.addNote().setText("ours");
        existing.addCategory(new CodeableConcept().setText("ours"));

        Observation corrected = observationAfter(existing, OBR, "OBX|1|NM|2951-2^Sodium^LN||139||||||C");

        assertThat(corrected.getStatus()).isEqualTo(ObservationStatus.CORRECTED);
        assertThat(corrected.getValueQuantity().getValue()).isEqualTo("139");
        assertThat(corrected.getValueQuantity().hasUnit()).isFalse();
        assertThat(corrected.hasInterpretation()).isFalse();
        assertThat(corrected.hasReferenceRange()).isFalse();
        assertThat(corrected.getIdentifier()).hasSize(1);
        assertThat(corrected.getCategory()).hasSize(2);
        assertThat(corrected.getNote()).hasSize(1);
    }

    @Test
    void keepsTheOutcomeIfTheMessageHasNone() {
        Observation existing = observationAfter(new Observation(), OBR, SODIUM);

        Observation pending = observationAfter(existing, OBR, "OBX|1|NM|2951-2^Sodium^LN||||||||I");
        assertThat(pending.getValueQuantity().getValue()).isEqualTo("139");
        assertThat(pending.hasInterpretation()).isTrue();

        Observation deleted = observationAfter(existing, OBR, "OBX|1|NM|2951-2^Sodium^LN||\"\"||||||I");
        assertThat(deleted.hasValue()).isFalse();
    }

    /** It could be a number from before the test was cancelled, or the reason in words. */
    @Test
    void leavesOutTheValueOfACancelledResultWithAWarning() {
        MappedLabResults mapped = mapOrder(OBR, SODIUM.replace("|||F", "|||X"));

        assertThat(firstObservation(mapped).hasValue()).isFalse();
        assertWarning(mapped, "OBX[1]-5");
    }

    @Test
    void keepsWhatTheMessageDoesNotSayAboutAReport() {
        DiagnosticReport existing = reportAfter(new DiagnosticReport(), OBR, SODIUM);
        existing.setConclusion("ours");
        existing.getResultFirstRep().setReference("Observation/2");

        DiagnosticReport updated = reportAfter(existing, "OBR|1||L1^LAB1|24326-1^Electrolytes^LN|||||||||||||||||||||C", SODIUM);

        assertThat(updated.getStatus()).isEqualTo(DiagnosticReportStatus.CORRECTED);
        assertThat(updated.getConclusion()).isEqualTo("ours");
        assertThat(updated.hasEffective()).isTrue();
        assertThat(updated.hasIssued()).isTrue();
        assertThat(categoriesOf(updated)).containsExactly("CH", "LAB");
        assertThat(updated.getIdentifier()).hasSize(1);
        assertThat(updated.getResult()).extracting(Reference::getReference)
                .containsExactly("Observation/2", "Observation/1");
    }

    @Test
    void addsEachResultOfAReportOnce() {
        DiagnosticReport report = reportAfter(new DiagnosticReport(), OBR, SODIUM);

        assertThat(reportAfter(report, OBR, SODIUM).getResult()).hasSize(1);
        assertThat(categoriesOf(report)).containsExactly("CH", "LAB");
    }

    /** CareBridge has not always written LAB, and other systems may not either. */
    @Test
    void addsLabToAReportThatHasOnlyItsSection() {
        for (String obr : List.of(OBR, OBR.replace("|CH|", "||"))) {
            DiagnosticReport existing = withCategories("CH");

            assertThat(categoriesOf(reportAfter(existing, obr, SODIUM))).containsExactly("CH", "LAB");
            assertThat(categoriesOf(reportAfter(existing, obr, SODIUM))).containsExactly("CH", "LAB");
        }
    }

    /** Another order of the same categories would be a new version of the report. */
    @Test
    void keepsTheOrderOfTheCategories() {
        assertThat(categoriesOf(reportAfter(withCategories("LAB", "CH"), OBR, SODIUM))).containsExactly("LAB", "CH");
        assertThat(categoriesOf(reportAfter(withCategories("LAB", "HM"), OBR, SODIUM))).containsExactly("LAB", "CH");
        assertThat(categoriesOf(reportAfter(withCategories("LAB"), OBR.replace("|CH|", "|LAB|"), SODIUM)))
                .containsExactly("LAB");
    }

    @Test
    void callsNoOtherServiceALaboratory() {
        String radiology = OBR.replace("|CH|", "|RAD|");

        assertThat(categoriesOf(reportAfter(new DiagnosticReport(), radiology, SODIUM))).containsExactly("RAD");
        assertThat(categoriesOf(reportAfter(withCategories("CH", "LAB"), radiology, SODIUM))).containsExactly("RAD");
        assertThat(categoriesOf(reportAfter(withCategories("RAD"), OBR.replace("|CH|", "||"), SODIUM)))
                .containsExactly("RAD");
    }

    /** FHIR allows a coding without a code, so another system may have written one. */
    @Test
    void acceptsAStoredCategoryWithoutACode() {
        for (String system : new String[] {"http://terminology.hl7.org/CodeSystem/v2-0074", null}) {
            var stored = new DiagnosticReport()
                    .addCategory(new CodeableConcept(new Coding(system, null, "Chemistry")));

            // The message does not say more, so the category stays as it is.
            DiagnosticReport kept = reportAfter(stored.copy(), OBR.replace("|CH|", "||"), SODIUM);
            assertThat(kept.getCategory()).singleElement().satisfies(category ->
                    assertThat(category.getCodingFirstRep().getDisplay()).isEqualTo("Chemistry"));

            DiagnosticReport replaced = reportAfter(stored.copy(), OBR, SODIUM);
            assertThat(categoriesOf(replaced)).endsWith("CH", "LAB").hasSize(system == null ? 3 : 2);
        }
    }

    private static DiagnosticReport withCategories(String... sections) {
        var report = new DiagnosticReport();
        for (String section : sections) {
            report.addCategory(new CodeableConcept(
                    new Coding("http://terminology.hl7.org/CodeSystem/v2-0074", section, null)));
        }
        return report;
    }

    private static List<String> categoriesOf(DiagnosticReport report) {
        return report.getCategory().stream().map(category -> category.getCodingFirstRep().getCode()).toList();
    }

    @Test
    void clearsTimesThatTheMessageDeletes() {
        var deleting = OBR.replace("202612190905", "\"\"").replace("20261219104000", "\"\"");
        Observation observation = new Observation().setEffective(new DateTimeType("2026-12-19"));

        assertThat(observationAfter(observation, deleting, SODIUM).hasEffective()).isFalse();
        DiagnosticReport report = reportAfter(reportAfter(new DiagnosticReport(), OBR, SODIUM), deleting, SODIUM);
        assertThat(report.hasEffective()).isFalse();
        assertThat(report.hasIssued()).isFalse();
    }

    @Test
    void keepsAnExistingVisitIfTheMessageNamesNone() {
        var existing = new Observation().setEncounter(new Reference("Encounter/7"));

        firstOf(mapOrder(OBR, SODIUM)).applyTo(existing, ObservationStatus.FINAL, PATIENT, null);

        assertThat(existing.getEncounter().getReference()).isEqualTo("Encounter/7");
    }

    @Test
    void noticesThatTheRecordNumberBelongsToSomebodyElse() {
        LabResultsChanges changes = changes(mapOrder(OBR, SODIUM));
        var sameDay = new Patient();
        sameDay.getBirthDateElement().setValueAsString("1970-05-17");
        var otherDay = new Patient();
        otherDay.getBirthDateElement().setValueAsString("1971-05-17");

        assertThat(changes.contradictsBirthDateOf(sameDay)).isFalse();
        assertThat(changes.contradictsBirthDateOf(otherDay)).isTrue();
    }

    private static Quantity valueOf(String type, String value, String unit) {
        return observationWithValue(type, value, unit).getValueQuantity();
    }

    private static Observation observationWithValue(String type, String value, String unit) {
        MappedLabResults mapped = mapOrder(OBR, "OBX|1|" + type + "|2951-2^Sodium^LN||" + value + "|" + unit + "|||||F");
        assertThat(mapped.issues()).isEmpty();
        return firstObservation(mapped);
    }

    private static DiagnosticReport reportAfter(DiagnosticReport report, String... segments) {
        ReportChanges changes = changes(mapOrder(segments)).reports().getFirst();
        changes.applyTo(report, changes.status(), PATIENT, ENCOUNTER, List.of(new Reference("Observation/1")));
        return report;
    }

    private static Observation observationAfter(Observation observation, String... segments) {
        ObservationChanges changes = firstOf(mapOrder(segments));
        changes.applyTo(observation, changes.status(), PATIENT, ENCOUNTER);
        return observation;
    }

    private static Observation firstObservation(MappedLabResults mapped) {
        var observation = new Observation();
        ObservationChanges changes = firstOf(mapped);
        changes.applyTo(observation, changes.status(), PATIENT, ENCOUNTER);
        return observation;
    }

    private static ObservationChanges firstOf(MappedLabResults mapped) {
        return changes(mapped).reports().getFirst().observations().getFirst();
    }

    private static LabResultsChanges changes(MappedLabResults mapped) {
        assertThat(mapped.issues()).noneMatch(MessageIssue::isError);
        return mapped.changes();
    }

    private static void assertError(MappedLabResults mapped, String location) {
        assertThat(mapped.changes()).isNull();
        assertThat(mapped.issues()).filteredOn(MessageIssue::isError).singleElement()
                .extracting(MessageIssue::location).isEqualTo(location);
    }

    private static void assertWarning(MappedLabResults mapped, String location) {
        assertThat(mapped.changes()).isNotNull();
        assertThat(mapped.issues()).singleElement().extracting(MessageIssue::location).isEqualTo(location);
    }

    private static MappedLabResults map(String message) {
        return LabResultsMapper.map(LabMessages.read(message), UCUM::contains);
    }

    private static MappedLabResults mapOrder(String... segments) {
        return LabResultsMapper.map(LabMessages.readOrder(segments), UCUM::contains);
    }
}
