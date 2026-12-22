package io.github.mirotol.carebridge.hl7;

import static io.github.mirotol.carebridge.hl7.Fields.DELETED;
import static io.github.mirotol.carebridge.hl7.Fields.value;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.AMBIGUOUS_PATIENT;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.MISSING_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNKNOWN_AUTHORITY;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import ca.uhn.hl7v2.HL7Exception;
import ca.uhn.hl7v2.model.v251.datatype.CX;
import ca.uhn.hl7v2.model.v251.datatype.XPN;
import ca.uhn.hl7v2.model.v251.segment.PID;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/** Reads the PID segment, which says whom a message is about. It is the same in every kind of message. */
final class PatientReader {

    private static final String MEDICAL_RECORD_NUMBER = "MR";
    private static final String LEGAL_NAME = "L";
    private static final PersonName NO_NAME = new PersonName(null, null, null, null, null);

    private PatientReader() {
    }

    /** @return null if there is an issue */
    static AssignedIdentifier readMedicalRecordNumber(
            PID patient, Hl7Properties.Source source, List<MessageIssue> issues) throws HL7Exception {
        // The library accepts a message without this segment, so its absence is checked here.
        if (patient.isEmpty()) {
            issues.add(MessageIssue.error(MISSING_VALUE, "PID", "The patient segment is missing"));
            return null;
        }
        return chooseMedicalRecordNumber(patient.getPatientIdentifierList(), "PID-3", source, issues);
    }

    /**
     * Picks the one record number that we can trace to a known authority. Numbers from other
     * authorities are ignored, but two known ones mean we cannot tell which patient this is.
     *
     * @param location the field with the identifiers
     * @return null if there is an issue
     */
    static AssignedIdentifier chooseMedicalRecordNumber(
            CX[] identifiers, String location, Hl7Properties.Source source, List<MessageIssue> issues) {
        List<CX> recordNumbers = Arrays.stream(identifiers)
                .filter(identifier ->
                        MEDICAL_RECORD_NUMBER.equals(value(identifier.getIdentifierTypeCode().getValue())))
                .filter(identifier -> value(identifier.getIDNumber().getValue()) != null)
                .toList();
        if (recordNumbers.isEmpty()) {
            issues.add(MessageIssue.error(MISSING_VALUE, location,
                    "There is no medical record number (an identifier of type MR)"));
            return null;
        }
        List<AssignedIdentifier> known = recordNumbers.stream()
                .map(identifier -> Fields.assigned(identifier, source.mrnSystems()))
                .flatMap(Optional::stream)
                .distinct()
                .toList();
        if (known.isEmpty()) {
            issues.add(MessageIssue.error(UNKNOWN_AUTHORITY, location,
                    "The medical record number has no assigning authority that is configured for this source"));
            return null;
        }
        if (known.size() > 1) {
            issues.add(MessageIssue.error(AMBIGUOUS_PATIENT, location,
                    "There are several different medical record numbers from configured authorities"));
            return null;
        }
        return known.getFirst();
    }

    /** Uses the legal name, or else one without a type. Aliases and maiden names are not read yet. */
    static FieldValue<PersonName> readName(PID patient) {
        XPN[] names = patient.getPatientName();
        return Arrays.stream(names).filter(name -> LEGAL_NAME.equals(value(name.getNameTypeCode().getValue())))
                .findFirst()
                .or(() -> Arrays.stream(names).filter(name -> value(name.getNameTypeCode().getValue()) == null)
                        .findFirst())
                .map(PatientReader::toPersonName)
                .orElseGet(FieldValue.Absent::new);
    }

    static FieldValue<String> readBirthDate(PID patient) {
        return FieldValue.of(patient.getDateTimeOfBirth().getTime().getValue());
    }

    private static FieldValue<PersonName> toPersonName(XPN name) {
        String family = name.getFamilyName().getSurname().getValue();
        var parts = new PersonName(
                value(family),
                value(name.getGivenName().getValue()),
                value(name.getSecondAndFurtherGivenNamesOrInitialsThereof().getValue()),
                value(name.getSuffixEgJRorIII().getValue()),
                value(name.getPrefixEgDR().getValue()));
        if (!parts.equals(NO_NAME)) {
            return new FieldValue.Present<>(parts);
        }
        return DELETED.equals(family) ? new FieldValue.Deleted<>() : new FieldValue.Absent<>();
    }
}
