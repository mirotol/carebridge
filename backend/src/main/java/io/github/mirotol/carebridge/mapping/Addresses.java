package io.github.mirotol.carebridge.mapping;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.INVALID_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNKNOWN_CODE;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import org.hl7.fhir.r4.model.Address;
import org.hl7.fhir.r4.model.Address.AddressType;
import org.hl7.fhir.r4.model.Address.AddressUse;
import org.hl7.fhir.r4.model.DateTimeType;

import io.github.mirotol.carebridge.hl7.PostalAddress;
import io.github.mirotol.carebridge.mapping.Hl7Time.InvalidTimeException;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * An address (XAD) to a FHIR {@code Address}.
 *
 * @see <a href="https://hl7.org/fhir/uv/v2mappings/ConceptMap-datatype-xad-to-address.html">official map</a>
 */
final class Addresses {

    /**
     * Where somebody was born, their country of origin, and the home of a registry. FHIR takes every address of a
     * patient without a use for a current one, so these must not become one.
     */
    private static final Set<String> NOT_WHERE_THE_PATIENT_IS = Set.of("N", "BDL", "BR", "F", "RH");

    private Addresses() {
    }

    /** Returns the address, or nothing if it cannot be used. */
    static List<Address> toAddress(PostalAddress sent, String location, Set<MessageIssue> warnings) {
        if (sent.type() != null && NOT_WHERE_THE_PATIENT_IS.contains(sent.type())) {
            return List.of();
        }
        if (sent.cut()) {
            warnings.add(MessageIssue.warning(INVALID_VALUE, location, "An address contains a subcomponent separator "
                    + "where there must be none, so a part of it was lost. The address was not used"));
            return List.of();
        }
        var address = new Address();
        addLines(address, sent);
        address.setCity(sent.city()).setState(sent.state()).setPostalCode(sent.postalCode()).setCountry(sent.country());
        if (address.isEmpty()) {
            warnings.add(MessageIssue.warning(INVALID_VALUE, location,
                    "An address has no street, city, state, postal code or country, so it was not used"));
            return List.of();
        }
        setType(address, sent.type(), location, warnings);
        setPeriod(address, sent, location, warnings);
        return List.of(address);
    }

    private static void addLines(Address address, PostalAddress sent) {
        if (sent.streetAddress() != null) {
            address.addLine(sent.streetAddress());
        }
        for (String part : new String[] {sent.streetName(), sent.dwellingNumber()}) {
            if (part != null && !(sent.streetAddress() != null && contains(sent.streetAddress(), part))) {
                address.addLine(part);
            }
        }
        if (sent.otherDesignation() != null) {
            address.addLine(sent.otherDesignation());
        }
    }

    /** As whole words: the number 2 is not in "Building 12". The first line often has the street and the number. */
    private static boolean contains(String line, String part) {
        return Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(part) + "(?![\\p{L}\\p{N}])",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(line).find();
    }

    /**
     * XAD-7 (HL7 table 0190). The official map has one part for the
     * <a href="https://hl7.org/fhir/uv/v2mappings/ConceptMap-table-hl70190-to-address-use.html">use</a> and one for the
     * <a href="https://hl7.org/fhir/uv/v2mappings/ConceptMap-table-hl70190-to-address-type.html">type</a>.
     */
    private static void setType(Address address, String code, String location, Set<MessageIssue> warnings) {
        switch (code) {
            // L is a legal and P a permanent address. FHIR has no word for either.
            case null -> { }
            case "L", "P" -> { }
            case "H" -> address.setUse(AddressUse.HOME);
            case "B", "O" -> address.setUse(AddressUse.WORK);
            case "C" -> address.setUse(AddressUse.TEMP);
            // "Old / Incorrect"
            case "BA" -> address.setUse(AddressUse.OLD);
            case "M" -> address.setType(AddressType.POSTAL);
            default -> warnings.add(MessageIssue.warning(UNKNOWN_CODE, location,
                    "The type of an address is not in HL7 table 0190, so the address was used without a type"));
        }
    }

    /** Days, because HL7 defines both as the first and the last date on which the address is valid. */
    private static void setPeriod(Address address, PostalAddress sent, String location, Set<MessageIssue> warnings) {
        try {
            String from = sent.validFrom() == null ? null : Hl7Time.toDate(sent.validFrom());
            String until = sent.validUntil() == null ? null : Hl7Time.toDate(sent.validUntil());
            if (from != null && until != null && !isBefore(from, until)) {
                throw new InvalidTimeException();
            }
            if (from != null) {
                address.getPeriod().setStartElement(new DateTimeType(from));
            }
            if (until != null) {
                address.getPeriod().setEndElement(new DateTimeType(until));
            }
        } catch (InvalidTimeException e) {
            warnings.add(MessageIssue.warning(INVALID_VALUE, location, "The dates from and until which an address is "
                    + "valid are not HL7 dates or contradict each other, so the address was used without them"));
        }
    }

    /**
     * Or the same day. FHIR cannot compare 2026 with 2026-05, and a period that it cannot compare is not valid.
     *
     * @see <a href="https://hl7.org/fhir/R4/datatypes.html#Period">Period, rule per-1</a>
     */
    private static boolean isBefore(String from, String until) {
        int common = Math.min(from.length(), until.length());
        int order = from.substring(0, common).compareTo(until.substring(0, common));
        return order < 0 || order == 0 && from.length() == until.length();
    }
}
