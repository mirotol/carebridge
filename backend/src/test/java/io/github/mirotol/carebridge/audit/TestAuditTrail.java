package io.github.mirotol.carebridge.audit;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataAccessResourceFailureException;


/** The audit trail in memory, for tests without a database. A test can read what was recorded, or make it fail. */
@TestConfiguration(proxyBeanMethods = false)
public class TestAuditTrail {

    @Bean
    InMemory auditTrail() {
        return new InMemory();
    }

    public static final class InMemory implements AuditTrail {

        private final List<AuditRecord> recorded = new CopyOnWriteArrayList<>();
        private volatile boolean broken;

        public List<AuditRecord> recorded() {
            return List.copyOf(recorded);
        }

        /** Every later entry fails, as if the database could not be reached. */
        public void breakIt() {
            broken = true;
        }

        public void clear() {
            recorded.clear();
            broken = false;
        }

        @Override
        public void record(AuditRecord entry) {
            if (broken) {
                throw new AuditUnavailableException(new DataAccessResourceFailureException("Broken for this test"));
            }
            recorded.add(entry);
        }

        @Override
        public AuditPage findPage(AuditQuery query) {
            return new AuditPage(List.of(), null);
        }
    }
}
