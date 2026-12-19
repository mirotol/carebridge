package io.github.mirotol.carebridge.mapping;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.INVALID_VALUE;

import java.util.List;

import org.hl7.fhir.r4.model.Patient;

import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.mapping.Hl7Time.InvalidTimeException;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/** Birth dates (PID-7), which also show whether a record number has led us to the right person. */
final class BirthDates {

    private BirthDates() {
    }

    static FieldValue<String> toDate(FieldValue<String> field, List<MessageIssue> issues) {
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

    /**
     * Whether a known patient cannot have the birth date that a message states.
     * Partial dates agree if one is the start of the other: 1970 does not contradict 1970-05-17.
     */
    static boolean contradict(FieldValue<String> stated, Patient existing) {
        String known = existing.getBirthDateElement().getValueAsString();
        return known != null
                && stated instanceof FieldValue.Present<String>(var date)
                && !known.startsWith(date)
                && !date.startsWith(known);
    }
}
