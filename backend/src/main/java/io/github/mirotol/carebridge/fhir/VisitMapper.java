package io.github.mirotol.carebridge.fhir;

import java.util.List;

import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Identifier;

import io.github.mirotol.carebridge.mapping.MissingValues;

final class VisitMapper {

    private static final String VISIT_NUMBER = "VN";

    private VisitMapper() {
    }

    static Visit toVisit(Encounter encounter) {
        return new Visit(
                encounter.getIdElement().getIdPart(),
                visitNumbers(encounter),
                encounter.getStatusElement().getValueAsString(),
                encounter.hasClass_() ? toCode(encounter.getClass_()) : null,
                encounter.getType().stream()
                        .filter(type -> !MissingValues.isUnknown(type)).map(VisitMapper::toType).toList(),
                // The text as the server sent it. A Java date would lose the offset and the precision.
                encounter.getPeriod().getStartElement().getValueAsString(),
                encounter.getPeriod().getEndElement().getValueAsString());
    }

    /** Other identifiers, such as the ID that a visit had in an earlier system, would be misleading here. */
    private static List<Visit.Number> visitNumbers(Encounter encounter) {
        return encounter.getIdentifier().stream()
                .filter(identifier ->
                        identifier.getType().hasCoding(PatientSummaryMapper.IDENTIFIER_TYPE, VISIT_NUMBER))
                .filter(Identifier::hasValue)
                .map(identifier -> new Visit.Number(identifier.getSystem(), identifier.getValue()))
                .toList();
    }

    private static Visit.Type toType(CodeableConcept type) {
        return new Visit.Type(type.getText(), type.getCoding().stream().map(VisitMapper::toCode).toList());
    }

    private static Visit.Code toCode(Coding coding) {
        return new Visit.Code(coding.getSystem(), coding.getCode(), coding.getDisplay());
    }
}
