package io.github.mirotol.carebridge.mapping;

import java.time.Instant;
import java.util.ArrayList;

import io.github.mirotol.carebridge.hl7.PatientMerge;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.TimeRange;

/** Translates what a merge says to FHIR terms. Which patients the numbers belong to is not known here. */
public final class PatientMergeMapper {

    private PatientMergeMapper() {
    }

    /** @param receivedAt when the message arrived, see {@link RecordedTimes#toRange} */
    public static MappedPatientMerge map(PatientMerge merge, Instant receivedAt) {
        var issues = new ArrayList<MessageIssue>();
        TimeRange recordedAt = RecordedTimes.toRange(merge.recordedAt(), merge.timeZone(), receivedAt, issues);
        var changes = new PatientMergeChanges(
                merge.survivingNumber(), merge.retiredNumber(), BirthDates.toDate(merge.birthDate(), issues));
        return new MappedPatientMerge(
                issues.stream().anyMatch(MessageIssue::isError) ? null : changes, recordedAt, issues);
    }
}
