package io.github.mirotol.carebridge.hl7;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import ca.uhn.hl7v2.HL7Exception;
import ca.uhn.hl7v2.model.Composite;
import ca.uhn.hl7v2.model.Primitive;
import ca.uhn.hl7v2.model.Type;
import ca.uhn.hl7v2.model.v251.datatype.SAD;
import ca.uhn.hl7v2.model.v251.datatype.XAD;
import ca.uhn.hl7v2.model.v251.datatype.XTN;
import ca.uhn.hl7v2.model.v251.segment.PID;

/**
 * Reads the addresses, phone numbers and email addresses of a patient.
 *
 * <p>If a sender forgets to escape a separator, the library keeps only what comes before it, so that
 * {@code a&b@example.com} becomes {@code a}. Such a value is marked as cut, because it is not what somebody meant.
 */
final class ContactReader {

    private interface Reader<S, T> {

        T read(S repetition) throws HL7Exception;
    }

    private ContactReader() {
    }

    static ContactDetails read(PID patient) throws HL7Exception {
        return new ContactDetails(
                readAll(patient.getPatientAddress(), ContactReader::toAddress),
                readAll(patient.getPhoneNumberHome(), ContactReader::toPhoneOrEmail),
                readAll(patient.getPhoneNumberBusiness(), ContactReader::toPhoneOrEmail));
    }

    /**
     * An empty repetition says nothing. HL7 even asks for one in front if the primary value is not sent. The field
     * removes what is known only if it has {@code ""} and no value at all.
     */
    private static <S extends Composite, T> FieldValue<List<T>> readAll(S[] repetitions, Reader<S, T> reader)
            throws HL7Exception {
        var values = new ArrayList<T>();
        boolean deleted = false;
        for (S repetition : repetitions) {
            List<String> texts = texts(repetition).toList();
            if (texts.stream().anyMatch(text -> text(text) != null)) {
                values.add(reader.read(repetition));
            } else {
                deleted |= texts.contains(Fields.DELETED);
            }
        }
        if (!values.isEmpty()) {
            return new FieldValue.Present<>(List.copyOf(values));
        }
        return deleted ? new FieldValue.Deleted<>() : new FieldValue.Absent<>();
    }

    private static PostalAddress toAddress(XAD address) throws HL7Exception {
        SAD street = address.getStreetAddress();
        return new PostalAddress(
                text(street.getStreetOrMailingAddress()),
                text(street.getStreetName()),
                text(street.getDwellingNumber()),
                text(address.getOtherDesignation()),
                text(address.getCity()),
                text(address.getStateOrProvince()),
                text(address.getZipOrPostalCode()),
                text(address.getCountry()),
                text(address.getAddressType()),
                text(address.getEffectiveDate().getTime()),
                text(address.getExpirationDate().getTime()),
                isCut(street, address.getOtherDesignation(), address.getCity(), address.getStateOrProvince(),
                        address.getZipOrPostalCode(), address.getCountry(), address.getAddressType()));
    }

    private static PhoneOrEmail toPhoneOrEmail(XTN contact) throws HL7Exception {
        return new PhoneOrEmail(
                text(contact.getTelephoneNumber()),
                text(contact.getTelecommunicationUseCode()),
                text(contact.getTelecommunicationEquipmentType()),
                text(contact.getEmailAddress()),
                text(contact.getCountryCode()),
                text(contact.getAreaCityCode()),
                text(contact.getLocalNumber()),
                text(contact.getExtension()),
                text(contact.getUnformattedTelephoneNumber()),
                isCut(contact.getTelephoneNumber(), contact.getTelecommunicationUseCode(),
                        contact.getTelecommunicationEquipmentType(), contact.getEmailAddress(),
                        contact.getCountryCode(), contact.getAreaCityCode(), contact.getLocalNumber(),
                        contact.getExtension(), contact.getUnformattedTelephoneNumber()));
    }

    private static boolean isCut(Type... parts) throws HL7Exception {
        for (Type part : parts) {
            if (SegmentReader.hasLeftOver(part)) {
                return true;
            }
        }
        return false;
    }

    /** Every single value in it, at any depth. */
    private static Stream<String> texts(Type value) {
        return switch (value) {
            case Composite composite -> Stream.of(composite.getComponents()).flatMap(ContactReader::texts);
            case Primitive primitive when primitive.getValue() != null -> Stream.of(primitive.getValue());
            default -> Stream.empty();
        };
    }

    private static String text(Primitive value) {
        return text(value.getValue());
    }

    /**
     * An escaped line break or tab becomes a space. FHIR does not allow every control character, and one in a phone
     * number must not stop an admission.
     */
    private static String text(String raw) {
        return raw == null ? null : Fields.value(raw.replaceAll("[\\s\\p{Cntrl}]+", " "));
    }
}
