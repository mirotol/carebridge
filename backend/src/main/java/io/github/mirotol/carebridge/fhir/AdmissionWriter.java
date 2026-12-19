package io.github.mirotol.carebridge.fhir;

import static io.github.mirotol.carebridge.fhir.ResourceWriter.identifiedBy;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.AMBIGUOUS_PATIENT;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.AMBIGUOUS_VISIT;

import java.util.List;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.springframework.stereotype.Service;

import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.mapping.AdmissionChanges;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * Writes an admission to the FHIR server: reads what is there, applies the changes, and sends the
 * patient and the visit in one transaction, so that the server never holds half an admission.
 *
 * <p>Writing the same admission again changes nothing, so it is safe to repeat after a timeout, when
 * we cannot know whether the first attempt arrived.
 */
@Service
public class AdmissionWriter {

    private final ResourceWriter resources;

    AdmissionWriter(ResourceWriter resources) {
        this.resources = resources;
    }

    /**
     * Returns the reasons why this admission must not be written, or an empty list once it has been.
     *
     * @throws FhirServerException      if the server gives no usable answer or refuses the admission
     * @throws InvalidResourceException if the result would not be valid FHIR
     */
    public List<MessageIssue> write(AdmissionChanges changes) {
        return resources.repeatAfterConflict(() -> readMergeWrite(changes));
    }

    private List<MessageIssue> readMergeWrite(AdmissionChanges changes) {
        List<Patient> patients = resources.find(Patient.class, Patient.IDENTIFIER, changes.medicalRecordNumber());
        List<Encounter> encounters = resources.find(Encounter.class, Encounter.IDENTIFIER, changes.visitNumber());
        List<MessageIssue> doubts = doubts(changes, patients, encounters);
        if (!doubts.isEmpty()) {
            return doubts;
        }

        var transaction = new Bundle().setType(Bundle.BundleType.TRANSACTION);
        Reference patientReference;
        if (patients.isEmpty()) {
            var patient = new Patient();
            changes.applyTo(patient);
            patientReference = resources.addCreate(
                    transaction, patient, samePerson(patient, changes.medicalRecordNumber()));
        } else {
            Patient patient = patients.getFirst();
            Patient before = patient.copy();
            changes.applyTo(patient);
            resources.addUpdateIfChanged(transaction, before, patient);
            patientReference = new Reference("Patient/" + patient.getIdElement().getIdPart());
        }
        if (encounters.isEmpty()) {
            var encounter = new Encounter();
            changes.applyTo(encounter, patientReference);
            resources.addCreate(transaction, encounter, identifiedBy(changes.visitNumber()));
        } else {
            Encounter encounter = encounters.getFirst();
            Encounter before = encounter.copy();
            changes.applyTo(encounter, before.getSubject());
            resources.addUpdateIfChanged(transaction, before, encounter);
        }
        resources.send(transaction);
        return List.of();
    }

    /** Anything that could put this admission into the wrong person's record. */
    private static List<MessageIssue> doubts(
            AdmissionChanges changes, List<Patient> patients, List<Encounter> encounters) {
        if (patients.size() > 1) {
            return List.of(MessageIssue.error(AMBIGUOUS_PATIENT, "PID-3",
                    "More than one patient has this medical record number"));
        }
        if (encounters.size() > 1) {
            return List.of(MessageIssue.error(AMBIGUOUS_VISIT, "PV1-19", "More than one visit has this visit number"));
        }
        if (!patients.isEmpty() && changes.contradictsBirthDateOf(patients.getFirst())) {
            return List.of(MessageIssue.error(AMBIGUOUS_PATIENT, "PID-7",
                    "The patient with this medical record number has another birth date"));
        }
        if (!encounters.isEmpty() && (patients.isEmpty() || !isVisitOf(patients.getFirst(), encounters.getFirst()))) {
            return List.of(MessageIssue.error(AMBIGUOUS_VISIT, "PV1-19",
                    "The visit with this visit number belongs to another patient"));
        }
        return List.of();
    }

    private static boolean isVisitOf(Patient patient, Encounter encounter) {
        return patient.getIdElement().getIdPart().equals(encounter.getSubject().getReferenceElement().getIdPart());
    }

    /**
     * Includes the birth date. With the record number alone, the server would attach this visit to a
     * patient who was created a moment ago, before we could see that it is somebody else. Now it creates
     * a second patient instead, and the next message for this record number is rejected for review.
     */
    private static String samePerson(Patient patient, AssignedIdentifier recordNumber) {
        return identifiedBy(recordNumber)
                + (patient.hasBirthDate() ? "&birthdate=" + patient.getBirthDateElement().getValueAsString() : "");
    }
}
