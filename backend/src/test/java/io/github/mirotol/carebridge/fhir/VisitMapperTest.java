package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.Encounter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import ca.uhn.fhir.context.FhirContext;

class VisitMapperTest {

    private static final FhirContext CONTEXT = FhirContext.forR4();
    private static final String TYPE_SYSTEM = "http://terminology.hl7.org/CodeSystem/v2-0203";
    private static final String CLASS_SYSTEM = "http://terminology.hl7.org/CodeSystem/v3-ActCode";
    private static final String VISIT_SYSTEM = "http://hospital.example/visit";

    @Test
    void mapsACompleteVisit() {
        Encounter encounter = new Encounter();
        encounter.setId("Encounter/abc/_history/3");
        encounter.setStatus(Encounter.EncounterStatus.INPROGRESS);
        encounter.getClass_().setSystem(CLASS_SYSTEM).setCode("IMP").setDisplay("inpatient encounter");
        encounter.addType().setText("Check-up")
                .addCoding().setSystem("http://snomed.info/sct").setCode("185349003")
                .setDisplay("Encounter for check up");
        encounter.getPeriod()
                .setStartElement(new DateTimeType("2026-12-19T08:15:00-05:00"))
                .setEndElement(new DateTimeType("2026-12-20"));
        addIdentifier(encounter, "VN", VISIT_SYSTEM, "V9001");

        assertThat(VisitMapper.toVisit(encounter)).isEqualTo(new Visit(
                "abc",
                List.of(new Visit.Number(VISIT_SYSTEM, "V9001")),
                "in-progress",
                new Visit.Code(CLASS_SYSTEM, "IMP", "inpatient encounter"),
                List.of(new Visit.Type("Check-up",
                        List.of(new Visit.Code("http://snomed.info/sct", "185349003", "Encounter for check up")))),
                "2026-12-19T08:15:00-05:00",
                "2026-12-20"));
    }

    @Test
    void acceptsAVisitWithNoDetails() {
        Encounter encounter = new Encounter();
        encounter.setId("empty");

        assertThat(VisitMapper.toVisit(encounter))
                .isEqualTo(new Visit("empty", List.of(), null, null, List.of(), null, null));
    }

    @Test
    void doesNotMakeUpATextForACode() {
        Encounter encounter = new Encounter();
        encounter.getClass_().setSystem(CLASS_SYSTEM).setCode("AMB");
        encounter.addType().addCoding().setSystem("http://terminology.hl7.org/CodeSystem/v2-0007").setCode("E");

        Visit visit = VisitMapper.toVisit(encounter);

        assertThat(visit.visitClass()).isEqualTo(new Visit.Code(CLASS_SYSTEM, "AMB", null));
        assertThat(visit.types()).containsExactly(new Visit.Type(null,
                List.of(new Visit.Code("http://terminology.hl7.org/CodeSystem/v2-0007", "E", null))));
    }

    @Test
    void keepsATypeThatIsOnlyText() {
        Encounter encounter = new Encounter();
        encounter.addType().setText("Check-up");
        encounter.addType().setText("Follow-up");

        assertThat(VisitMapper.toVisit(encounter).types())
                .containsExactly(new Visit.Type("Check-up", List.of()), new Visit.Type("Follow-up", List.of()));
    }

    /** As CareBridge writes it if no message has a type (ADR 28). A reason from another system says more. */
    @Test
    void leavesOutATypeThatIsMarkedAsUnknown() {
        String reasons = "http://terminology.hl7.org/CodeSystem/data-absent-reason";
        Encounter encounter = new Encounter();
        encounter.addType().addCoding().setSystem(reasons).setCode("unknown").setDisplay("Unknown");
        assertThat(VisitMapper.toVisit(encounter).types()).isEmpty();

        encounter.addType().addCoding().setSystem(reasons).setDisplay("Masked");
        assertThat(VisitMapper.toVisit(encounter).types())
                .containsExactly(new Visit.Type(null, List.of(new Visit.Code(reasons, null, "Masked"))));
    }

    /** Parsed from JSON, because that is how times arrive from the server. */
    @ParameterizedTest
    @ValueSource(strings = {
            "2026", "2026-12", "2026-12-19", "2026-12-19T08:15:00-05:00", "2026-12-19T13:15:00Z",
            "2026-12-19T13:15:00+00:00", "2026-12-19T08:15:00.120+05:30"})
    void keepsTimesAsWritten(String time) {
        Encounter encounter = CONTEXT.newJsonParser().parseResource(Encounter.class, """
                {"resourceType": "Encounter", "period": {"start": "%1$s", "end": "%1$s"}}""".formatted(time));

        Visit visit = VisitMapper.toVisit(encounter);

        assertThat(visit.start()).isEqualTo(time);
        assertThat(visit.end()).isEqualTo(time);
    }

    @Test
    void includesOnlyVisitNumbers() {
        Encounter encounter = new Encounter();
        encounter.addIdentifier().setSystem("https://github.com/synthetichealth/synthea").setValue("no type");
        addIdentifier(encounter, "AN", VISIT_SYSTEM, "another type");
        addIdentifier(encounter, "VN", VISIT_SYSTEM, null);
        addIdentifier(encounter, "VN", VISIT_SYSTEM, "V9001");
        addIdentifier(encounter, "VN", null, "no system");

        assertThat(VisitMapper.toVisit(encounter).visitNumbers())
                .containsExactly(new Visit.Number(VISIT_SYSTEM, "V9001"), new Visit.Number(null, "no system"));
    }

    private static void addIdentifier(Encounter encounter, String type, String system, String value) {
        encounter.addIdentifier().setSystem(system).setValue(value)
                .getType().addCoding().setSystem(TYPE_SYSTEM).setCode(type);
    }
}
