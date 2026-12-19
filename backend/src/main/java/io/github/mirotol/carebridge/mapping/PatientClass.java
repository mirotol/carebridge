package io.github.mirotol.carebridge.mapping;

import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Encounter.EncounterStatus;

/** What PV1-2 says about a visit. One HL7 v2 code decides two FHIR fields. */
record PatientClass(Coding encounterClass, EncounterStatus status) {
}
