package io.github.mirotol.carebridge.fhir;

import java.util.stream.Collectors;

import org.hl7.fhir.common.hapi.validation.support.CommonCodeSystemsTerminologyService;
import org.hl7.fhir.common.hapi.validation.support.InMemoryTerminologyServerValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.ValidationSupportChain;
import org.hl7.fhir.common.hapi.validation.validator.FhirInstanceValidator;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.stereotype.Component;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.support.DefaultProfileValidationSupport;
import ca.uhn.fhir.validation.FhirValidator;
import ca.uhn.fhir.validation.ResultSeverityEnum;

/**
 * Checks resources against base FHIR R4 before they are sent. The server does not do this by default:
 * it accepts an Encounter without a class, for example.
 */
@Component
class ResourceValidator {

    private final FhirValidator validator;

    ResourceValidator(FhirContext context) {
        var rules = new FhirInstanceValidator(new ValidationSupportChain(
                new DefaultProfileValidationSupport(context),
                new CommonCodeSystemsTerminologyService(context),
                new InMemoryTerminologyServerValidationSupport(context)));
        // Existing patients may claim profiles, such as US Core, that we do not have the rules for.
        rules.setErrorForUnknownProfiles(false);
        validator = context.newValidator().registerValidatorModule(rules);
    }

    /** Reports only where the problem is, because the validator's own texts can quote patient data. */
    void requireValid(Resource resource) {
        String places = validator.validateWithResult(resource).getMessages().stream()
                .filter(message -> message.getSeverity().compareTo(ResultSeverityEnum.ERROR) >= 0)
                .map(message -> message.getLocationString())
                .distinct()
                .collect(Collectors.joining(", "));
        if (!places.isEmpty()) {
            throw new InvalidResourceException("The resource is not valid FHIR R4 at " + places);
        }
    }
}
