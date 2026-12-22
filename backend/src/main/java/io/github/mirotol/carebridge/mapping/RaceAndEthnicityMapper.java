package io.github.mirotol.carebridge.mapping;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.INVALID_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNKNOWN_CODE;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.StringType;

import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.hl7.RaceAndEthnicity;
import io.github.mirotol.carebridge.hl7.RaceOrEthnicity;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.terminology.RaceAndEthnicityCodes;
import io.github.mirotol.carebridge.terminology.RaceAndEthnicityCodes.Concept;

/**
 * Maps PID-10 and PID-22 to the extensions of US Core. Nothing here can stop a message, and no warning says what the
 * race or ethnicity is.
 *
 * <p>The v2-to-FHIR guide has no map for the codes. It only says that a country should use an extension of its own,
 * such as those of US Core.
 *
 * @see <a href="https://hl7.org/fhir/uv/v2mappings/ConceptMap-segment-pid-to-patient.html">official map of PID</a>
 */
final class RaceAndEthnicityMapper {

    /** The name of the CDC's list in a message, from HL7 table 0396. */
    private static final String CDC = "CDCREC";
    private static final String OTHER_RACE = "2131-1";
    private static final String HISPANIC_OR_LATINO = "2135-2";
    private static final String NOT_HISPANIC_OR_LATINO = "2186-5";

    /** US Core 6.1.0 allows five categories for the race, and 9.0.0 six. */
    private static final int MOST_RACE_CATEGORIES = 5;

    /** US Core has this code in its lists, for somebody whose ethnicity is not known. */
    private static final Meaning UNKNOWN =
            new Meaning("http://terminology.hl7.org/CodeSystem/v3-NullFlavor", "UNK", "unknown", true);

    /** @param category whether US Core has it among the categories, and not among the details */
    private record Meaning(String system, String code, String display, boolean category) {

        static Meaning of(Concept concept) {
            return new Meaning(
                    RaceAndEthnicityCodes.SYSTEM, concept.code(), concept.display(), concept.category());
        }

        Meaning asDetail() {
            return new Meaning(system, code, display, false);
        }

        Coding coding() {
            return new Coding(system, code, display);
        }
    }

    /** All that the values of a field say, without repetitions. There is a text for every code. */
    private record Found(List<Meaning> codes, List<String> texts) {
    }

    private interface Table {

        /** @param codeSystem what the message calls the list, or null if it does not say */
        Optional<Meaning> find(String codeSystem, String code);
    }

    private RaceAndEthnicityMapper() {
    }

    static RaceAndEthnicityChanges toChanges(RaceAndEthnicity sent, List<MessageIssue> issues) {
        return new RaceAndEthnicityChanges(
                map(sent.races(), RaceAndEthnicityMapper::race, "PID-10", issues,
                        found -> toExtension(RaceAndEthnicityChanges.RACE, withinLimit(found))),
                map(sent.ethnicities(), RaceAndEthnicityMapper::ethnicity, "PID-22", issues,
                        found -> toExtension(RaceAndEthnicityChanges.ETHNICITY, withoutContradiction(found, issues))));
    }

    /** If nothing in the field can be used, it counts as not sent, so that what is known stays. */
    private static FieldValue<Extension> map(FieldValue<List<RaceOrEthnicity>> field, Table table, String location,
            List<MessageIssue> issues, Function<Found, Extension> result) {
        return switch (field) {
            case FieldValue.Absent<List<RaceOrEthnicity>>() -> new FieldValue.Absent<>();
            case FieldValue.Deleted<List<RaceOrEthnicity>>() -> new FieldValue.Deleted<>();
            case FieldValue.Present<List<RaceOrEthnicity>>(var values) -> {
                Found found = find(values, table, location, issues);
                yield found.texts().isEmpty()
                        ? new FieldValue.Absent<>()
                        : new FieldValue.Present<>(result.apply(found));
            }
        };
    }

