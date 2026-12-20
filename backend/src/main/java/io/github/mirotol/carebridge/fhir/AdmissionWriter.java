package io.github.mirotol.carebridge.fhir;

import static io.github.mirotol.carebridge.fhir.ResourceWriter.identifiedBy;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.AMBIGUOUS_VISIT;

import java.util.List;
import java.util.Set;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.springframework.stereotype.Service;

import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.mapping.AdmissionChanges;
import io.github.mirotol.carebridge.mapping.AdmissionPart;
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
     * @param parts what to write. The others are out of date. What could put the admission into the wrong record is
     *              checked in any case
     * @throws FhirServerException      if the server gives no usable answer or refuses the admission
     * @throws InvalidResourceException if the result would not be valid FHIR
     * @throws UnknownPatientException  if only the visit is to be written, but the patient is not on the server
     */
    public List<MessageIssue> write(AdmissionChanges changes, Set<AdmissionPart> parts) {
        return resources.repeatAfterConflict(() -> readMergeWrite(changes, parts));
    }

    private List<MessageIssue> readMergeWrite(AdmissionChanges changes, Set<AdmissionPart> parts) {
        List<Patient> patients = resources.find(Patient.class, Patient.IDENTIFIER, changes.medicalRecordNumber());
        List<Encounter> encounters = resources.find(Encounter.class, Encounter.IDENTIFIER, changes.visitNumber());
        List<MessageIssue> doubts = doubts(changes, patients, encounters);
        if (!doubts.isEmpty()) {
            return doubts;
        }

        var transaction = new Bundle().setType(Bundle.BundleType.TRANSACTION);
        Reference patient = parts.contains(AdmissionPart.PATIENT)
                ? addPatient(transaction, changes, patients)
                : patients.stream().findFirst().map(AdmissionWriter::referenceTo).orElse(null);
        if (parts.contains(AdmissionPart.VISIT)) {
            if (patient == null) {
                // A newer message has written the patient, so somebody has removed them since. This message could
                // only bring back outdated data.
                throw new UnknownPatientException();
            }
            addVisit(transaction, changes, encounters, patient);
        }
        resources.send(transaction);
        return List.of();
    }

    /** @param known the patient on the server, or nobody */
    private Reference addPatient(Bundle transaction, AdmissionChanges changes, List<Patient> known) {
        if (known.isEmpty()) {
            var patient = new Patient();
            changes.applyTo(patient);
            return resources.addCreate(transaction, patient, samePerson(patient, changes.medicalRecordNumber()));
        }
        Patient patient = known.getFirst();
        Patient before = patient.copy();
        changes.applyTo(patient);
        resources.addUpdateIfChanged(transaction, before, patient);
        return referenceTo(patient);
    }

    private static Reference referenceTo(Patient patient) {
        return new Reference("Patient/" + patient.getIdElement().getIdPart());
    }

    /** @param known the visit on the server, or none */
    private void addVisit(Bundle transaction, AdmissionChanges changes, List<Encounter> known, Reference patient) {
        if (known.isEmpty()) {
            var encounter = new Encounter();
            changes.applyTo(encounter, patient);
            resources.addCreate(transaction, encounter, identifiedBy(changes.visitNumber()));
            return;
        }
        Encounter encounter = known.getFirst();
        Encounter before = encounter.copy();
        changes.applyTo(encounter, before.getSubject());
        resources.addUpdateIfChanged(transaction, before, encounter);
    }

    /** Anything that could put this admission into the wrong person's record. */
    private static List<MessageIssue> doubts(
            AdmissionChanges changes, List<Patient> patients, List<Encounter> encounters) {
        if (patients.size() > 1) {
            return List.of(PatientChecks.SEVERAL_PATIENTS);
        }
        if (encounters.size() > 1) {
            return List.of(MessageIssue.error(AMBIGUOUS_VISIT, "PV1-19", "More than one visit has this visit number"));
        }
        if (!patients.isEmpty() && changes.contradictsBirthDateOf(patients.getFirst())) {
            return List.of(PatientChecks.OTHER_BIRTH_DATE);
        }
        if (!encounters.isEmpty() && (patients.isEmpty()
                || !PatientChecks.isAbout(patients.getFirst(), encounters.getFirst().getSubject()))) {
            return List.of(PatientChecks.VISIT_OF_OTHER_PATIENT);
        }
        return List.of();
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
