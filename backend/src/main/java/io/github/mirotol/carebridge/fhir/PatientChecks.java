package io.github.mirotol.carebridge.fhir;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.AMBIGUOUS_PATIENT;

import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;

import io.github.mirotol.carebridge.messaging.MessageIssue;

/** What every writer checks, so that nothing ends up in the wrong person's record. */
final class PatientChecks {

    static final MessageIssue SEVERAL_PATIENTS = MessageIssue.error(AMBIGUOUS_PATIENT, "PID-3",
            "More than one patient has this medical record number");

    static final MessageIssue OTHER_BIRTH_DATE = MessageIssue.error(AMBIGUOUS_PATIENT, "PID-7",
            "The patient with this medical record number has another birth date");

    static final MessageIssue VISIT_OF_OTHER_PATIENT = MessageIssue.error(
            MessageIssue.Code.AMBIGUOUS_VISIT, "PV1-19", "The visit with this visit number belongs to another patient");

    private PatientChecks() {
    }

    /** @param subject whom a resource is about. If it does not say, it is not known to be about this patient */
    static boolean isAbout(Patient patient, Reference subject) {
        return patient.getIdElement().getIdPart().equals(subject.getReferenceElement().getIdPart());
    }
}
