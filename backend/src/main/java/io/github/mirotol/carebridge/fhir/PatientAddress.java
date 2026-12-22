package io.github.mirotol.carebridge.fhir;

import java.util.List;

/**
 * An address of a patient, ready to be shown.
 *
 * @param use   the FHIR code, such as "home" or "old", or null
 * @param type  the FHIR code "postal", "physical" or "both", or null
 * @param lines as on a letter, from the street to the country. Never empty
 * @param from  the first day or time at which it is valid, as FHIR text that can be partial, or null
 * @param until the last one
 */
public record PatientAddress(String use, String type, List<String> lines, String from, String until) {

    public PatientAddress {
        lines = List.copyOf(lines);
    }
}
