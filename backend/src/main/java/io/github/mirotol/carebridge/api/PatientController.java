package io.github.mirotol.carebridge.api;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import io.github.mirotol.carebridge.fhir.LabReportDirectory;
import io.github.mirotol.carebridge.fhir.LabReports;
import io.github.mirotol.carebridge.fhir.PatientDetails;
import io.github.mirotol.carebridge.fhir.PatientDirectory;
import io.github.mirotol.carebridge.fhir.PatientIdentifier;
import io.github.mirotol.carebridge.fhir.PatientMatches;

/** Every answer contains patient data, so no browser or proxy may keep a copy. */
@RestController
class PatientController {

    private final PatientDirectory patients;
    private final LabReportDirectory labReports;

    PatientController(PatientDirectory patients, LabReportDirectory labReports) {
        this.patients = patients;
        this.labReports = labReports;
    }

    @GetMapping(path = "/api/patients", params = {"family", "!identifier"})
    ResponseEntity<PatientMatches> findByFamilyName(@RequestParam String family) {
        if (family.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The family name is empty");
        }
        return neverCached(patients.findByFamilyName(family));
    }

    @GetMapping(path = "/api/patients", params = {"identifier", "!family"})
    ResponseEntity<PatientMatches> findByIdentifier(@RequestParam String identifier) {
        PatientIdentifier parsed;
        try {
            parsed = PatientIdentifier.parse(identifier);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The identifier must be system|value", e);
        }
        return neverCached(patients.findByIdentifier(parsed));
    }

    /** @param id the FHIR server's own ID, as in the search results, not a medical record number */
    @GetMapping("/api/patients/{id}")
    ResponseEntity<PatientDetails> find(@PathVariable String id) {
        return patients.find(id)
                .map(PatientController::neverCached)
                .orElseThrow(PatientController::unknownPatient);
    }

    /** Separate from the patient, so that the visits can be seen if the lab results cannot be loaded. */
    @GetMapping("/api/patients/{id}/lab-reports")
    ResponseEntity<LabReports> findLabReports(@PathVariable String id) {
        return labReports.findByPatient(id)
                .map(PatientController::neverCached)
                .orElseThrow(PatientController::unknownPatient);
    }

    private static ResponseStatusException unknownPatient() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "No patient has this ID");
    }

    private static <T> ResponseEntity<T> neverCached(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
