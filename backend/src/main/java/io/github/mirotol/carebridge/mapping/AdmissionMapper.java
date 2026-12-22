package io.github.mirotol.carebridge.mapping;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.INVALID_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.MISSING_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNKNOWN_CODE;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

import org.hl7.fhir.r4.model.Enumerations.AdministrativeGender;
import org.hl7.fhir.r4.model.HumanName;

import io.github.mirotol.carebridge.hl7.Admission;
import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.hl7.PersonName;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageType;
import io.github.mirotol.carebridge.messaging.TimeRange;

/**
 * Maps an admission, an update, a discharge, or the cancellation of one of the two, to FHIR. An unknown code stops the
 * message only where FHIR cannot do without the value. Elsewhere it is left out with a warning, so that an odd code
 * does not delay an admission.
 */
public final class AdmissionMapper {

    private AdmissionMapper() {
    }

    /** @param receivedAt when the message arrived, see {@link RecordedTimes#toRange} */
    public static MappedAdmission map(Admission admission, Instant receivedAt) {
        var issues = new ArrayList<MessageIssue>();
        TimeRange recordedAt = RecordedTimes.toRange(admission.recordedAt(), admission.timeZone(), receivedAt, issues);
        FieldValue<AdministrativeGender> gender = code(admission.administrativeSex(), GenderCodes::toGender, issues,
                "PID-8", "The administrative sex is not in HL7 table 0001, so it was not used. A gender that was known "
                        + "stays as it was");
        boolean genderNotUnderstood =
                admission.administrativeSex() instanceof FieldValue.Present && gender instanceof FieldValue.Absent;
        var changes = new AdmissionChanges(
                admission.medicalRecordNumber(),
                name(admission.name()),
                BirthDates.toDate(admission.birthDate(), issues),
                gender,
                genderNotUnderstood,
                ContactMapper.toChanges(admission.contactDetails(), issues),
                RaceAndEthnicityMapper.toChanges(admission.raceAndEthnicity(), issues),
                visit(admission, issues));
        return new MappedAdmission(issues.stream().anyMatch(MessageIssue::isError) ? null : changes, recordedAt, issues);
    }

    /** Returns null if the message is about the patient only. */
    private static VisitChanges visit(Admission admission, List<MessageIssue> issues) {
        if (admission.visitNumber() == null) {
            boolean saysMore = Stream.of(admission.admissionType(), admission.admittedAt(), admission.dischargedAt())
                    .anyMatch(field -> !(field instanceof FieldValue.Absent));
            if (saysMore) {
                issues.add(MessageIssue.warning(MISSING_VALUE, "PV1-19",
                        "There is no visit number, so only the patient's data was used and not the visit data"));
            }
            return null;
        }
        boolean isDischarge = admission.type() == MessageType.DISCHARGE;
        // HL7 asks for PV1-45 only if the discharge did not happen at the time of the event. Then EVN-6 has it.
        boolean fromEvent = isDischarge && admission.dischargedAt() instanceof FieldValue.Absent
                && admission.eventOccurredAt() instanceof FieldValue.Present;
        String dischargeField = fromEvent ? "EVN-6" : "PV1-45";
        FieldValue<String> dischargedAt = fromEvent ? admission.eventOccurredAt() : admission.dischargedAt();
        if (isDischarge && !(dischargedAt instanceof FieldValue.Present)) {
            issues.add(MessageIssue.warning(MISSING_VALUE, "PV1-45", "Neither PV1-45 nor EVN-6 has the discharge "
                    + "time, so this message ends the visit without saying when"));
        }
        boolean cancelsAdmission = admission.type() == MessageType.ADMISSION_CANCELLED;
        if (cancelsAdmission || admission.type() == MessageType.DISCHARGE_CANCELLED) {
            if (dischargedAt instanceof FieldValue.Present) {
                issues.add(MessageIssue.warning(INVALID_VALUE, "PV1-45", "This message cancels the "
                        + (cancelsAdmission ? "admission" : "discharge")
                        + ", so the discharge time in it was not used"));
            }
            // The event itself says that the visit has no end, whatever the field says.
            dischargedAt = new FieldValue.Deleted<>();
        }
        var patientClass = PatientClassCodes.toPatientClass(admission.patientClass()).orElse(null);
        if (patientClass == null) {
            issues.add(MessageIssue.error(UNKNOWN_CODE, "PV1-2",
                    "The patient class is not in HL7 table 0004, and an encounter needs one"));
        }
        return new VisitChanges(
                admission.visitNumber(),
                patientClass,
                code(admission.admissionType(), AdmissionTypeCodes::toCoding, issues, "PV1-4",
                        "The admission type is not in HL7 table 0007, so it was left out"),
                DateTimes.toDateTime(
                        admission.admittedAt(), admission.timeZone(), "PV1-44", "admission time", issues),
                DateTimes.toDateTime(dischargedAt, admission.timeZone(), dischargeField, "discharge time", issues),
                dischargeField,
                admission.type());
    }

    private static FieldValue<HumanName> name(FieldValue<PersonName> field) {
        return switch (field) {
            case FieldValue.Absent<PersonName>() -> new FieldValue.Absent<>();
            case FieldValue.Deleted<PersonName>() -> new FieldValue.Deleted<>();
            case FieldValue.Present<PersonName>(var name) -> new FieldValue.Present<>(humanName(name));
        };
    }

    private static HumanName humanName(PersonName name) {
        var result = new HumanName().setUse(HumanName.NameUse.OFFICIAL).setFamily(name.family());
        Optional.ofNullable(name.given()).ifPresent(result::addGiven);
        // FHIR has no field for middle names. They are further given names, in order.
        Optional.ofNullable(name.middle()).ifPresent(result::addGiven);
        Optional.ofNullable(name.prefix()).ifPresent(result::addPrefix);
        Optional.ofNullable(name.suffix()).ifPresent(result::addSuffix);
        return result;
    }

    private static <T> FieldValue<T> code(FieldValue<String> field, Function<String, Optional<T>> table,
            List<MessageIssue> issues, String location, String unknown) {
        return switch (field) {
            case FieldValue.Absent<String>() -> new FieldValue.Absent<>();
            case FieldValue.Deleted<String>() -> new FieldValue.Deleted<>();
            case FieldValue.Present<String>(var code) -> {
                Optional<T> translated = table.apply(code);
                if (translated.isEmpty()) {
                    issues.add(MessageIssue.warning(UNKNOWN_CODE, location, unknown));
                    yield new FieldValue.Absent<>();
                }
                yield new FieldValue.Present<>(translated.get());
            }
        };
    }
}
