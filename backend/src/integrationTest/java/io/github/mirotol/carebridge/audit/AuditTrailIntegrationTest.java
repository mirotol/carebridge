package io.github.mirotol.carebridge.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Set;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import io.github.mirotol.carebridge.ComposeFile;

/**
 * The audit trail with a real database: what it finds, and that the database itself refuses to change or remove an
 * entry. Entries cannot be removed between tests, so each test uses names of its own.
 */
class AuditTrailIntegrationTest {

    private static final PostgreSQLContainer DATABASE = new PostgreSQLContainer(ComposeFile.image("app-db"));
    private static final String REFUSED = "The audit trail can only be added to";

    private static JdbcClient jdbc;
    private static AuditEntries audit;

    @BeforeAll
    static void start() {
        DATABASE.start();
        var dataSource = new DriverManagerDataSource(
                DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        Flyway.configure().dataSource(dataSource).load().migrate();
        jdbc = JdbcClient.create(dataSource);
        audit = new AuditEntries(jdbc);
    }

    @AfterAll
    static void stop() {
        DATABASE.stop();
    }

    @Test
    void refusesToChangeRemoveOrEmptyAnEntry() {
        audit.record(AuditRecord.aboutPatient(AuditEvent.PATIENT_VIEWED, Actor.user("refused"), "123"));
        long count = count();

        assertRefused("update audit_entry set actor_name = 'somebody-else' where actor_name = 'refused'", "UPDATE");
        assertRefused("delete from audit_entry where actor_name = 'refused'", "DELETE");
        assertRefused("truncate audit_entry", "TRUNCATE");

        assertThat(count()).isEqualTo(count);
        assertThat(jdbc.sql("select actor_name from audit_entry where patient_id = '123'").query(String.class).list())
                .containsExactly("refused");
    }

    /** The Java records check this too. The database checks it also for an insert by hand. */
    @Test
    void keepsEntriesInShape() {
        assertNotInShape("'LOGIN_FAILED', 'UNKNOWN', 'ada', null, null", "an unknown actor with a name");
        assertNotInShape("'LOGIN', 'USER', null, null, null", "a user without a name");
        assertNotInShape("'LOGIN', 'ROBOT', 'r2', null, null", "an actor of an unknown kind");
        assertNotInShape("'PATIENTS_SEARCHED', 'USER', 'shape', 3, null", "how many, without whether there were more");
        assertNotInShape("'PATIENTS_SEARCHED', 'USER', 'shape', -1, false", "fewer than none");
        jdbc.sql("insert into audit_entry (event, actor_type, actor_name, found, found_more) "
                + "values ('PATIENTS_SEARCHED', 'USER', 'shape', 0, false)").update();
    }

    @Test
    void findsTheNewestFirstOnePageAtATime() {
        for (int i = 0; i < 5; i++) {
            audit.record(AuditRecord.of(AuditEvent.LOGIN, Actor.user("pages")));
        }

        var first = audit.findPage(new AuditQuery(Set.of(), "pages", null, null, null, 2));
        var second = audit.findPage(new AuditQuery(Set.of(), "pages", null, null, AuditTrail.parseCursor(
                first.nextCursor()), 2));
        var last = audit.findPage(new AuditQuery(Set.of(), "pages", null, null, AuditTrail.parseCursor(
                second.nextCursor()), 2));

        var ids = new ArrayList<Long>();
        for (var page : new AuditPage[] {first, second, last}) {
            page.entries().forEach(entry -> ids.add(entry.id()));
        }
        assertThat(ids).hasSize(5).isSortedAccordingTo((a, b) -> Long.compare(b, a));
        assertThat(last.entries()).hasSize(1);
        assertThat(last.nextCursor()).isNull();
    }

    @Test
    void filtersByEventActorAndTime() {
        UUID message = UUID.randomUUID();
        Instant before = now();
        audit.record(AuditRecord.of(AuditEvent.LOGIN, Actor.user("Filters")));
        audit.record(AuditRecord.aboutMessage(AuditEvent.ORIGINAL_MESSAGE_VIEWED, Actor.user("filters"), message));
        audit.record(AuditRecord.patientSearch(Actor.user("filters"), SearchField.FAMILY_NAME, 51, true));
        audit.record(AuditRecord.of(AuditEvent.LOGIN, Actor.user("someone-else")));
        Instant after = now();

        var viewed = audit.findPage(new AuditQuery(Set.of(AuditEvent.ORIGINAL_MESSAGE_VIEWED,
                AuditEvent.PATIENTS_SEARCHED), "FILTERS", before, after, null, 50));
        assertThat(viewed.entries()).extracting(AuditEntry::event)
                .containsExactly(AuditEvent.PATIENTS_SEARCHED, AuditEvent.ORIGINAL_MESSAGE_VIEWED);
        var search = viewed.entries().getFirst();
        assertThat(search.detail()).isEqualTo("family name");
        assertThat(search.found()).isEqualTo(51);
        assertThat(search.foundMore()).isTrue();
        assertThat(viewed.entries().getLast().messageId()).isEqualTo(message);

        assertThat(audit.findPage(new AuditQuery(Set.of(AuditEvent.LOGIN), "filters", before, after, null, 50))
                .entries()).extracting(AuditEntry::actorName).containsExactly("Filters");
        assertThat(audit.findPage(new AuditQuery(Set.of(), "filters", after, null, null, 50)).entries()).isEmpty();
        assertThat(audit.findPage(new AuditQuery(Set.of(), "filters", null, before, null, 50)).entries()).isEmpty();
    }

    private static void assertRefused(String sql, String operation) {
        assertThatExceptionOfType(DataAccessException.class).as(operation)
                .isThrownBy(() -> jdbc.sql(sql).update())
                .withMessageContaining(REFUSED + ": " + operation + " is refused");
    }

    private static void assertNotInShape(String values, String description) {
        assertThatExceptionOfType(DataIntegrityViolationException.class).as(description)
                .isThrownBy(() -> jdbc.sql("insert into audit_entry (event, actor_type, actor_name, found, found_more) "
                        + "values (" + values + ")").update());
    }

    private static long count() {
        return jdbc.sql("select count(*) from audit_entry").query(Long.class).single();
    }

    /** The database's clock, which is the one that sets the time of an entry. */
    private static Instant now() {
        return jdbc.sql("select clock_timestamp()").query(OffsetDateTime.class).single().toInstant();
    }
}
