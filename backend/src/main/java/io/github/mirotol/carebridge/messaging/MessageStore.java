package io.github.mirotol.carebridge.messaging;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class MessageStore {

    private final JdbcClient jdbc;

    MessageStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Saves the payload byte for byte. Once this returns, the message survives a crash. */
    public InboundMessage save(byte[] payload) {
        return jdbc.sql("""
                        insert into inbound_message (payload) values (:payload)
                        returning id, status, received_at
                        """)
                .param("payload", payload)
                .query(MessageStore::toMessage)
                .single();
    }

    public Optional<InboundMessage> find(UUID id) {
        return jdbc.sql("select id, status, received_at from inbound_message where id = :id")
                .param("id", id)
                .query(MessageStore::toMessage)
                .optional();
    }

    private static InboundMessage toMessage(ResultSet row, int rowNumber) throws SQLException {
        return new InboundMessage(
                row.getObject("id", UUID.class),
                MessageStatus.valueOf(row.getString("status")),
                row.getObject("received_at", OffsetDateTime.class).toInstant());
    }
}
