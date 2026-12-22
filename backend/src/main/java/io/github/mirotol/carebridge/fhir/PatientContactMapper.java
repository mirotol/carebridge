package io.github.mirotol.carebridge.fhir;

import static java.util.stream.Collectors.joining;

import java.util.List;
import java.util.stream.Stream;

import org.hl7.fhir.r4.model.Address;
import org.hl7.fhir.r4.model.ContactPoint;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.PrimitiveType;

/** Whoever wrote an entry, it is shown, but the same one only once: PID-13 and PID-14 can have the same mobile number. */
final class PatientContactMapper {

    private PatientContactMapper() {
    }

    static List<PatientAddress> addresses(Patient patient) {
        return patient.getAddress().stream()
                .map(address -> new PatientAddress(
                        address.getUseElement().getValueAsString(),
                        address.getTypeElement().getValueAsString(),
                        lines(address),
                        address.getPeriod().getStartElement().getValueAsString(),
                        address.getPeriod().getEndElement().getValueAsString()))
                .filter(address -> !address.lines().isEmpty())
                .distinct()
                .toList();
    }

    static List<PatientContact> contacts(Patient patient) {
        return patient.getTelecom().stream()
                .filter(ContactPoint::hasValue)
                .map(contact -> new PatientContact(
                        contact.getSystemElement().getValueAsString(),
                        contact.getUseElement().getValueAsString(),
                        contact.getValue(),
                        contact.getPeriod().getStartElement().getValueAsString(),
                        contact.getPeriod().getEndElement().getValueAsString()))
                .distinct()
                .toList();
    }

    /** In the order that HL7 v2.5.1 shows for an address in the US. The text only if there are no parts. */
    private static List<String> lines(Address address) {
        String place = Stream.of(address.getCity(), address.getState(), address.getPostalCode())
                .filter(PatientContactMapper::isText).collect(joining(" "));
        List<String> parts = Stream.of(
                        address.getLine().stream().map(PrimitiveType::getValue),
                        Stream.of(place, address.getDistrict(), address.getCountry()))
                .flatMap(lines -> lines).filter(PatientContactMapper::isText).toList();
        return parts.isEmpty() && address.hasText()
                ? address.getText().lines().filter(PatientContactMapper::isText).toList()
                : parts;
    }

    private static boolean isText(String part) {
        return part != null && !part.isBlank();
    }
}
