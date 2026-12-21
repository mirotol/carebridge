package io.github.mirotol.carebridge.api;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import io.github.mirotol.carebridge.audit.Actor;
import io.github.mirotol.carebridge.audit.AuditEvent;
import io.github.mirotol.carebridge.audit.AuditRecord;
import io.github.mirotol.carebridge.audit.AuditTrail;
import io.github.mirotol.carebridge.audit.SearchField;
import io.github.mirotol.carebridge.fhir.LabReportDirectory;
import io.github.mirotol.carebridge.fhir.LabReports;
import io.github.mirotol.carebridge.fhir.PatientDetails;
import io.github.mirotol.carebridge.fhir.PatientDirectory;
import io.github.mirotol.carebridge.fhir.PatientIdentifier;
import io.github.mirotol.carebridge.fhir.PatientMatches;

/**
 * Every answer contains patient data, so no browser or proxy may keep a copy. Each is shown only once it is in the
 * audit trail: if that fails, the request fails, and nobody sees data without a record of it.
 */
@RestController
class PatientController {

    private final PatientDirectory patients;
    private final LabReportDirectory labReports;
    private final AuditTrail audit;

    PatientController(PatientDirectory patients, LabReportDirectory labReports, AuditTrail audit) {
        this.patients = patients;
        this.labReports = labReports;
        this.audit = audit;
    }

    @GetMapping(path = "/api/patients", params = {"family", "!identifier"})
    ResponseEntity<PatientMatches> findByFamilyName(@RequestParam String family, Actor actor) {
        if (family.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The family name is empty");
        }
        return recorded(actor, SearchField.FAMILY_NAME, patients.findByFamilyName(family));
    }

    @GetMapping(path = "/api/patients", params = {"identifier", "!family"})
    ResponseEntity<PatientMatches> findByIdentifier(@RequestParam String identifier, Actor actor) {
        PatientIdentifier parsed;
        try {
            parsed = PatientIdentifier.parse(identifier);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The identifier must be system|value", e);
        }
        return recorded(actor, SearchField.RECORD_NUMBER, patients.findByIdentifier(parsed));
    }

    /** @param id the FHIR server's own ID, as in the search results, not a medical record number */
    @GetMapping("/api/patients/{id}")
    ResponseEntity<PatientDetails> find(@PathVariable String id, Actor actor) {
        PatientDetails found = patients.find(id).orElseThrow(PatientController::unknownPatient);
        audit.record(AuditRecord.aboutPatient(AuditEvent.PATIENT_VIEWED, actor, id));
        return neverCached(found);
    }

    /** Separate from the patient, so that the visits can be seen if the lab results cannot be loaded. */
    @GetMapping("/api/patients/{id}/lab-reports")
    ResponseEntity<LabReports> findLabReports(@PathVariable String id, Actor actor) {
        LabReports found = labReports.findByPatient(id).orElseThrow(PatientController::unknownPatient);
        audit.record(AuditRecord.aboutPatient(AuditEvent.LAB_REPORTS_VIEWED, actor, id));
        return neverCached(found);
    }

    /** By which field, and how many were found. Never the name or number that was searched for. */
    private ResponseEntity<PatientMatches> recorded(Actor actor, SearchField field, PatientMatches matches) {
        audit.record(AuditRecord.patientSearch(actor, field, matches.patients().size(), matches.hasMore()));
        return neverCached(matches);
    }

    private static ResponseStatusException unknownPatient() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "No patient has this ID");
    }

    private static <T> ResponseEntity<T> neverCached(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
