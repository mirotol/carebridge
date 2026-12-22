package io.github.mirotol.carebridge.fhir;

import java.util.Collection;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Stream;

import org.hl7.fhir.common.hapi.validation.support.PrePopulatedValidationSupport;
import org.hl7.fhir.r4.model.CodeSystem;
import org.hl7.fhir.r4.model.CodeSystem.CodeSystemContentMode;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Enumerations.PublicationStatus;
import org.hl7.fhir.r4.model.ValueSet;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.support.IValidationSupport;
import io.github.mirotol.carebridge.terminology.RaceAndEthnicityCodes;
import io.github.mirotol.carebridge.terminology.RaceAndEthnicityCodes.Concept;

/**
 * The lists of codes for race, ethnicity and birth sex that US Core demands, but that its package only refers to. The
 * US National Library of Medicine publishes them. Without them, the validator refuses right codes (6.1.0) or accepts
 * wrong ones (9.0.0).
 *
 * <p>The codes come from HL7, because the licence of the Library does not clearly allow a copy. A test compares each
 * list with the checksum of the official one (ADR 30).
 */
final class UsCoreCodeLists {

    private static final String LIBRARY = "http://cts.nlm.nih.gov/fhir/ValueSet/";
    private static final String NULL_FLAVOR = "http://terminology.hl7.org/CodeSystem/v3-NullFlavor";
    private static final String SEX = "http://terminology.hl7.org/CodeSystem/v3-AdministrativeGender";
    private static final String ABSENT_REASON = "http://terminology.hl7.org/CodeSystem/data-absent-reason";

    private static final Coding OTHER_RACE = new Coding(RaceAndEthnicityCodes.SYSTEM, "2131-1", null);
    private static final List<Coding> UNKNOWN =
            List.of(new Coding(NULL_FLAVOR, "ASKU", null), new Coding(NULL_FLAVOR, "UNK", null));
    private static final List<Coding> OTHER = List.of(new Coding(NULL_FLAVOR, "OTH", null));
    private static final List<Coding> MALE_AND_FEMALE = List.of(new Coding(SEX, "F", null), new Coding(SEX, "M", null));
    private static final List<Coding> DECLINED = List.of(new Coding(ABSENT_REASON, "asked-declined", null));

    private UsCoreCodeLists() {
    }

    static IValidationSupport support(FhirContext context) {
        var support = new PrePopulatedValidationSupport(context);
        support.addCodeSystem(codeSystem());
        lists().forEach(support::addValueSet);
        return support;
    }

    /**
     * A fragment, because the two concepts above all others, "race" and "ethnicity", are not in it. A code that is not
     * in here then costs the claim only where one of the lists below demands another one.
     */
    private static CodeSystem codeSystem() {
        var codes = new CodeSystem().setUrl(RaceAndEthnicityCodes.SYSTEM).setStatus(PublicationStatus.ACTIVE)
                .setCaseSensitive(true).setContent(CodeSystemContentMode.FRAGMENT);
        Stream.of(RaceAndEthnicityCodes.races(), RaceAndEthnicityCodes.ethnicities()).flatMap(Collection::stream)
                .forEach(concept -> codes.addConcept().setCode(concept.code()).setDisplay(concept.display()));
        return codes;
    }

    static List<ValueSet> lists() {
        List<Coding> races = codings(RaceAndEthnicityCodes.races(), race -> true);
        List<Coding> raceCategories = codings(RaceAndEthnicityCodes.races(), Concept::category);
        List<Coding> ethnicityCategories = codings(RaceAndEthnicityCodes.ethnicities(), Concept::category);
        List<Coding> ethnicityDetails = codings(RaceAndEthnicityCodes.ethnicities(), concept -> !concept.category());
        return List.of(
                // US Core 6.1.0 puts its lists together from these.
                list("2.16.840.1.114222.4.11.836", raceCategories),
                list("2.16.840.1.113883.1.11.14914", races),
                list("2.16.840.1.113883.3.2074.1.1.3",
                        raceCategories.stream().filter(race -> !race.equalsDeep(OTHER_RACE)).toList()),
                list("2.16.840.1.114222.4.11.837", ethnicityCategories),
                list("2.16.840.1.114222.4.11.877", ethnicityDetails),
                list("2.16.840.1.113762.1.4.1", MALE_AND_FEMALE),
                list("2.16.840.1.113762.1.4.1021.102", UNKNOWN),
                list("2.16.840.1.113762.1.4.1021.103", UNKNOWN, OTHER),
                // US Core 9.0.0 refers to these. Only the tests use it.
                list("2.16.840.1.113883.4.642.2.575", raceCategories, UNKNOWN, DECLINED),
                list("2.16.840.1.113762.1.4.1267.25", races, UNKNOWN, DECLINED),
                list("2.16.840.1.113883.4.642.40.2.48.3", ethnicityCategories, UNKNOWN, DECLINED),
                list("2.16.840.1.113883.4.642.40.2.48.1", ethnicityDetails, UNKNOWN, OTHER, DECLINED),
                list("2.16.840.1.113762.1.4.1021.24", MALE_AND_FEMALE, UNKNOWN, OTHER, DECLINED));
    }

    private static List<Coding> codings(Collection<Concept> concepts, Predicate<Concept> wanted) {
        return concepts.stream().filter(wanted)
                .map(concept -> new Coding(RaceAndEthnicityCodes.SYSTEM, concept.code(), null)).toList();
    }

    @SafeVarargs
    private static ValueSet list(String id, List<Coding>... parts) {
        var list = new ValueSet().setUrl(LIBRARY + id).setStatus(PublicationStatus.ACTIVE);
        for (List<Coding> part : parts) {
            // Each part is from one code system.
            var include = list.getCompose().addInclude().setSystem(part.getFirst().getSystem());
            part.forEach(coding -> include.addConcept().setCode(coding.getCode()));
        }
        return list;
    }
}
