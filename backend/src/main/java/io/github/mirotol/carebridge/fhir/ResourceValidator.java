package io.github.mirotol.carebridge.fhir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.hl7.fhir.common.hapi.validation.support.CommonCodeSystemsTerminologyService;
import org.hl7.fhir.common.hapi.validation.support.InMemoryTerminologyServerValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.NpmPackageValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.ValidationSupportChain;
import org.hl7.fhir.common.hapi.validation.validator.FhirInstanceValidator;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.utilities.i18n.I18nConstants;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.support.DefaultProfileValidationSupport;
import ca.uhn.fhir.context.support.IValidationSupport;
import ca.uhn.fhir.validation.FhirValidator;
import ca.uhn.fhir.validation.ResultSeverityEnum;
import ca.uhn.fhir.validation.SingleValidationMessage;
import ca.uhn.fhir.validation.ValidationOptions;

/**
 * Checks resources before they are sent, against base FHIR R4 and their US Core profile. The server does not do this
 * by default: it accepts an Encounter without a class, for example.
 *
 * <p>Base FHIR is a must. US Core is not: a resource that breaks only its profile is still good to have, but must not
 * claim to follow it (ADR 27).
 */
@Component
class ResourceValidator {

    /** The version that the US regulation names. */
    private static final String US_CORE = "us-core/hl7.fhir.us.core-6.1.0.tgz";

    /**
     * The validator's warning that a plain text, such as the state of an address, is not in a list that is only
     * <a href="https://hl7.org/fhir/R4/terminologies.html#extensible">extensible</a>. That is allowed. A code that must
     * be from its list has another ID, and so has a coding, which names its own code system.
     */
    private static final String OUTSIDE_OPEN_LIST = I18nConstants.TERMINOLOGY_TX_NOVALID_17;
    /**
     * An error that the validator adds to that warning, because it looks for the text in the code system of the list.
     * On its own it is a real one: a coding has a code that its own code system does not have.
     */
    private static final String UNKNOWN_CODE = I18nConstants.TERMINOLOGY_PASSTHROUGH_TX_MESSAGE;

    private final FhirValidator baseRules;
    private final FhirValidator allRules;

    @Autowired
    ResourceValidator(FhirContext context) {
        this(context, US_CORE);
    }

    /** @param usCorePackage where the official package is on the classpath */
    ResourceValidator(FhirContext context, String usCorePackage) {
        var definitions = new DefaultProfileValidationSupport(context);
        var usCore = new NpmPackageValidationSupport(context);
        try {
            usCore.loadPackageFromClasspath(usCorePackage);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        baseRules = validator(context, definitions);
        allRules = validator(context, definitions, usCore, UsCoreCodeLists.support(context));
    }

    private static FhirValidator validator(FhirContext context, IValidationSupport... definitions) {
        var support = new ValidationSupportChain(definitions);
        support.addValidationSupport(new CommonCodeSystemsTerminologyService(context));
        support.addValidationSupport(new InMemoryTerminologyServerValidationSupport(context));
        var rules = new FhirInstanceValidator(support);
        // Existing patients may claim profiles that we do not have the rules for.
        rules.setErrorForUnknownProfiles(false);
        return context.newValidator().registerValidatorModule(rules);
    }

    /**
     * Checks a resource that is about to be written, and corrects what it says about itself: afterwards it claims its
     * US Core profile in {@code meta.profile} if it follows it, and otherwise not. Claims of other profiles stay as
     * they are.
     *
     * @return where the resource breaks its US Core profile. Empty if it does not, or is not meant to follow one
     * @throws InvalidResourceException if the resource is not valid FHIR
     */
    Optional<String> validate(Resource resource) {
        UsCoreProfile profile = UsCoreProfile.ofType(resource);
        if (profile != null) {
            removeClaim(resource, profile);
        }
        if (!UsCoreProfile.isMeantFor(resource)) {
            requireValidFhir(resource);
            return Optional.empty();
        }
        // The profile repeats the rules of base FHIR, so one pass is enough for a resource that follows it.
        String places = errorsIn(resource, profile);
        if (places.isEmpty()) {
            resource.getMeta().addProfile(profile.url());
            return Optional.empty();
        }
        requireValidFhir(resource);
        return Optional.of(places);
    }

    /**
     * Checks a resource that the FHIR server has changed by itself. If it claims its US Core profile but does not
     * follow it any more, the claim is removed. Nothing else is changed, and base FHIR is no reason to refuse, because
     * the resource is there already.
     *
     * @return where the resource breaks the profile. Empty if there is no claim or if it is true
     */
    Optional<String> removeFalseClaim(Resource resource) {
        UsCoreProfile profile = UsCoreProfile.ofType(resource);
        if (profile == null || !resource.getMeta().hasProfile(profile.url())) {
            return Optional.empty();
        }
        String places = errorsIn(resource, profile);
        if (places.isEmpty()) {
            return Optional.empty();
        }
        removeClaim(resource, profile);
        return Optional.of(places);
    }

    private static void removeClaim(Resource resource, UsCoreProfile profile) {
        resource.getMeta().getProfile().removeIf(claim -> profile.url().equals(claim.getValue()));
    }

    private String errorsIn(Resource resource, UsCoreProfile profile) {
        return errors(allRules, withoutUsCoreClaims(resource), new ValidationOptions().addProfile(profile.url()));
    }

    /**
     * Without the US Core package. With it, the validator would also judge US Core extensions and profiles that
     * somebody else has added, and could stop a message because of them.
     */
    private void requireValidFhir(Resource resource) {
        String places = errors(baseRules, resource, new ValidationOptions());
        if (!places.isEmpty()) {
            throw new InvalidResourceException("The resource is not valid FHIR R4 at " + places);
        }
    }

    /** The validator also checks every profile that a resource claims, but here only ours counts. */
    private static Resource withoutUsCoreClaims(Resource resource) {
        Resource copy = resource.copy();
        copy.getMeta().getProfile()
                .removeIf(claim -> claim.hasValue() && claim.getValue().startsWith(UsCoreProfile.GUIDE));
        return copy;
    }

    /** Reports only where the problems are, because the validator's own texts can quote patient data. */
    private static String errors(FhirValidator rules, Resource resource, ValidationOptions options) {
        List<SingleValidationMessage> messages = rules.validateWithResult(resource, options).getMessages();
        Set<String> outsideOpenList = messages.stream()
                .filter(message -> OUTSIDE_OPEN_LIST.equals(message.getMessageId()))
                .map(SingleValidationMessage::getLocationString)
                .collect(Collectors.toSet());
        return messages.stream()
                .filter(message -> message.getSeverity().compareTo(ResultSeverityEnum.ERROR) >= 0)
                .filter(message -> !(UNKNOWN_CODE.equals(message.getMessageId())
                        && outsideOpenList.contains(message.getLocationString())))
                .map(SingleValidationMessage::getLocationString)
                .distinct()
                .collect(Collectors.joining(", "));
    }
}
