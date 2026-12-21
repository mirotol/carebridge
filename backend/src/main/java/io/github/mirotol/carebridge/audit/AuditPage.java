package io.github.mirotol.carebridge.audit;

import java.util.List;

/**
 * Part of the audit trail, newest first, like the list of messages.
 *
 * @param nextCursor where the next page starts, or null if this is the last one
 */
public record AuditPage(List<AuditEntry> entries, String nextCursor) {

    public AuditPage {
        entries = List.copyOf(entries);
    }
}
