package io.github.mirotol.carebridge.messaging;

import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The record numbers that a merge has retired, each with the one that is used instead. All of them are patient data.
 *
 * <p>There is one lock for all of them. A transaction that locks a patient takes it first, shared, so that no number
 * is retired between finding out whose message this is and locking that patient. Recording a merge takes it alone.
 * That holds everybody up for a moment, but merges are rare, and nobody has to lock one more patient after the others,
 * which could be a deadlock.
 */
final class RetiredPatients {

    /**
     * Any two numbers would do. PostgreSQL never confuses a pair with the single number that {@link PatientQueue} uses
     * for a patient, see <a href="https://www.postgresql.org/docs/16/functions-admin.html">advisory locks</a>.
     */
    private static final String LOCK = "(20, 0)";

    private final JdbcClient jdbc;

    RetiredPatients(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** No number is retired until the transaction ends. Has to come before the lock on any patient. */
    void lockShared() {
        lock("pg_advisory_xact_lock_shared");
    }

    /**
     * Until the transaction ends, nobody else holds or gets the lock on any patient. The transaction must not have
     * locked anything yet.
     */
    void lockAlone() {
        lock("pg_advisory_xact_lock");
    }

    private void lock(String function) {
        jdbc.sql("select " + function + LOCK).query((row, rowNumber) -> true).single();
    }

    /** The number that is used instead, or nothing if this one is not retired. */
    Optional<String> findSurvivor(String patientKey) {
        return jdbc.sql("select surviving_key from retired_patient where retired_key = :key")
                .param("key", patientKey).query(String.class).optional();
    }

    /** The number whose queue the messages with this number are in. */
    String currentKey(String patientKey) {
        return findSurvivor(patientKey).orElse(patientKey);
    }

    /** Both numbers must be current. So there is never a chain to follow, and never a circle. */
    void retire(String retiredKey, String survivingKey) {
        jdbc.sql("update retired_patient set surviving_key = :surviving where surviving_key = :retired")
                .param("surviving", survivingKey).param("retired", retiredKey).update();
        jdbc.sql("insert into retired_patient (retired_key, surviving_key) values (:retired, :surviving)")
                .param("surviving", survivingKey).param("retired", retiredKey).update();
    }
}
