package io.github.mirotol.carebridge.mapping;

import java.util.List;

import org.hl7.fhir.r4.model.Address;
import org.hl7.fhir.r4.model.ContactPoint;
import org.hl7.fhir.r4.model.Patient;

import io.github.mirotol.carebridge.hl7.FieldValue;

/**
 * What a message changes about where a patient can be reached, in FHIR terms. Each field changes only the entries that
 * came from it (ADR 29).
 */
record ContactChanges(
        FieldValue<List<Address>> addresses,
        FieldValue<List<ContactPoint>> homeContacts,
        FieldValue<List<ContactPoint>> workContacts) {

    static final String ADDRESSES = "PID-11";
    static final String HOME_CONTACTS = "PID-13";
    static final String WORK_CONTACTS = "PID-14";

    void applyTo(Patient patient) {
        SourceField.apply(patient.getAddress(), ADDRESSES, addresses);
        SourceField.apply(patient.getTelecom(), HOME_CONTACTS, homeContacts);
        SourceField.apply(patient.getTelecom(), WORK_CONTACTS, workContacts);
    }
}
