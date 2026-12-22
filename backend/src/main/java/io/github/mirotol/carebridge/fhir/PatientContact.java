package io.github.mirotol.carebridge.fhir;

/**
 * A phone number, an email address or something else by which a patient can be reached.
 *
 * @param system the FHIR code, such as "phone" or "email", or null if another system left it out
 * @param use    the FHIR code, such as "home", "mobile" or "old", or null
 * @param from   the first day or time at which it is valid, as FHIR text that can be partial, or null
 * @param until  the last one
 */
public record PatientContact(String system, String use, String value, String from, String until) {
}
