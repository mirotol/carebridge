package io.github.mirotol.carebridge.security;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The sender tokens in CareBridge's own database. Takes and gives hashes only, never tokens. */
@Repository
class SenderTokens {

    /** A token as the command lists it, without its hash. */
    record Listed(String name, Set<String> sources, Instant createdAt, Instant revokedAt) {
    }

    enum Revocation { REVOKED, ALREADY_REVOKED, UNKNOWN }

    private final JdbcClient jdbc;

    SenderTokens(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return false if the name is taken, also by a revoked token */
    boolean create(String name, byte[] tokenHash, Set<String> sources) {
        try {
            jdbc.sql("insert into sender_token (name, token_hash, sources) values (:name, :hash, :sources)")
                    .param("name", name)
                    .param("hash", tokenHash)
                    .param("sources", sources.stream().sorted().toArray(String[]::new))
                    .update();
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    /** Asked on every request, so that a revoked token stops working at once. */
    Optional<Sender> findSender(byte[] tokenHash) {
        return jdbc.sql("select name, sources from sender_token where token_hash = :hash and revoked_at is null")
                .param("hash", tokenHash)
                .query((row, number) -> new Sender(row.getString("name"), sources(row)))
                .optional();
    }

    Revocation revoke(String name) {
        int changed = jdbc.sql("update sender_token set revoked_at = now() where name = :name and revoked_at is null")
                .param("name", name)
                .update();
        if (changed == 1) {
            return Revocation.REVOKED;
        }
        boolean exists = jdbc.sql("select count(*) from sender_token where name = :name")
                .param("name", name)
                .query(Integer.class).single() > 0;
        return exists ? Revocation.ALREADY_REVOKED : Revocation.UNKNOWN;
    }

    List<Listed> findAll() {
        return jdbc.sql("select name, sources, created_at, revoked_at from sender_token order by name")
                .query((row, number) -> new Listed(
                        row.getString("name"),
                        sources(row),
                        row.getObject("created_at", OffsetDateTime.class).toInstant(),
                        Optional.ofNullable(row.getObject("revoked_at", OffsetDateTime.class))
                                .map(OffsetDateTime::toInstant)
                                .orElse(null)))
                .list();
    }

    private static Set<String> sources(ResultSet row) throws SQLException {
        Array array = row.getArray("sources");
        try {
            return Set.copyOf(Arrays.asList((String[]) array.getArray()));
        } finally {
            array.free();
        }
    }
}
