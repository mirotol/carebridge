package io.github.mirotol.carebridge.messaging;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;

@Repository
public class MessageStore {

    private static final String COLUMNS = "id, status, received_at, source, control_id, duplicate_of, issues";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    MessageStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Saves the payload byte for byte. Once this returns, the message survives a crash. */
    public InboundMessage save(byte[] payload) {
        return jdbc.sql("insert into inbound_message (payload) values (:payload) returning " + COLUMNS)
                .param("payload", payload)
                .query(this::toMessage)
                .single();
    }

    /**
     * Records what reading the message showed. The message becomes REJECTED if any issue is
     * an error, and DUPLICATE if its source has already used the control ID.
     */
    public InboundMessage recordReading(UUID id, String source, String controlId, List<MessageIssue> issues) {
        MessageStatus status = issues.stream().anyMatch(MessageIssue::isError)
                ? MessageStatus.REJECTED : MessageStatus.RECEIVED;
        try {
            return jdbc.sql("""
                            update inbound_message
                            set status = :status, source = :source, control_id = :controlId,
                                issues = cast(:issues as jsonb)
                            where id = :id
                            returning\s""" + COLUMNS)
                    .param("status", status.name())
                    .param("source", source)
                    .param("controlId", controlId)
                    .param("issues", json.writeValueAsString(issues))
                    .param("id", id)
                    .query(this::toMessage)
                    .single();
        } catch (DuplicateKeyException e) {
            return recordDuplicate(id, source, controlId);
        }
    }

    /** Records how processing ended, with everything there is to say about the message. */
    public InboundMessage recordOutcome(UUID id, MessageStatus status, List<MessageIssue> issues) {
        return jdbc.sql("""
                        update inbound_message
                        set status = :status, issues = cast(:issues as jsonb)
                        where id = :id
                        returning\s""" + COLUMNS)
                .param("status", status.name())
                .param("issues", json.writeValueAsString(issues))
                .param("id", id)
                .query(this::toMessage)
                .single();
    }

    public Optional<InboundMessage> find(UUID id) {
        return jdbc.sql("select " + COLUMNS + " from inbound_message where id = :id")
                .param("id", id)
                .query(this::toMessage)
                .optional();
    }

    private InboundMessage recordDuplicate(UUID id, String source, String controlId) {
        return jdbc.sql("""
                        update inbound_message
                        set status = 'DUPLICATE', source = :source, control_id = :controlId,
                            duplicate_of = (select original.id from inbound_message original
                                            where original.source = :source
                                              and original.control_id = :controlId
                                              and original.duplicate_of is null)
                        where id = :id
                        returning\s""" + COLUMNS)
                .param("source", source)
                .param("controlId", controlId)
                .param("id", id)
                .query(this::toMessage)
                .single();
    }

    private InboundMessage toMessage(ResultSet row, int rowNumber) throws SQLException {
        return new InboundMessage(
                row.getObject("id", UUID.class),
                MessageStatus.valueOf(row.getString("status")),
                row.getObject("received_at", OffsetDateTime.class).toInstant(),
                row.getString("source"),
                row.getString("control_id"),
                row.getObject("duplicate_of", UUID.class),
                List.of(json.readValue(row.getString("issues"), MessageIssue[].class)));
    }
}
