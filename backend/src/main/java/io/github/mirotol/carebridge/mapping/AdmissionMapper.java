package io.github.mirotol.carebridge.mapping;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.AMBIGUOUS_TIME;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.INVALID_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNKNOWN_CODE;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import org.hl7.fhir.r4.model.HumanName;

import io.github.mirotol.carebridge.hl7.Admission;
import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.hl7.PersonName;
import io.github.mirotol.carebridge.mapping.Hl7Time.InvalidTimeException;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * Maps an admission to FHIR. An unknown code stops the message only where FHIR cannot do without the
 * value. Elsewhere it is left out with a warning, so that an odd code does not delay an admission.
 */
public final class AdmissionMapper {

    private AdmissionMapper() {
    }

    public static MappedAdmission map(Admission admission) {
        var issues = new ArrayList<MessageIssue>();
        var patientClass = PatientClassCodes.toPatientClass(admission.patientClass()).orElse(null);
        if (patientClass == null) {
            issues.add(MessageIssue.error(UNKNOWN_CODE, "PV1-2",
                    "The patient class is not in HL7 table 0004, and an encounter needs one"));
        }
        var changes = new AdmissionChanges(
                admission.medicalRecordNumber(),
                name(admission.name()),
                birthDate(admission.birthDate(), issues),
                code(admission.administrativeSex(), GenderCodes::toGender, issues, "PID-8",
                        "The administrative sex is not in HL7 table 0001, so the gender was left as it was"),
                admission.visitNumber(),
                patientClass,
                code(admission.admissionType(), AdmissionTypeCodes::toCoding, issues, "PV1-4",
                        "The admission type is not in HL7 table 0007, so it was left out"),
                admittedAt(admission.admittedAt(), admission.timeZone(), issues));
        return new MappedAdmission(issues.stream().anyMatch(MessageIssue::isError) ? null : changes, issues);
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

    private static FieldValue<String> birthDate(FieldValue<String> field, List<MessageIssue> issues) {
        if (!(field instanceof FieldValue.Present<String>(var text))) {
            return field;
        }
        try {
            return new FieldValue.Present<>(Hl7Time.toDate(text));
        } catch (InvalidTimeException e) {
            issues.add(MessageIssue.error(INVALID_VALUE, "PID-7", "The birth date is not a valid HL7 date"));
            return new FieldValue.Absent<>();
        }
    }

    private static FieldValue<String> admittedAt(FieldValue<String> field, ZoneId zone, List<MessageIssue> issues) {
        if (!(field instanceof FieldValue.Present<String>(var text))) {
            return field;
        }
        try {
            var time = Hl7Time.toDateTime(text, zone);
            switch (time.note()) {
                case NONE -> { }
                case HAPPENED_TWICE -> issues.add(MessageIssue.warning(AMBIGUOUS_TIME, "PV1-44",
                        "The clocks went back, so this local time happened twice. The first was used"));
                case HOUR_DROPPED -> issues.add(MessageIssue.warning(INVALID_VALUE, "PV1-44",
                        "The admission time has an hour but no minutes, so only the day was kept"));
            }
            return new FieldValue.Present<>(time.value());
        } catch (InvalidTimeException e) {
            issues.add(MessageIssue.error(INVALID_VALUE, "PV1-44",
                    "The admission time is not a valid HL7 time, or the clocks skipped it"));
            return new FieldValue.Absent<>();
        }
    }
}
