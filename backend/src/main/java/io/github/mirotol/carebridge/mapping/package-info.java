/**
 * Turns what an HL7 v2 message says into FHIR. Pure functions: no Spring, no database and no network,
 * so every rule can be tested on its own. Follows HL7's v2-to-FHIR guide,
 * https://hl7.org/fhir/uv/v2mappings/
 */
package io.github.mirotol.carebridge.mapping;
