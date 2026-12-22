package io.github.mirotol.carebridge.mapping;

import java.util.List;

import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.TimeRange;

/**
 * The result of mapping a merge.
 *
 * @param changes    null if any issue is an error
 * @param recordedAt when the sender recorded the merge, or null if that is missing or cannot be trusted
 */
public record MappedPatientMerge(PatientMergeChanges changes, TimeRange recordedAt, List<MessageIssue> issues) {

    public MappedPatientMerge {
        issues = List.copyOf(issues);
        if ((changes == null) != issues.stream().anyMatch(MessageIssue::isError)) {
            throw new IllegalArgumentException("A mapping has either changes or errors");
        }
    }
}
