package io.github.mirotol.carebridge.mapping;

import java.util.List;

import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * The result of mapping lab results.
 *
 * @param changes null if any issue is an error
 */
public record MappedLabResults(LabResultsChanges changes, List<MessageIssue> issues) {

    public MappedLabResults {
        issues = List.copyOf(issues);
        if ((changes == null) != issues.stream().anyMatch(MessageIssue::isError)) {
            throw new IllegalArgumentException("A mapping has either changes or errors");
        }
    }
}
