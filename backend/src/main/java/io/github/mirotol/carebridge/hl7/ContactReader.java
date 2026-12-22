package io.github.mirotol.carebridge.hl7;

import static io.github.mirotol.carebridge.hl7.Repetitions.isCut;
import static io.github.mirotol.carebridge.hl7.Repetitions.text;

import ca.uhn.hl7v2.HL7Exception;
import ca.uhn.hl7v2.model.v251.datatype.SAD;
import ca.uhn.hl7v2.model.v251.datatype.XAD;
import ca.uhn.hl7v2.model.v251.datatype.XTN;
import ca.uhn.hl7v2.model.v251.segment.PID;

/** Reads the addresses, phone numbers and email addresses of a patient. */
final class ContactReader {

    private ContactReader() {
    }

    static ContactDetails read(PID patient) throws HL7Exception {
        return new ContactDetails(
                Repetitions.read(patient.getPatientAddress(), ContactReader::toAddress),
                Repetitions.read(patient.getPhoneNumberHome(), ContactReader::toPhoneOrEmail),
                Repetitions.read(patient.getPhoneNumberBusiness(), ContactReader::toPhoneOrEmail));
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
}
