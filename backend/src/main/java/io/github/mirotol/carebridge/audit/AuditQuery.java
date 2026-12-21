package io.github.mirotol.carebridge.audit;

import java.time.Instant;
import java.util.Set;

/**
 * Which entries to list. Every filter is optional, and they add up.
 *
 * @param events    only these, or all if empty
 * @param actorName only entries of this user, sender or operating-system user, ignoring case, or null for all
 * @param from      only entries from this moment on, or null
 * @param to        only entries before this moment, or null
 * @param before    the cursor of the page before: only entries older than it, or null for the newest
 */
public record AuditQuery(Set<AuditEvent> events, String actorName, Instant from, Instant to, Long before, int size) {

    public AuditQuery {
        events = Set.copyOf(events);
    }
}
