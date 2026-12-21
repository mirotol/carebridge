package io.github.mirotol.carebridge.security;

import java.io.PrintStream;
import java.util.Optional;
import java.util.function.BooleanSupplier;

import org.springframework.dao.DataAccessException;
import org.springframework.transaction.support.TransactionOperations;

import io.github.mirotol.carebridge.audit.AuditRecord;
import io.github.mirotol.carebridge.audit.AuditUnavailableException;
import io.github.mirotol.carebridge.audit.AuditTrail;

/** A change that a command of the jar makes, together with its entry in the audit trail. */
final class CommandAudit {

    private CommandAudit() {
    }

    /**
     * Makes the change and records it, in one transaction: if the entry cannot be added, the change is undone, so that
     * nothing changes without a record.
     *
     * @param change true if it changed something, which is then recorded
     * @return whether it changed something, or nothing if it failed and nothing was saved
     */
    static Optional<Boolean> recorded(TransactionOperations transaction, AuditTrail audit, BooleanSupplier change,
            AuditRecord entry, PrintStream err) {
        try {
            return Optional.ofNullable(transaction.execute(status -> {
                boolean changed = change.getAsBoolean();
                if (changed) {
                    audit.record(entry);
                }
                return changed;
            }));
        } catch (DataAccessException | AuditUnavailableException e) {
            // Only the kind of failure: the message of a database error can quote the values.
            err.println("Nothing was changed: the database could not save the change and its entry in the audit trail ("
                    + e.getClass().getSimpleName() + ").");
            return Optional.empty();
        }
    }
}
