package io.github.mirotol.carebridge.security;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The users in CareBridge's own database. Takes password hashes only, never passwords. */
@Repository
class UserAccounts {

    /** What a login needs to know about a user. */
    record Login(String userName, String passwordHash, Role role) {
    }

    private final JdbcClient jdbc;

    UserAccounts(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return false if the user name is taken */
    boolean create(String userName, String passwordHash, Role role) {
        try {
            jdbc.sql("insert into user_account (user_name, password_hash, role) values (:name, :hash, :role)")
                    .param("name", userName)
                    .param("hash", passwordHash)
                    .param("role", role.name())
                    .update();
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    /** @return false if there is no such user */
    boolean changePasswordHash(String userName, String passwordHash) {
        return jdbc.sql("update user_account set password_hash = :hash where user_name = :name")
                .param("name", userName)
                .param("hash", passwordHash)
                .update() == 1;
    }

    /** @return false if there is no such user */
    boolean setEnabled(String userName, boolean enabled) {
        return jdbc.sql("update user_account set enabled = :enabled where user_name = :name")
                .param("name", userName)
                .param("enabled", enabled)
                .update() == 1;
    }

    /** Whether a user has this name, also a disabled one. */
    boolean exists(String userName) {
        return jdbc.sql("select count(*) from user_account where user_name = :name")
                .param("name", userName)
                .query(Integer.class).single() > 0;
    }

    /** Only an enabled user can log in, so a disabled one is not found. */
    Optional<Login> findLogin(String userName) {
        return jdbc.sql("select user_name, password_hash, role from user_account where user_name = :name and enabled")
                .param("name", userName)
                .query((row, number) -> new Login(
                        row.getString("user_name"), row.getString("password_hash"), Role.valueOf(row.getString("role"))))
                .optional();
    }

    List<UserAccount> findAll() {
        return jdbc.sql("select user_name, role, enabled, created_at from user_account order by user_name")
                .query((row, number) -> new UserAccount(
                        row.getString("user_name"),
                        Role.valueOf(row.getString("role")),
                        row.getBoolean("enabled"),
                        row.getObject("created_at", OffsetDateTime.class).toInstant()))
                .list();
    }
}
