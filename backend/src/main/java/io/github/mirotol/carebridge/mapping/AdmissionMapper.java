package io.github.mirotol.carebridge.mapping;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNKNOWN_CODE;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import org.hl7.fhir.r4.model.HumanName;

import io.github.mirotol.carebridge.hl7.Admission;
import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.hl7.PersonName;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.TimeRange;

/**
 * Maps an admission to FHIR. An unknown code stops the message only where FHIR cannot do without the
 * value. Elsewhere it is left out with a warning, so that an odd code does not delay an admission.
 */
public final class AdmissionMapper {

    private AdmissionMapper() {
    }

    /** @param receivedAt when the message arrived, see {@link RecordedTimes#toRange} */
    public static MappedAdmission map(Admission admission, Instant receivedAt) {
        var issues = new ArrayList<MessageIssue>();
        TimeRange recordedAt = RecordedTimes.toRange(admission.recordedAt(), admission.timeZone(), receivedAt, issues);
        var patientClass = PatientClassCodes.toPatientClass(admission.patientClass()).orElse(null);
        if (patientClass == null) {
            issues.add(MessageIssue.error(UNKNOWN_CODE, "PV1-2",
                    "The patient class is not in HL7 table 0004, and an encounter needs one"));
        }
        var changes = new AdmissionChanges(
                admission.medicalRecordNumber(),
                name(admission.name()),
                BirthDates.toDate(admission.birthDate(), issues),
                code(admission.administrativeSex(), GenderCodes::toGender, issues, "PID-8",
                        "The administrative sex is not in HL7 table 0001, so the gender was left as it was"),
                admission.visitNumber(),
                patientClass,
                code(admission.admissionType(), AdmissionTypeCodes::toCoding, issues, "PV1-4",
                        "The admission type is not in HL7 table 0007, so it was left out"),
                DateTimes.toDateTime(
                        admission.admittedAt(), admission.timeZone(), "PV1-44", "admission time", issues));
        return new MappedAdmission(issues.stream().anyMatch(MessageIssue::isError) ? null : changes, recordedAt, issues);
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
