package io.github.mirotol.carebridge.mapping;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.INVALID_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNKNOWN_CODE;
import static java.util.stream.Collectors.joining;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.hl7.fhir.r4.model.ContactPoint;
import org.hl7.fhir.r4.model.ContactPoint.ContactPointSystem;
import org.hl7.fhir.r4.model.ContactPoint.ContactPointUse;

import io.github.mirotol.carebridge.hl7.PhoneOrEmail;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * A phone number or an email address (XTN) to a FHIR {@code ContactPoint}. Each one that is written has a system and a
 * value, because US Core demands both.
 *
 * @see <a href="https://hl7.org/fhir/uv/v2mappings/ConceptMap-datatype-xtn-to-contactpoint.html">official map</a>
 */
final class ContactPoints {

    /** HL7 table 0201, telecommunication use, in version 2.5.1. */
    private static final Set<String> USES = Set.of("PRN", "ORN", "WPN", "VHN", "ASN", "EMR", "NET", "BPN");

    /** HL7 table 0202, telecommunication equipment type, in version 2.5.1. */
    private static final Set<String> EQUIPMENT =
            Set.of("PH", "FX", "MD", "CP", "BP", "Internet", "X.400", "TDD", "TTY");

    private ContactPoints() {
    }

    /**
     * Returns nothing if the value cannot be used, and two entries if it has both a number and an email address.
     *
     * @param useOfField what the field itself says about its values, if a value does not say more
     */
    static List<ContactPoint> toContactPoints(
            PhoneOrEmail sent, String location, ContactPointUse useOfField, Set<MessageIssue> warnings) {
        if (sent.cut()) {
            warnings.add(MessageIssue.warning(INVALID_VALUE, location, "A phone number or email address contains a "
                    + "subcomponent separator where there must be none, so a part of it was lost. It was not used"));
            return List.of();
        }
        String useCode = known(sent.use(), USES);
        String equipment = known(sent.equipment(), EQUIPMENT);
        if (!Objects.equals(useCode, sent.use()) || !Objects.equals(equipment, sent.equipment())) {
            warnings.add(MessageIssue.warning(UNKNOWN_CODE, location, "The use or the equipment type of a phone number "
                    + "or email address is not in HL7 table 0201 or 0202, so it was used as if the code was missing"));
        }

        ContactPointUse use = toUse(useCode, useOfField);
        String number = number(sent);
        boolean numberIsPhone = !saysEmail(useCode, equipment);
        var contacts = new ArrayList<ContactPoint>();
        if (number != null && numberIsPhone) {
            contacts.add(new ContactPoint().setSystem(toSystem(useCode, equipment)).setValue(number)
                    // This says more than that it is a private or a work number, and FHIR has room for one word.
                    .setUse("CP".equals(equipment) ? ContactPointUse.MOBILE : use));
        }
        if (sent.email() != null) {
            contacts.add(new ContactPoint().setSystem(ContactPointSystem.EMAIL).setValue(sent.email()).setUse(use));
        }
        if (number != null && !numberIsPhone) {
            warnings.add(MessageIssue.warning(INVALID_VALUE, location, "Something is called an email address, but is "
                    + "where only a phone number belongs, so it was not used. HL7 has the fourth component for it"));
        } else if (contacts.isEmpty()) {
            warnings.add(MessageIssue.warning(INVALID_VALUE, location,
                    "A value has neither a complete phone number nor an email address, so it was not used"));
        }
        return contacts;
    }

    private static String known(String code, Set<String> table) {
        return code != null && table.contains(code) ? code : null;
    }

    private static boolean saysEmail(String use, String equipment) {
        return equipment == null ? "NET".equals(use) : equipment.equals("Internet") || equipment.equals("X.400");
    }

    /**
     * @return null if FHIR has no word for the use
     * @see <a href="https://hl7.org/fhir/uv/v2mappings/ConceptMap-table-hl70201-to-contact-point-use.html">official map</a>
     */
    private static ContactPointUse toUse(String code, ContactPointUse useOfField) {
        return switch (code) {
            // The last two only say what it is, a network address or a beeper, and not what it is for.
            case null -> useOfField;
            case "NET", "BPN" -> useOfField;
            case "PRN" -> ContactPointUse.HOME;
            case "WPN" -> ContactPointUse.WORK;
            // Another residence, a vacation home, an answering service, or a number for emergencies.
            default -> null;
        };
    }

    /**
     * The fields are called "phone number", so that is what a number is unless something else is said.
     *
     * @see <a href="https://hl7.org/fhir/uv/v2mappings/ConceptMap-table-hl70202-to-contact-point-system.html">official map</a>
     */
    private static ContactPointSystem toSystem(String use, String equipment) {
        return switch (equipment) {
            case null -> "BPN".equals(use) ? ContactPointSystem.PAGER : ContactPointSystem.PHONE;
            case "FX" -> ContactPointSystem.FAX;
            case "BP" -> ContactPointSystem.PAGER;
            case "MD", "TDD", "TTY" -> ContactPointSystem.OTHER;
            default -> ContactPointSystem.PHONE;
        };
    }

    /**
     * In pieces if there are any, because HL7 recommends that form, and written like in the official map. Otherwise as
     * the sender wrote it. Null if there is no number: an area code or an extension alone is none.
     */
    private static String number(PhoneOrEmail sent) {
        if (sent.localNumber() != null) {
            String country = sent.countryCode() == null ? null : "+" + sent.countryCode().replaceFirst("^\\+", "");
            String extension = sent.extension() == null ? null : "X" + sent.extension();
            return Stream.of(country, sent.areaCode(), sent.localNumber(), extension)
                    .filter(Objects::nonNull).collect(joining(" "));
        }
        String whole = sent.unformattedNumber() != null ? sent.unformattedNumber() : sent.number();
        if (whole == null || sent.extension() == null || endsWithExtension(whole, sent.extension())) {
            return whole;
        }
        return whole + " X" + sent.extension();
    }

    /** A number in one text can have its extension at the end, such as "555-0123X45" or "555-0123 ext. 45". */
    private static boolean endsWithExtension(String number, String extension) {
        return Pattern.compile("x(t\\.?)?\\s*" + Pattern.quote(extension) + "$", Pattern.CASE_INSENSITIVE)
                .matcher(number).find();
    }
}
