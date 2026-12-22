package io.github.mirotol.carebridge.fhir;

import java.util.List;

import ca.uhn.fhir.context.FhirContext;

/**
 * The validators for all unit tests. Each one holds all rules of FHIR and US Core, and together they are too large for
 * every test class to have its own.
 */
final class TestValidators {

    static final FhirContext CONTEXT = FhirContext.forR4();

    /** The one that CareBridge uses. */
    static final ResourceValidator VALIDATOR = new ResourceValidator(CONTEXT);

    /** The current version of US Core. CareBridge does not use it, but what it writes should follow it too. */
    static final ResourceValidator NEWER_US_CORE =
            new ResourceValidator(CONTEXT, "us-core/hl7.fhir.us.core-9.0.0.tgz");

    static final List<ResourceValidator> BOTH = List.of(VALIDATOR, NEWER_US_CORE);

    private TestValidators() {
    }
}
