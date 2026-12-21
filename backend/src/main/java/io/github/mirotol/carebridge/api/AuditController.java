package io.github.mirotol.carebridge.api;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import io.github.mirotol.carebridge.audit.Actor;
import io.github.mirotol.carebridge.audit.AuditEvent;
import io.github.mirotol.carebridge.audit.AuditPage;
import io.github.mirotol.carebridge.audit.AuditQuery;
import io.github.mirotol.carebridge.audit.AuditRecord;
import io.github.mirotol.carebridge.audit.AuditTrail;

/** The audit trail, for supervisors. It can only be read: nothing in CareBridge changes or removes an entry. */
@RestController
class AuditController {

    private static final String DEFAULT_PAGE_SIZE = "50";
    private static final int MAX_PAGE_SIZE = 100;

    private final AuditTrail audit;

    AuditController(AuditTrail audit) {
        this.audit = audit;
    }

    /**
     * Newest first, filtered like the list of messages. Reading it is itself recorded, before the answer, so that the
     * page shows its own reading at the top.
     *
     * @param actor whose entries: a user name, the name of a sender token or of an operating-system user
     * @param from  the earliest moment, as in 2026-12-21T08:00:00Z, included
     * @param to    the latest moment, excluded
     */
    @GetMapping("/api/audit")
    ResponseEntity<AuditPage> findPage(
            @RequestParam(name = "event", defaultValue = "") List<AuditEvent> events,
            @RequestParam(name = "actor", required = false) String actorName,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = DEFAULT_PAGE_SIZE) int size,
            Actor reader) {
        // Spring turns an empty name in a list, as in "LOGIN,", into null.
        if (events.stream().anyMatch(Objects::isNull)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "An event is empty");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The size must be 1 to " + MAX_PAGE_SIZE);
        }
        Instant start = instant(from, "from");
        Instant end = instant(to, "to");
        if (start != null && end != null && !start.isBefore(end)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "\"from\" must be before \"to\"");
        }
        var query = new AuditQuery(Set.copyOf(events), actorName == null || actorName.isBlank() ? null : actorName.strip(),
                start, end, cursor == null ? null : parse(cursor), size);
        audit.record(AuditRecord.of(AuditEvent.AUDIT_TRAIL_READ, reader));
        // Who looked at which patient: not patient data itself, but close to it.
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(audit.findPage(query));
    }

    private static Instant instant(String text, String name) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "\"" + name + "\" must be a moment such as 2026-12-21T08:00:00Z", e);
        }
    }

    private static long parse(String cursor) {
        try {
            return AuditTrail.parseCursor(cursor);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The cursor must come from an earlier page", e);
        }
    }
}