    private static Found find(
            List<RaceOrEthnicity> values, Table table, String location, List<MessageIssue> issues) {
        var codes = new LinkedHashSet<Meaning>();
        var texts = new LinkedHashSet<String>();
        // Once for each field, however many of its values have the same problem.
        var warnings = new LinkedHashSet<MessageIssue>();
        for (RaceOrEthnicity value : values) {
            // Two codes in one value mean the same, so it is enough to know one of them.
            List<Meaning> known = value.codes().stream().filter(code -> code.code() != null)
                    .flatMap(code -> table.find(code.codeSystem(), code.code()).stream()).toList();
            String text = value.codes().stream().map(RaceOrEthnicity.Code::text).filter(Objects::nonNull).findFirst()
                    .orElseGet(() -> known.isEmpty() ? null : known.getFirst().display());
            if (value.cut()) {
                warnings.add(MessageIssue.warning(INVALID_VALUE, location, "A value contains a subcomponent separator "
                        + "where there must be none. The code or text that has it was not used"));
            }
            if (known.isEmpty() && value.codes().stream().anyMatch(code -> code.code() != null)) {
                warnings.add(MessageIssue.warning(UNKNOWN_CODE, location, text == null
                        ? "A code is not in a list that CareBridge knows, and it has no text, so it was not used"
                        : "A code is not in a list that CareBridge knows, so only its text was used"));
            } else if (text == null && !value.cut()) {
                warnings.add(MessageIssue.warning(INVALID_VALUE, location,
                        "A value has neither a code nor a text, so it was not used"));
            }
            codes.addAll(known);
            if (text != null) {
                texts.add(text);
            }
        }
        issues.addAll(warnings);
        return new Found(List.copyOf(codes), List.copyOf(texts));
    }

    /**
     * Only all six codes of HL7 table 0005 together are too many. "Other race" is then written as a detail, where both
     * versions of US Core allow it too, so nothing is lost.
     */
    private static Found withinLimit(Found races) {
        if (races.codes().stream().filter(Meaning::category).count() <= MOST_RACE_CATEGORIES) {
            return races;
        }
        return new Found(races.codes().stream()
                .map(race -> race.code().equals(OTHER_RACE) ? race.asDetail() : race).toList(), races.texts());
    }

    /**
     * US Core allows one category for the ethnicity. If a message says several, we cannot tell which one is right. All
     * details are kinds of "Hispanic or Latino", so they can contradict a category too.
     */
    private static Found withoutContradiction(Found ethnicities, List<MessageIssue> issues) {
        long different = ethnicities.codes().stream()
                .map(ethnicity -> ethnicity.category() ? ethnicity.code() : HISPANIC_OR_LATINO).distinct().count();
        if (different <= 1) {
            return ethnicities;
        }
        issues.add(MessageIssue.warning(INVALID_VALUE, "PID-22",
                "The values contradict each other, and only one can be right, so only their texts were used"));
        return new Found(List.of(), ethnicities.texts());
    }

    private static Extension toExtension(String url, Found found) {
        var extension = new Extension(url);
        found.codes().stream().filter(Meaning::category)
                .forEach(meaning -> extension.addExtension("ombCategory", meaning.coding()));
        found.codes().stream().filter(meaning -> !meaning.category())
                .forEach(meaning -> extension.addExtension("detailed", meaning.coding()));
        // US Core always wants a text, and only one.
        extension.addExtension("text", new StringType(String.join(", ", found.texts())));
        return extension;
    }

    /** The codes in HL7 table 0005 are the categories of the CDC. A code without the name of a list is from the table. */
    private static Optional<Meaning> race(String codeSystem, String code) {
        return switch (codeSystem) {
            case null -> race("HL70005", code);
            case "HL70005" -> RaceAndEthnicityCodes.race(code).filter(Concept::category).map(Meaning::of);
            case CDC -> RaceAndEthnicityCodes.race(code).map(Meaning::of);
            default -> Optional.empty();
        };
    }

    /** HL7 table 0189 has codes of its own. */
    private static Optional<Meaning> ethnicity(String codeSystem, String code) {
        return switch (codeSystem) {
            case null -> ethnicity("HL70189", code);
            case "HL70189" -> switch (code) {
                case "H" -> ethnicity(CDC, HISPANIC_OR_LATINO);
                case "N" -> ethnicity(CDC, NOT_HISPANIC_OR_LATINO);
                case "U" -> Optional.of(UNKNOWN);
                default -> Optional.empty();
            };
            case CDC -> RaceAndEthnicityCodes.ethnicity(code).map(Meaning::of);
            default -> Optional.empty();
        };
    }
}
