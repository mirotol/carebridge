package io.github.mirotol.carebridge.audit;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The audit trail in CareBridge's own database, table {@code audit_entry}. */
@Repository
public class AuditEntries implements AuditTrail {

    private static final String COLUMNS = "id, occurred_at, event, actor_type, actor_name, message_id, patient_id, "
            + "subject, detail, found, found_more";

    private final JdbcClient jdbc;

    public AuditEntries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * A statement of its own, or part of the caller's transaction if there is one. A command uses that, so that its
     * change and the entry are saved together or not at all.
     */
    @Override
    public void record(AuditRecord entry) {
        try {
            insert(entry);
        } catch (DataAccessException e) {
            throw new AuditUnavailableException(e);
        }
    }

    private void insert(AuditRecord entry) {
        jdbc.sql("""
                        insert into audit_entry
                            (event, actor_type, actor_name, message_id, patient_id, subject, detail, found, found_more)
                        values (:event, :actorType, :actorName, :messageId, :patientId, :subject, :detail, :found,
                                :foundMore)
                        """)
                .param("event", entry.event().name())
                .param("actorType", entry.actor().type().name())
                .param("actorName", entry.actor().name())
                .param("messageId", entry.messageId())
                .param("patientId", entry.patientId())
                .param("subject", entry.subject())
                .param("detail", entry.detail())
                .param("found", entry.found())
                .param("foundMore", entry.foundMore())
                .update();
    }

    @Override
    public AuditPage findPage(AuditQuery query) {
        var conditions = new ArrayList<String>();
        var parameters = new HashMap<String, Object>();
        if (!query.events().isEmpty()) {
            conditions.add("event in (:events)");
            parameters.put("events", query.events().stream().map(Enum::name).toList());
        }
        if (query.actorName() != null) {
            conditions.add("lower(actor_name) = lower(:actorName)");
            parameters.put("actorName", query.actorName());
        }
        if (query.from() != null) {
            conditions.add("occurred_at >= :from");
            parameters.put("from", query.from().atOffset(ZoneOffset.UTC));
        }
        if (query.to() != null) {
            conditions.add("occurred_at < :to");
            parameters.put("to", query.to().atOffset(ZoneOffset.UTC));
        }
        if (query.before() != null) {
            conditions.add("id < :before");
            parameters.put("before", query.before());
        }
        String where = conditions.isEmpty() ? "" : " where " + String.join(" and ", conditions);
        // One more than asked for shows whether there is another page.
        List<AuditEntry> found = jdbc.sql("select " + COLUMNS + " from audit_entry" + where
                        + " order by id desc limit :limit")
                .params(parameters)
                .param("limit", query.size() + 1)
                .query(AuditEntries::toEntry)
                .list();
        if (found.size() <= query.size()) {
            return new AuditPage(found, null);
        }
        return new AuditPage(found.subList(0, query.size()), Long.toString(found.get(query.size() - 1).id()));
    }

    private static AuditEntry toEntry(ResultSet row, int number) throws SQLException {
        return new AuditEntry(
                row.getLong("id"),
                row.getObject("occurred_at", OffsetDateTime.class).toInstant(),
                AuditEvent.valueOf(row.getString("event")),
                ActorType.valueOf(row.getString("actor_type")),
                row.getString("actor_name"),
                row.getObject("message_id", UUID.class),
                row.getString("patient_id"),
                row.getString("subject"),
                row.getString("detail"),
                row.getObject("found", Integer.class),
                row.getObject("found_more", Boolean.class));
    }
}
