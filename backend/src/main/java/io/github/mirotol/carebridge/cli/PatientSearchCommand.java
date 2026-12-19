package io.github.mirotol.carebridge.cli;

import java.io.PrintStream;
import java.util.List;
import java.util.stream.Collectors;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.stereotype.Component;

import io.github.mirotol.carebridge.fhir.FhirServerException;
import io.github.mirotol.carebridge.fhir.PatientDirectory;
import io.github.mirotol.carebridge.fhir.PatientIdentifier;
import io.github.mirotol.carebridge.fhir.PatientSummary;

/** Searches patients from the command line. The HTTP API replaces this in a later milestone. */
@Component
class PatientSearchCommand implements ApplicationRunner, ExitCodeGenerator {

    private static final String USAGE = "Usage: --family=<name> or --identifier=<system|value>";

    private final PatientDirectory patients;
    private int exitCode;

    PatientSearchCommand(PatientDirectory patients) {
        this.patients = patients;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        exitCode = search(arguments, System.out, System.err);
    }

    @Override
    public int getExitCode() {
        return exitCode;
    }

    int search(ApplicationArguments arguments, PrintStream out, PrintStream err) {
        String family = option(arguments, "family");
        String identifier = option(arguments, "identifier");
        if ((family == null) == (identifier == null)) {
            err.println(USAGE);
            return 2;
        }
        try {
            List<PatientSummary> found = family != null
                    ? patients.findByFamilyName(family)
                    : patients.findByIdentifier(PatientIdentifier.parse(identifier));
            found.forEach(patient -> out.println(describe(patient)));
            out.println(found.size() + " patient(s) found");
            return 0;
        } catch (IllegalArgumentException e) {
            err.println(e.getMessage());
            return 2;
        } catch (FhirServerException e) {
            err.println(e.getMessage());
            return 1;
        }
    }

    private static String option(ApplicationArguments arguments, String name) {
        List<String> values = arguments.getOptionValues(name);
        return values == null || values.isEmpty() || values.getFirst().isBlank() ? null : values.getFirst();
    }

    private static String describe(PatientSummary patient) {
        String recordNumbers = patient.medicalRecordNumbers().stream()
                .map(PatientIdentifier::toString)
                .collect(Collectors.joining(", "));
        return "Patient/%s  %s  born %s  %s  MRN %s".formatted(
                patient.resourceId(),
                orUnknown(patient.name()),
                orUnknown(patient.birthDate()),
                orUnknown(patient.gender()),
                recordNumbers.isEmpty() ? "none" : recordNumbers);
    }

    private static String orUnknown(String value) {
        return value == null ? "unknown" : value;
    }
}
