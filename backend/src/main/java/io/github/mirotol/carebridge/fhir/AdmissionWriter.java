package io.github.mirotol.carebridge.fhir;

import static io.github.mirotol.carebridge.fhir.ResourceWriter.identifiedBy;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.AMBIGUOUS_VISIT;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.springframework.stereotype.Service;

import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.mapping.AdmissionChanges;
import io.github.mirotol.carebridge.mapping.AdmissionPart;
import io.github.mirotol.carebridge.mapping.VisitChanges;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * Writes a message of the admission system to the FHIR server: reads what is there, applies the changes, and sends
 * the patient and the visit in one transaction, so that the server never holds half of a message.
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
     * Returns what somebody should know. If one of the issues is an error, nothing has been written.
     *
     * @param parts what to write. The others are out of date. What could put the admission into the wrong record is
     *              checked in any case
     * @throws FhirServerException      if the server gives no usable answer or refuses the admission
     * @throws InvalidResourceException if the result would not be valid FHIR
     * @throws UnknownPatientException  if only the visit is to be written, but the patient is not on the server
     * @throws UnknownVisitException    if only the end or the status of the visit is to be written, but the visit is
     *                                  not there
     */
    public List<MessageIssue> write(AdmissionChanges changes, Set<AdmissionPart> parts) {
        return resources.repeatAfterConflict(() -> readMergeWrite(changes, parts, false));
    }

    /**
     * Like {@link #write}, but a birth date that contradicts the known one replaces it. Only for an update that a
     * supervisor has approved (ADR 23). Every other check still applies.
     */
    public List<MessageIssue> writeWithApprovedBirthDate(AdmissionChanges changes, Set<AdmissionPart> parts) {
        return resources.repeatAfterConflict(() -> readMergeWrite(changes, parts, true));
    }

    /** Whether an issue says that the patient has another birth date, which a supervisor can approve for an update. */
    public static boolean isOtherBirthDate(MessageIssue issue) {
        return issue.equals(PatientChecks.OTHER_BIRTH_DATE);
    }

    private List<MessageIssue> readMergeWrite(
            AdmissionChanges changes, Set<AdmissionPart> parts, boolean birthDateApproved) {
        List<Patient> patients = resources.find(Patient.class, Patient.IDENTIFIER, changes.medicalRecordNumber());
        VisitChanges visit = changes.visit();
        List<Encounter> encounters = visit == null
                ? List.of()
                : resources.find(Encounter.class, Encounter.IDENTIFIER, visit.visitNumber());
        List<MessageIssue> doubts = doubts(changes, patients, encounters, birthDateApproved);
        if (!doubts.isEmpty()) {
            return doubts;
        }

        var writes = new PendingWrites();
        Reference patient = parts.contains(AdmissionPart.PATIENT)
                ? addPatient(writes, changes, patients)
                : patients.stream().findFirst().map(AdmissionWriter::referenceTo).orElse(null);
        List<MessageIssue> issues = List.of();
        boolean writesVisit = visit != null && parts.contains(AdmissionPart.VISIT);
        boolean changesVisit = visit != null && (parts.contains(AdmissionPart.END) && visit.saysEnd()
                || parts.contains(AdmissionPart.TAKES_PLACE) && visit.saysWhetherItTakesPlace());
        if (writesVisit && patient == null) {
            // A newer message has written the patient, so somebody has removed them since. This message could
            // only bring back outdated data.
            throw new UnknownPatientException();
        }
        if (!writesVisit && changesVisit && encounters.isEmpty()) {
            // The same for the visit: an end or a status needs one, and the rest of this one is outdated.
            throw new UnknownVisitException();
        }
        // Also if nothing is left to write, because the message can still contradict the visit.
        if (writesVisit || visit != null && !encounters.isEmpty()) {
            issues = addVisit(writes, visit, encounters, patient, parts);
        }
        if (issues.stream().anyMatch(MessageIssue::isError)) {
            return issues;
        }
        resources.send(writes);
        return Stream.concat(issues.stream(), writes.warnings().stream()).toList();
    }

    /** @param known the patient on the server, or nobody */
    private Reference addPatient(PendingWrites writes, AdmissionChanges changes, List<Patient> known) {
        if (known.isEmpty()) {
            var patient = new Patient();
            changes.applyTo(patient).forEach(writes::warn);
            return resources.addCreate(writes, patient, "PID", samePerson(patient, changes.medicalRecordNumber()));
        }
        Patient patient = known.getFirst();
        Patient before = patient.copy();
        changes.applyTo(patient).forEach(writes::warn);
        resources.addUpdateIfChanged(writes, before, patient, "PID");
        return referenceTo(patient);
    }

    private static Reference referenceTo(Patient patient) {
        return new Reference("Patient/" + patient.getIdElement().getIdPart());
    }

    /**
     * @param known the visit on the server, or none
     * @param parts what to write, see {@link VisitChanges#applyTo}
     * @return what somebody should know. If it is an error, nothing was added
     */
    private List<MessageIssue> addVisit(PendingWrites writes, VisitChanges changes, List<Encounter> known,
            Reference patient, Set<AdmissionPart> parts) {
        Encounter encounter = known.isEmpty() ? new Encounter() : known.getFirst();
        Encounter before = encounter.copy();
        List<MessageIssue> issues = changes.applyTo(
                encounter, known.isEmpty() ? patient : before.getSubject(), parts);
        if (issues.stream().anyMatch(MessageIssue::isError)) {
            return issues;
        }
        if (known.isEmpty()) {
            resources.addCreate(writes, encounter, "PV1", identifiedBy(changes.visitNumber()));
        } else {
            resources.addUpdateIfChanged(writes, before, encounter, "PV1");
        }
        return issues;
    }

    /** Anything that could put this admission into the wrong person's record. */
    private static List<MessageIssue> doubts(AdmissionChanges changes, List<Patient> patients,
            List<Encounter> encounters, boolean birthDateApproved) {
        if (patients.size() > 1) {
            return List.of(PatientChecks.SEVERAL_PATIENTS);
        }
        if (encounters.size() > 1) {
            return List.of(MessageIssue.error(AMBIGUOUS_VISIT, "PV1-19", "More than one visit has this visit number"));
        }
        if (!birthDateApproved && !patients.isEmpty() && changes.contradictsBirthDateOf(patients.getFirst())) {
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
