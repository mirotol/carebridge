package io.github.mirotol.carebridge.mapping;

import java.util.List;

import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.TimeRange;

/**
 * The result of mapping an admission.
 *
 * @param changes    null if any issue is an error
 * @param recordedAt when the sender recorded the admission, or null if that is missing or cannot be trusted
 */
public record MappedAdmission(AdmissionChanges changes, TimeRange recordedAt, List<MessageIssue> issues) {

    public MappedAdmission {
        issues = List.copyOf(issues);
        if ((changes == null) != issues.stream().anyMatch(MessageIssue::isError)) {
            throw new IllegalArgumentException("A mapping has either changes or errors");
        }
    }
}
