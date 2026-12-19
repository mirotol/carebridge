package io.github.mirotol.carebridge.api;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import io.github.mirotol.carebridge.fhir.PatientDirectory;
import io.github.mirotol.carebridge.fhir.PatientIdentifier;
import io.github.mirotol.carebridge.fhir.PatientSummary;

@RestController
class PatientController {

    private final PatientDirectory patients;

    PatientController(PatientDirectory patients) {
        this.patients = patients;
    }

    @GetMapping(path = "/api/patients", params = {"family", "!identifier"})
    List<PatientSummary> findByFamilyName(@RequestParam String family) {
        if (family.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The family name is empty");
        }
        return patients.findByFamilyName(family);
    }

    @GetMapping(path = "/api/patients", params = {"identifier", "!family"})
    List<PatientSummary> findByIdentifier(@RequestParam String identifier) {
        PatientIdentifier parsed;
        try {
            parsed = PatientIdentifier.parse(identifier);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The identifier must be system|value", e);
        }
        return patients.findByIdentifier(parsed);
    }
}
